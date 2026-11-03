package com.vibestream.video.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.converter.HttpMessageNotReadableException;
import com.vibestream.video.service.VideoPublishService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class VideoPublishController {
    private final VideoPublishService publisher;
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> invalidJson(HttpServletRequest request) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("INVALID_ARGUMENT","请求需要有效的 JSON",null,(String)request.getAttribute("requestId")));
    }
    @PostMapping(value="/api/v1/videos",consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> publish(@RequestBody JsonNode body) {
        if(body==null || !body.isObject() || body.size()!=2 || !body.path("caption").isTextual()
                || !body.path("videoFileId").isTextual()) throw new InvalidArgumentException("需要 videoFileId 和 caption");
        long id;
        try {
            String text=body.get("videoFileId").textValue();
            if(!text.matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
            id=Long.parseLong(text);
        } catch(NumberFormatException e) { throw new InvalidArgumentException("文件编号必须为正整数字符串"); }
        boolean created=publisher.publish(StpUtil.getLoginIdAsLong(),id,body.get("caption").textValue());
        return ResponseEntity.status(created?201:200).cacheControl(CacheControl.noStore()).build();
    }
}
