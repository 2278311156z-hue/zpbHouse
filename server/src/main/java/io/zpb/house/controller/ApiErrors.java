package io.zpb.house.controller;

import io.zpb.house.exception.ApiError;
import java.sql.SQLException;
import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

@RestControllerAdvice
public final class ApiErrors {
    @ExceptionHandler(ApiError.class)
    public ResponseEntity<?> business(ApiError error) {
        return ResponseEntity.status(error.http()).body(Map.of("code", error.code(), "message", error.getMessage()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<?> tooLarge() {
        return business(new ApiError(413, "上传文件不能超过 15 MB"));
    }

    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<?> upload() {
        return business(new ApiError(400, "上传失败，请检查文件和大小"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> unexpected(Exception error) {
        if (error instanceof ErrorResponse response && response.getStatusCode().is4xxClientError()) {
            int status = response.getStatusCode().value();
            return business(new ApiError(status, status == 404 ? "未找到请求的内容" : "请求格式错误，请检查输入"));
        }
        if (error instanceof SQLException sql && (sql.getErrorCode() == 5 || sql.getErrorCode() == 6)) {
            return business(new ApiError(409, "数据正在更新，请刷新后重试"));
        }
        // 避免在日志或响应中回显手机号、密码、授权码和原始请求内容。
        LoggerFactory.getLogger(ApiErrors.class)
                .error(
                        "请求处理失败 [{}] {}",
                        error.getClass().getSimpleName(),
                        error.getStackTrace().length > 0 ? error.getStackTrace()[0] : "");
        return business(new ApiError(500, "SERVER_ERROR", "服务处理失败，请检查存储空间或联系管理员"));
    }
}
