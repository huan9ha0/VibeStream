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
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class VideoProbe {
    public record Info(long durationMs,int width,int height) {}
    private static final Set<String> BRANDS = Set.of("isom","iso2","iso3","iso4","iso5","iso6","mp41","mp42","avc1","M4V ","dash");
    private final String executable;
    private final ObjectMapper json;
    public VideoProbe(@Value("${storage.ffprobe:ffprobe}") String executable,ObjectMapper json) {
        this.executable=executable;
        this.json=json;
    }

    public Info inspect(Path file) {
        Process probe;
        try {
            probe=new ProcessBuilder(executable,"-v","error","-protocol_whitelist","file","-f","mov",
                    "-enable_drefs","0","-use_absolute_path","0","-max_streams","8","-count_packets",
                    "-show_entries","format=duration:format_tags=major_brand,compatible_brands:stream=codec_type,codec_name,width,height,duration,nb_read_packets:stream_disposition=attached_pic",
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
            info=new Info(duration,width,height);
        }
        if(info==null) throw invalid("文件里没有视频轨道");
        return info;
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
