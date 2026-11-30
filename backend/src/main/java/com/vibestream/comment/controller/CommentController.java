package com.vibestream.comment.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.vibestream.comment.dto.CommentPage;
import com.vibestream.comment.service.CommentPublishService;
import com.vibestream.comment.service.CommentDeleteService;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.HttpStatus;
import com.vibestream.comment.service.CommentException;
import com.vibestream.comment.service.CommentListService;
import com.vibestream.common.ApiResponse;
import com.vibestream.common.exception.InvalidArgumentException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;
import com.vibestream.comment.service.CommentLikeService;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1")
public class CommentController {
    private static final Set<String> PARAMETERS = Set.of("sort", "cursor", "includeCommentCount");
    private final CommentListService service;
    private final CommentPublishService publisher;
    private final CommentLikeService likes;
    private final CommentDeleteService deletion;

    @GetMapping("/videos/{videoId}/comments")
    public ResponseEntity<ApiResponse<CommentPage>> list(@PathVariable long videoId,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "false") boolean includeCommentCount, HttpServletRequest request) {
        for (var parameter : request.getParameterMap().entrySet()) {
            String key = parameter.getKey();
            if (!PARAMETERS.contains(key) || parameter.getValue().length != 1
                    || (!"cursor".equals(key) && parameter.getValue()[0].isBlank())) {
                throw new InvalidArgumentException("查询参数无效");
            }
        }
        var page = service.list(videoId, sort == null ? "hot" : sort, cursor, includeCommentCount);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ApiResponse<>(
                "OK", "成功", page, (String) request.getAttribute("requestId")));
    }

    @GetMapping("/comments/{root}/replies")
    public ResponseEntity<ApiResponse<CommentPage.Replies>> replies(@PathVariable long root,
            @RequestParam(required = false) String cursor, HttpServletRequest request) {
        if (request.getParameterMap().entrySet().stream().anyMatch(p ->
                !p.getKey().equals("cursor") || p.getValue().length != 1)) {
            throw new InvalidArgumentException("回复每页固定 10 条，只接受 cursor 参数");
        }
        return ok(service.replies(root, cursor), request);
    }

    @PostMapping("/videos/{videoId}/comments")
    public ResponseEntity<ApiResponse<CommentPage.Item>> publish(@PathVariable long videoId,
            @RequestBody JsonNode body, HttpServletRequest request) {
        if (body == null || !body.isObject() || !body.path("content").isTextual()
                || body.size() != (body.has("replyToCommentId") ? 2 : 1)) {
            throw new InvalidArgumentException("请输入评论正文，仅可附带 replyToCommentId");
        }
        Long target = null;
        if (body.has("replyToCommentId")) {
            var id = body.get("replyToCommentId");
            try {
                if (!id.isTextual() || !id.textValue().matches("[1-9][0-9]{0,18}")) throw new NumberFormatException();
                target = Long.parseLong(id.textValue());
            } catch (NumberFormatException invalid) {
                throw new InvalidArgumentException("回复目标必须是正整数字符串");
            }
        }
        var result = publisher.publish(videoId, StpUtil.getLoginIdAsLong(), body.get("content").textValue(), target);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("OK", "成功", result, (String) request.getAttribute("requestId")));
    }

    @DeleteMapping("/comments/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        deletion.delete(StpUtil.getLoginIdAsLong(), id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping("/comments/viewer-states")
    public ResponseEntity<ApiResponse<CommentLikeService.ViewerStates>> viewerStates(
            @RequestParam(required = false) List<Long> commentIds, HttpServletRequest request) {
        if (request.getParameterMap().size() != 1 || request.getParameterValues("commentIds") == null
                || request.getParameterValues("commentIds").length != 1) {
            throw new InvalidArgumentException("仅接受一个 commentIds 参数");
        }
        return ok(likes.states(StpUtil.getLoginIdAsLong(), commentIds), request);
    }

    @RequestMapping(value = "/comments/{id}/like", method = {RequestMethod.PUT, RequestMethod.DELETE})
    public ResponseEntity<Void> like(@PathVariable long id, HttpServletRequest request) {
        likes.change(StpUtil.getLoginIdAsLong(), id, "PUT".equals(request.getMethod()));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private <T> ResponseEntity<ApiResponse<T>> ok(T data, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ApiResponse<>(
                "OK", "成功", data, (String) request.getAttribute("requestId")));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> malformedBody(HttpServletRequest request) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>("INVALID_ARGUMENT", "请求体必须是有效的 JSON 对象", null,
                        (String) request.getAttribute("requestId")));
    }

    @ExceptionHandler(CommentException.class)
    public ResponseEntity<ApiResponse<Void>> handle(CommentException error, HttpServletRequest request) {
        return ResponseEntity.status(error.status()).cacheControl(CacheControl.noStore()).body(
                new ApiResponse<>(error.code(), error.getMessage(), null, (String) request.getAttribute("requestId")));
    }
}
