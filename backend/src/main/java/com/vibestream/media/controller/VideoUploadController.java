package com.vibestream.media.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import com.vibestream.media.service.VideoUploadService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.ServletException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;

@RestController
@RequiredArgsConstructor
public class VideoUploadController {
    private final VideoUploadService uploads;
    public record Uploaded(String fileId) {}

    @PostMapping(value="/api/v1/media/uploads",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<Uploaded>> upload(@RequestParam(required=false) String purpose,
            @RequestParam(required=false) MultipartFile file,HttpServletRequest request) throws IOException, ServletException {
        var parts=request.getParts();
        if(!"VIDEO".equals(purpose) || file==null || request.getQueryString()!=null || parts.size()!=2
                || parts.stream().noneMatch(part -> "purpose".equals(part.getName()))
                || parts.stream().noneMatch(part -> "file".equals(part.getName())))
            throw new InvalidArgumentException("仅接受 purpose=VIDEO 和一个视频文件");
        long id=uploads.upload(StpUtil.getLoginIdAsLong(),file);
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("OK","成功",new Uploaded(Long.toString(id)),(String)request.getAttribute("requestId")));
    }
}
