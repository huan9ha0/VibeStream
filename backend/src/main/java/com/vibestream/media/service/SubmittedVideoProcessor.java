package com.vibestream.media.service;

import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.MediaWorkMapper.Job;
import com.vibestream.media.mapper.UploadMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

@Component
@Slf4j
public class SubmittedVideoProcessor {
    public record Output(long file, long cover, VideoProbe.Info info, long coverSize, int width, int height) {}
    private final S3Client storage;
    private final VideoProbe probe;
    private final UploadMapper uploads;
    private final String ffmpeg;

    public SubmittedVideoProcessor(S3Client storage, VideoProbe probe, UploadMapper uploads,
                                   @Value("${storage.ffmpeg:}") String ffmpeg) {
        this.storage = storage;
        this.probe = probe;
        this.uploads = uploads;
        // 显式配置优先；本机 IDEA 可从项目根目录或 backend 目录启动。
        this.ffmpeg = ffmpeg.isBlank() ? defaultFfmpeg() : ffmpeg;
    }

    private static String defaultFfmpeg() {
        for (String location : new String[]{".tools/ffmpeg.exe", "../.tools/ffmpeg.exe"}) {
            Path tool = Path.of(location);
            if (Files.isRegularFile(tool)) return tool.toAbsolutePath().normalize().toString();
        }
        return "ffmpeg";
    }

    public Output process(Job job) throws IOException, InterruptedException {
        Path source = Files.createTempFile("vibestream-video-", ".mp4");
        Path cover = null, playable = null;
        try {
            var request = GetObjectRequest.builder().bucket(job.bucket()).key(job.objectKey()).ifMatch(job.etag()).build();
            try (var input = storage.getObject(request)) {
                Long length = input.response().contentLength();
                if (length == null || length != job.size() || length <= 0 || length > 100L * 1024 * 1024
                        || !job.etag().equals(input.response().eTag())) {
                    input.abort();
                    throw invalid();
                }
                try (var out = Files.newOutputStream(source)) {
                    if (input.transferTo(out) != length) throw new IOException("下载不完整");
                }
            }
            var info = probe.inspect(source);
            if ((long) info.width() * info.height() > 4096L * 4096) throw invalid();
            cover = Files.createTempFile("vibestream-cover-", ".jpg");
            makeCover(source, cover);
            var image = ImageIO.read(cover.toFile());
            if (image == null) throw invalid();
            String suffix = job.owner() + "/" + UUID.randomUUID();
            var file = new UploadMapper.Upload(job.owner(), job.bucket(), "uploads/videos/" + suffix + ".mp4", job.name());
            var picture = new UploadMapper.Upload(job.owner(), job.bucket(), "uploads/covers/" + suffix + ".jpg", "cover.jpg");
            // 先登记待清理记录。崩溃或丢失执行权时未关联的输出仍能按期清理。
            uploads.reserve(file);
            uploads.reserveCover(picture);
            // 原片统一转封装：分片 MP4（delay_moov）的 mvhd 时长为 0，
            // 浏览器必须下完整个文件才知道总时长，拖进度条会卡、播放器会当成"只有 1 秒"。
            playable = normalize(source);
            storage.putObject(r -> r.bucket(job.bucket()).key(file.getKey()).contentType("video/mp4"), RequestBody.fromFile(playable));
            storage.putObject(r -> r.bucket(job.bucket()).key(picture.getKey()).contentType("image/jpeg"), RequestBody.fromFile(cover));
            return new Output(file.getId(), picture.getId(), info, Files.size(cover), image.getWidth(), image.getHeight());
        } finally {
            cleanup(source);
            if (cover != null) cleanup(cover);
            if (playable != null && !playable.equals(source)) cleanup(playable);
        }
    }

