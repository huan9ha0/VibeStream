package com.vibestream.media.service;

import com.vibestream.media.exception.SubmissionException;
import com.vibestream.media.mapper.UploadMapper;
import com.vibestream.user.mapper.AppUserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@Slf4j
@Service
public class AvatarUploadService {
    private static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final int MAX_DIMENSION = 4096;

    private final Semaphore slots = new Semaphore(2);
    private final UploadMapper uploads;
    private final S3Client storage;
    private final String bucket;
    private final AppUserMapper users;

    public AvatarUploadService(UploadMapper uploads, S3Client storage,
                               @Value("${storage.bucket:vibestream-media}") String bucket,
                               AppUserMapper users) {
        this.uploads = uploads;
        this.storage = storage;
        this.bucket = bucket;
        this.users = users;
    }

    public long upload(long userId, MultipartFile file) {
        var actor = users.findProfileById(userId);
        if (actor == null || !Integer.valueOf(0).equals(actor.getStatus()))
            throw new SubmissionException(403, "ACCOUNT_DISABLED", "账号不可用");
        if (file == null || file.isEmpty())
            throw new SubmissionException(422, "MEDIA_INVALID", "请选择非空头像");
        if (file.getSize() > MAX_BYTES)
            throw new SubmissionException(413, "FILE_TOO_LARGE", "头像不能超过 5 MiB");
        if (!slots.tryAcquire())
            throw new SubmissionException(503, "BUSY", "头像处理中，请稍后重试");

        Path temp = null;
        UploadMapper.Upload upload = null;
        try {
            temp = Files.createTempFile("vibestream-avatar-", ".upload");
            long size = copyBounded(file, temp);
            ImageInfo image = inspect(temp);
            String name = safeName(file.getOriginalFilename(), image.extension());
            String key = "uploads/avatars/" + userId + "/" + UUID.randomUUID() + "." + image.extension();
            upload = new UploadMapper.Upload(userId, bucket, key, name);
            if (uploads.reserveAvatar(upload) != 1)
                throw new SubmissionException(503, "SERVICE_UNAVAILABLE", "暂时无法处理头像，请重试");

            storage.putObject(b -> b.bucket(bucket).key(key).contentType(image.contentType()), RequestBody.fromFile(temp));
            if (uploads.readyAvatar(upload.getId(), image.contentType(), size, image.width(), image.height()) != 1)
                throw new SubmissionException(409, "MEDIA_EXPIRED", "本次头像上传已过期，请重新上传");
            return upload.getId();
        } catch (IOException e) {
            abandon(upload);
            log.error("头像临时文件处理失败 fileId={}", upload == null ? null : upload.getId(), e);
            throw new SubmissionException(503, "SERVICE_UNAVAILABLE", "暂时无法处理头像，请重试");
        } catch (SdkException e) {
            abandon(upload);
            log.error("头像对象写入失败 fileId={}", upload == null ? null : upload.getId(), e);
            throw new SubmissionException(503, "STORAGE_UNAVAILABLE", "头像存储暂不可用，请稍后重试");
        } catch (RuntimeException e) {
            abandon(upload);
            throw e;
        } finally {
            if (temp != null) try { Files.deleteIfExists(temp); }
            catch (IOException e) { log.warn("未能删除头像临时文件", e); }
            slots.release();
        }
    }

    private static long copyBounded(MultipartFile file, Path target) throws IOException {
        long total = 0;
        byte[] buffer = new byte[8192];
        try (InputStream in = file.getInputStream(); var out = Files.newOutputStream(target)) {
            int count;
            while ((count = in.read(buffer)) != -1) {
                total += count;
                if (total > MAX_BYTES)
                    throw new SubmissionException(413, "FILE_TOO_LARGE", "头像不能超过 5 MiB");
                out.write(buffer, 0, count);
            }
        }
        if (total == 0) throw new SubmissionException(422, "MEDIA_INVALID", "请选择非空头像");
        return total;
    }

    private static ImageInfo inspect(Path path) throws IOException {
        try (ImageInputStream input = ImageIO.createImageInputStream(path.toFile())) {
            if (input == null) throw invalidImage();
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw unsupportedImage();
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName();
                boolean jpeg = "JPEG".equalsIgnoreCase(format) || "JPG".equalsIgnoreCase(format);
                boolean png = "PNG".equalsIgnoreCase(format);
                if (!jpeg && !png) throw unsupportedImage();
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION)
                    throw new SubmissionException(422, "MEDIA_INVALID", "头像尺寸不能超过 4096 × 4096 像素");
                if (reader.read(0) == null) throw invalidImage();
                return jpeg ? new ImageInfo("image/jpeg", "jpg", width, height)
                            : new ImageInfo("image/png", "png", width, height);
            } finally {
                reader.dispose();
            }
        } catch (SubmissionException e) {
            throw e;
        } catch (RuntimeException | IOException e) {
            throw new SubmissionException(422, "MEDIA_INVALID", "头像文件无效或已损坏");
        }
    }

    private static String safeName(String original, String extension) {
        if (original == null || original.isBlank()) return "avatar." + extension;
        String name = original.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 255 || name.chars().anyMatch(Character::isISOControl))
            return "avatar." + extension;
        return name;
    }

    private void abandon(UploadMapper.Upload upload) {
        if (upload == null || upload.getId() == null) return;
        try { uploads.abandon(upload.getId()); }
        catch (RuntimeException e) { log.error("标记头像上传失败时数据库不可用，将由过期清理处理 fileId={}", upload.getId(), e); }
    }

    private static SubmissionException invalidImage() {
        return new SubmissionException(422, "MEDIA_INVALID", "头像文件无效或已损坏");
    }

    private static SubmissionException unsupportedImage() {
        return new SubmissionException(415, "MEDIA_TYPE_UNSUPPORTED", "头像仅支持 JPEG 或 PNG 图片");
    }

    private record ImageInfo(String contentType, String extension, int width, int height) {}
}
