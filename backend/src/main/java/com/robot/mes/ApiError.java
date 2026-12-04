package com.robot.mes;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

public class ApiError extends RuntimeException {
    public final HttpStatus status;
    public ApiError(HttpStatus status, String message) { super(message); this.status = status; }
    public static ApiError bad(String message) { return new ApiError(HttpStatus.BAD_REQUEST, message); }
    public static ApiError conflict(String message) { return new ApiError(HttpStatus.CONFLICT, message); }
    public static ApiError missing() { return new ApiError(HttpStatus.NOT_FOUND, "记录不存在"); }
}

@RestControllerAdvice
class ErrorAdvice {
    @ExceptionHandler(ApiError.class)
    org.springframework.http.ResponseEntity<?> business(ApiError e) {
        return org.springframework.http.ResponseEntity.status(e.status).body(Map.of("message", e.getMessage()));
    }
    @ExceptionHandler(FeishuIntegrationException.class)
    org.springframework.http.ResponseEntity<?> feishu(FeishuIntegrationException e) {
        return org.springframework.http.ResponseEntity.status(e.status).body(Map.of("message", e.getMessage()));
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String,String> invalid(MethodArgumentNotValidException e) {
        var field = e.getBindingResult().getFieldErrors().getFirst();
        return Map.of("message", field.getField() + ": " + field.getDefaultMessage());
    }
    @ExceptionHandler(AccessDeniedException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    Map<String,String> forbidden() { return Map.of("message", "当前角色无权执行此操作"); }
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    Map<String,String> tooLarge() { return Map.of("message", "附件不能超过 10MB"); }
    @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class,
        org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
        org.springframework.web.bind.MissingServletRequestParameterException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String,String> malformed() { return Map.of("message", "请求参数格式不正确"); }
}
