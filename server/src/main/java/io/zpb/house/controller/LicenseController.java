package io.zpb.house.controller;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import io.zpb.house.model.Actor;
import io.zpb.license.LicenseClient;
import io.zpb.license.LicenseException;
import io.zpb.license.LicenseInfo;
import io.zpb.license.LicenseStatus;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/license")
public record LicenseController(LicenseClient client) {
    private static final JsonFactory JSON = new JsonFactory();
    private static final int MAX_BODY = 32768;

    public record State(LicenseStatus status, Long expiresAt, boolean permanent, long serverTime, String reason) {}

    @GetMapping("/info")
    public LicenseInfo info() {
        Actor.requireAdmin();
        return client.current();
    }

    @GetMapping("/status")
    public State status() {
        var info = client.current();
        return new State(info.status(), info.expiresAt(), info.permanent(), info.serverTime(), info.reason());
    }

    @PostMapping("/activate")
    public ResponseEntity<?> activate(HttpServletRequest request) {
        Actor.requireAdmin();
        String code;
        try {
            var type = MediaType.parseMediaType(request.getContentType());
            if (!type.getType().equalsIgnoreCase("application")
                    || !type.getSubtype().equalsIgnoreCase("json")
                    || (type.getCharset() != null && !type.getCharset().equals(StandardCharsets.UTF_8))
                    || request.getQueryString() != null) {
                return invalid();
            }
            byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
            if (body.length > MAX_BODY) {
                return failure(400, "INVALID_CODE", "授权码过长，请重新复制。");
            }
            // 请求体只允许一个字符串字段。拒绝重复键与类型转换，不记录包含授权码的解析错误。
            try (var parser = JSON.createParser(StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(body))
                    .toString())) {
                if (parser.nextToken() != JsonToken.START_OBJECT
                        || parser.nextToken() != JsonToken.FIELD_NAME
                        || !"licenseCode".equals(parser.currentName())
                        || parser.nextToken() != JsonToken.VALUE_STRING) {
                    return invalid();
                }
                code = parser.getText();
                if (parser.nextToken() != JsonToken.END_OBJECT || parser.nextToken() != null) return invalid();
            }
        } catch (IOException | IllegalArgumentException ex) {
            return invalid();
        }
        try {
            return ResponseEntity.ok(client.activate(code));
        } catch (LicenseException ex) {
            int status =
                    switch (ex.code()) {
                        case "NOT_EXTENDED", "ALREADY_PERMANENT" -> 409;
                        case "ID_MISMATCH", "CODE_EXPIRED", "CLOCK_ERROR" -> 422;
                        case "STORAGE_ERROR", "ID_UNAVAILABLE", "KEY_UNAVAILABLE" -> 503;
                        default -> 400;
                    };
            return failure(status, ex.code(), ex.getMessage());
        }
    }

    private ResponseEntity<?> invalid() {
        return failure(400, "INVALID_REQUEST", "请仅提交包含授权码的 JSON 对象。");
    }

    private ResponseEntity<?> failure(int status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("code", code, "message", message));
    }
}
