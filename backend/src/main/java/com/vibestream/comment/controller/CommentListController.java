package com.vibestream.comment.controller;

import com.vibestream.comment.dto.CommentPage;
import com.vibestream.comment.service.CommentListException;
import com.vibestream.comment.service.CommentListService;
import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/videos/{videoId}/comments")
public class CommentListController {
    private static final Set<String> PARAMETERS = Set.of("sort", "limit", "cursor");
    private final CommentListService service;

    @GetMapping
    public ResponseEntity<ApiResponse<CommentPage>> list(@PathVariable long videoId,
            @RequestParam(required = false) String sort, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor, HttpServletRequest request) {
        for (var parameter : request.getParameterMap().entrySet()) {
            String key = parameter.getKey();
            if (!PARAMETERS.contains(key) || parameter.getValue().length != 1
                    || (!"cursor".equals(key) && parameter.getValue()[0].isBlank())) {
                throw new InvalidArgumentException("查询参数无效");
            }
        }
        var page = service.list(videoId, sort == null ? "hot" : sort, limit == null ? 20 : limit, cursor);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ApiResponse<>(
                "OK", "成功", page, (String) request.getAttribute("requestId")));
    }

    @ExceptionHandler(CommentListException.class)
    public ResponseEntity<ApiResponse<Void>> handle(CommentListException error, HttpServletRequest request) {
        return ResponseEntity.status(error.status()).cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>(error.code(), error.getMessage(), null, (String) request.getAttribute("requestId")));
    }
}
