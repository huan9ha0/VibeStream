package com.vibestream.media.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vibestream.media.exception.SubmissionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class VideoProbe {
    public record Info(long durationMs,int width,int height) {}
    private static final Set<String> BRANDS = Set.of("isom","iso2","iso3","iso4","iso5","iso6","mp41","mp42","avc1","M4V ","dash");
    private final String executable;
    private final ObjectMapper json;
    /** 允许的 H.264 Profile：排除 High 10 / 4:2:2 / 4:4:4 等硬件普遍不支持的规格。 */
    private static final Set<String> ALLOWED_PROFILES = Set.of(
            "constrained baseline", "baseline", "main", "high", "extended");

    private final long maxBitRate;
    private final double maxFrameRate;

    public VideoProbe(@Value("${storage.ffprobe:ffprobe}") String executable,ObjectMapper json,
                      @Value("${storage.max-video-bitrate:8000000}") long maxBitRate,
                      @Value("${storage.max-frame-rate:60}") double maxFrameRate) {
        this.executable=executable;
        this.json=json;
        this.maxBitRate=maxBitRate;
        this.maxFrameRate=maxFrameRate;
    }

    public Info inspect(Path file) {
        // ffprobe 用 -f mov 强制解析，非 MP4 家族的文件会直接失败并被误报成"文件损坏"。
        // 先看文件头：已知的其他容器返回 415（格式不支持），其余仍按损坏处理（422）。
        String foreign = foreignContainer(file);
        if (foreign != null) throw unsupported("仅支持 MP4 容器，检测到 " + foreign);
        Process probe;
        try {
            probe=new ProcessBuilder(executable,"-v","error","-protocol_whitelist","file","-f","mov",
                    "-enable_drefs","0","-use_absolute_path","0","-max_streams","8","-count_packets",
                    "-show_entries","format=duration,bit_rate:format_tags=major_brand,compatible_brands:stream=codec_type,codec_name,profile,width,height,duration,bit_rate,avg_frame_rate,nb_read_packets:stream_disposition=attached_pic",
                    "-of","json",file.toString()).redirectErrorStream(true).start();
        } catch (IOException e) {
            log.error("无法启动视频校验程序",e);
            throw new SubmissionException(503,"SERVICE_UNAVAILABLE","视频校验暂不可用");
        }
        try (var output=probe.getInputStream()) {
            if (!probe.waitFor(20,TimeUnit.SECONDS) || probe.exitValue()!=0) throw invalid("文件损坏或无法解析");
            byte[] bytes=output.readNBytes(16385);
            if (bytes.length>16384) throw invalid("视频轨道信息异常");
            return metadata(json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(bytes));
        } catch (IOException e) {
            throw invalid("文件损坏或不是有效的 MP4 视频");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SubmissionException(503,"SERVICE_UNAVAILABLE","视频校验已中断");
        } finally {
            if (probe.isAlive()) probe.destroyForcibly();
        }
    }

    private Info metadata(JsonNode data) {
        if(data==null) throw invalid("未找到视频信息");
        var format=data.path("format");
        var tags=format.path("tags");
        String major=tags.path("major_brand").asText();
        String compatible=tags.path("compatible_brands").asText();
        boolean mp4=BRANDS.contains(major);
        for(int i=0;!mp4 && i+4<=compatible.length();i+=4) mp4=BRANDS.contains(compatible.substring(i,i+4));
        if (!mp4 || major.startsWith("qt") || major.startsWith("3g")) throw unsupported("仅支持 MP4 容器");
        long duration=milliseconds(format.path("duration").asText());
        Info info=null;
        for (var stream:data.path("streams")) {
            String type=stream.path("codec_type").asText(), codec=stream.path("codec_name").asText();
            if ("data".equals(type)) continue;
            if (stream.path("nb_read_packets").asLong()<=0) throw invalid("轨道没有可读取的数据");
            if (stream.has("duration")) milliseconds(stream.path("duration").asText());
            if ("audio".equals(type) && "aac".equals(codec)) continue;
            if (!"video".equals(type) || !"h264".equals(codec) || info!=null ||
                    stream.path("disposition").path("attached_pic").asInt()!=0)
                throw unsupported("请选择单路 H.264 视频，音频须为 AAC");
            int width=stream.path("width").asInt(), height=stream.path("height").asInt();
            if(width<=0 || height<=0) throw invalid("无法读取视频尺寸");
            // Profile：High 4:4:4 之类虽然合法，但手机/电视普遍无法硬解。
            String profile=stream.path("profile").asText("");
            if(!profile.isBlank() && !ALLOWED_PROFILES.contains(profile.toLowerCase(Locale.ROOT)))
                throw unsupported("视频编码规格不受支持，请使用 H.264 Baseline/Main/High");
            // 帧率：avg_frame_rate 形如 "30000/1001"。
            double fps=framesPerSecond(stream.path("avg_frame_rate").asText());
            if(fps>maxFrameRate) throw invalid("视频帧率不能超过 "+(long)maxFrameRate+" fps");
            // 码率：视频轨缺失时回退到容器总码率；都拿不到则跳过（不能因此误拒）。
            long bitRate=number(stream.path("bit_rate").asText());
            if(bitRate<=0) bitRate=number(format.path("bit_rate").asText());
            if(bitRate>maxBitRate)
                throw invalid("视频码率不能超过 "+(maxBitRate/1_000_000)+" Mbps");
            info=new Info(duration,width,height);
        }
        if(info==null) throw invalid("文件里没有视频轨道");
        return info;
    }

    /** ffprobe 的 "N/A" 或空串返回 0，表示未知。 */
    private long number(String value) {
        if (value == null || value.isBlank() || "N/A".equalsIgnoreCase(value)) return 0;
        try {
            return new BigDecimal(value).longValue();
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private double framesPerSecond(String value) {
        if (value == null || value.isBlank() || "N/A".equalsIgnoreCase(value)) return 0;
        try {
            int slash = value.indexOf('/');
            if (slash < 0) return Double.parseDouble(value);
            double numerator = Double.parseDouble(value.substring(0, slash));
            double denominator = Double.parseDouble(value.substring(slash + 1));
            return denominator == 0 ? 0 : numerator / denominator;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 通过文件头识别常见的非 MP4 容器；无法识别或本身就是 MP4 时返回 null。 */
    private String foreignContainer(Path file) {
        byte[] head = new byte[12];
        int read;
        try (var input = java.nio.file.Files.newInputStream(file)) {
            read = input.readNBytes(head, 0, head.length);
        } catch (IOException e) {
            return null;   // 读不了就交给 ffprobe 判断
        }
        if (read >= 8 && head[4] == 'f' && head[5] == 't' && head[6] == 'y' && head[7] == 'p') {
            return null;   // ISO BMFF（MP4/MOV），后续由 brand 白名单判定
        }
        if (read >= 4 && (head[0] & 0xFF) == 0x1A && (head[1] & 0xFF) == 0x45
                && (head[2] & 0xFF) == 0xDF && (head[3] & 0xFF) == 0xA3) return "WebM/Matroska";
        if (read >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                && head[8] == 'A' && head[9] == 'V' && head[10] == 'I') return "AVI";
        if (read >= 4 && head[0] == 'O' && head[1] == 'g' && head[2] == 'g' && head[3] == 'S') return "Ogg";
        if (read >= 3 && head[0] == 'F' && head[1] == 'L' && head[2] == 'V') return "FLV";
        return null;
    }

    private long milliseconds(String seconds) {
        try {
            BigDecimal value=new BigDecimal(seconds).movePointRight(3);
            if(value.signum()<=0 || value.compareTo(BigDecimal.valueOf(60000))>0) throw invalid("视频时长须在 60 秒以内");
            return value.setScale(0,RoundingMode.CEILING).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) { throw invalid("无法读取视频时长"); }
    }
    private SubmissionException invalid(String message) {return new SubmissionException(422,"MEDIA_INVALID",message);}
    private SubmissionException unsupported(String message) {return new SubmissionException(415,"MEDIA_TYPE_UNSUPPORTED",message);}
}
