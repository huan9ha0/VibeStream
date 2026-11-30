package com.vibestream.common.exception;

import com.vibestream.common.ApiResponse;
import com.vibestream.media.exception.MediaSigningException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.errors.RetriableException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.UUID;
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // 处理业务代码主动抛出的参数异常
    @ExceptionHandler(InvalidArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidArgument(
            InvalidArgumentException exception,
            HttpServletRequest request) {

        return badRequest(exception.getMessage(), request);
    }

    // 处理 Spring 转换参数失败，例如 lastId=abc
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(
            MethodArgumentTypeMismatchException exception,
            HttpServletRequest request) {

        return badRequest(
                "参数 " + exception.getName() + " 格式不正确",
                request
        );
    }

    private ResponseEntity<ApiResponse<Void>> badRequest(
            String message,
            HttpServletRequest request) {

        return error(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", message, request);
    }

    // 点赞链路每用户限流：客户端可随意生成新 operationId，不限流会撑爆 Redis 绑定。
    @ExceptionHandler(RateLimitedException.class)
    public ResponseEntity<ApiResponse<Void>> handleRateLimited(
            RateLimitedException exception,
            HttpServletRequest request) {

        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("RATE_LIMITED", exception.getMessage(), null, requestId(request)));
    }

    // 背压：下游消费跟不上时暂停接单，避免「接口成功但积压越过保留期被丢弃」。
    @ExceptionHandler(ServiceBusyException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusy(
            ServiceBusyException exception,
            HttpServletRequest request) {

        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "5")
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>("SERVICE_BUSY", exception.getMessage(), null, requestId(request)));
    }

    private String requestId(HttpServletRequest request) {
        String requestId =
                (String) request.getAttribute("requestId");

        // 参数转换可能在进入 Controller 方法之前失败
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
            request.setAttribute("requestId", requestId);
        }

        return requestId;
    }

    private ResponseEntity<ApiResponse<Void>> error(
            HttpStatus status,
            String code,
            String message,
            HttpServletRequest request) {

        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(new ApiResponse<>(code, message, null, requestId(request)));
    }

    @ExceptionHandler({
            DataAccessResourceFailureException.class,
            TransientDataAccessResourceException.class,
            QueryTimeoutException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleDatabaseUnavailable(
            Exception exception,
            HttpServletRequest request) {

        return serverError(
                503,
                "SERVICE_UNAVAILABLE",
                "服务暂时不可用，请稍后重试",
                exception,
                request
        );
    }

    @ExceptionHandler(MediaSigningException.class)
    public ResponseEntity<ApiResponse<Void>> handleSigningFailure(
            MediaSigningException exception,
            HttpServletRequest request) {

        return serverError(
                503,
                "STORAGE_UNAVAILABLE",
                "暂时无法生成文件访问地址",
                exception,
                request
        );
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(
            Exception exception,
            HttpServletRequest request) throws Exception {

        // Spring 自带的 HTTP 错误继续由框架处理，
        // 例如请求方法不支持时应返回 405，不能误改成 500
        if (exception instanceof ErrorResponse) {
            throw exception;
        }

        return serverError(
                500,
                "INTERNAL_ERROR",
                "服务内部错误",
                exception,
                request
        );
    }

    private ResponseEntity<ApiResponse<Void>> serverError(
            int status,
            String code,
            String message,
            Exception exception,
            HttpServletRequest request) {

        String requestId = (String) request.getAttribute("requestId");

        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
            request.setAttribute("requestId", requestId);
        }

        // 只在统一处理处记录一次：带上请求方法与路径，否则日志无法定位是哪个接口。
        log.error("请求失败 requestId={} code={} {} {} exception={}",
                requestId, code, request.getMethod(), request.getRequestURI(),
                exception.getClass().getName(), exception);

        // 热点代码里的隐式异常（NPE/CCE/数组越界）被 JIT 编译后会复用无堆栈异常，
        // 此时上面的日志只有一行、没有调用栈，需要在启动参数加 -XX:-OmitStackTraceInFastThrow。
        if (exception.getStackTrace().length == 0) {
            log.error("异常堆栈为空 requestId={} type={}，JVM fast-throw 已抹掉调用栈；"
                            + "请用 -XX:-OmitStackTraceInFastThrow 重启后复现",
                    requestId, exception.getClass().getName());
        }

        ApiResponse<Void> body = new ApiResponse<>(
                code,
                message,
                null,
                requestId
        );

        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    @ExceptionHandler({
            org.springframework.kafka.KafkaException.class,
            org.apache.kafka.common.KafkaException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleKafkaFailure(
            Exception exception,
            HttpServletRequest request
    ) {
        for (Throwable cause = exception;
             cause != null;
             cause = cause.getCause()) {

            if (cause instanceof RetriableException) {
                return serverError(
                        503,
                        "MESSAGE_SEND_UNCONFIRMED",
                        "操作是否已接收尚未确认，请使用原操作编号重试",
                        exception,
                        request
                );
            }
        }

        return serverError(
                500,
                "INTERNAL_ERROR",
                "消息提交异常",
                exception,
                request
        );
    }

    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public ResponseEntity<ApiResponse<Void>> handleAsyncTimeout(
            AsyncRequestTimeoutException exception,
            HttpServletRequest request
    ) {
        return serverError(
                503,
                "REQUEST_TIMEOUT",
                "请求等待超时，处理结果尚未确认",
                exception,
                request
        );
    }
}