    /** 成功时由调用方负责清理返回的临时文件。输入应为已校验的正式原片。 */
    public Optional<Path> makeEconomyCopy(Path source, VideoProbe.Info info)
            throws IOException, InterruptedException {
        if (Math.min(info.width(), info.height()) <= 480) return Optional.empty();
        long originalBytes = Files.size(source);
        Path output = Files.createTempFile("vibestream-480p-", ".mp4");
        boolean keep = false;
        try {
            var process = new ProcessBuilder(ffmpeg, "-nostdin", "-y", "-v", "error",
                    "-threads", "1", "-protocol_whitelist", "file", "-f", "mov", "-enable_drefs", "0",
                    "-use_absolute_path", "0", "-max_pixels", "16777216", "-i", source.toAbsolutePath().toString(),
                    "-map", "0:v:0", "-map", "0:a:0?", "-filter_threads", "1",
                    "-vf", "scale='if(gte(iw,ih),-2,480)':'if(gte(iw,ih),480,-2)'",
                    "-c:v", "libx264", "-threads", "1", "-preset", "fast", "-crf", "26",
                    "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "96k",
                    // 普通 MP4 + faststart：mvhd 写回总时长、moov 前置，
                    // 浏览器一开始就知道时长，拖进度条不用等下完整文件。
                    "-movflags", "+faststart", "-f", "mp4", output.toAbsolutePath().toString())
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            try {
                if (!process.waitFor(120, TimeUnit.SECONDS)) throw new IOException("省流转码超时");
                if (process.exitValue() != 0 || Files.size(output) == 0) throw new IOException("省流转码失败");
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
            if (Files.size(output) >= originalBytes) return Optional.empty();
            keep = true;
            return Optional.of(output);
        } finally {
            if (!keep) cleanup(output);
        }
    }

    /**
     * 转封装成普通 MP4（moov 前置、mvhd 写回总时长）。流拷贝，不解码。
     * 失败时退回原文件，不影响投稿流程。
     */
    private Path normalize(Path source) {
        Path output = null;
        try {
            output = Files.createTempFile("vibestream-playable-", ".mp4");
            var process = new ProcessBuilder(ffmpeg, "-nostdin", "-y", "-v", "error",
                    "-threads", "1", "-protocol_whitelist", "file", "-f", "mov",
                    "-enable_drefs", "0", "-use_absolute_path", "0", "-max_pixels", "16777216",
                    "-i", source.toAbsolutePath().toString(),
                    "-map", "0:v:0", "-map", "0:a:0?", "-c", "copy",
                    "-movflags", "+faststart", "-f", "mp4", output.toAbsolutePath().toString())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0
                    && Files.size(output) > 0) {
                return output;
            }
        } catch (Exception ignored) {
            // 转封装失败就用原件，保持原有行为。
        }
        if (output != null) cleanup(output);
        return source;
    }

    private void makeCover(Path source, Path cover) throws IOException, InterruptedException {
        var process = new ProcessBuilder(ffmpeg, "-nostdin", "-y", "-v", "error", "-threads", "1",
                "-protocol_whitelist", "file", "-f", "mov", "-enable_drefs", "0", "-use_absolute_path", "0",
                "-max_pixels", "16777216", "-i", source.toAbsolutePath().toString(), "-map", "0:v:0", "-frames:v", "1",
                "-vf", "scale=640:640:force_original_aspect_ratio=decrease", "-threads", "1", "-c:v", "mjpeg", "-f", "image2pipe", "pipe:1")
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(cover.toFile()).start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS)) throw new IOException("封面生成超时");
            if (process.exitValue() != 0 || Files.size(cover) == 0) throw invalid();
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(2, TimeUnit.SECONDS);
        }
    }

    private SubmissionException invalid() {
        return new SubmissionException(422, "MEDIA_INVALID", "视频内容发生变化或无法解码");
    }

    private void cleanup(Path path) {
        try { Files.deleteIfExists(path); }
        catch (IOException e) { log.warn("无法清理临时媒体文件 {}", path, e); }
    }
}
