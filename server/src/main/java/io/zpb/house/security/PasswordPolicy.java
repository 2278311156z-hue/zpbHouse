package io.zpb.house.security;

import io.zpb.house.exception.ApiError;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;

/** 创建、重置和主动改密共用同一套规则。登录仍支持旧库的密码格式。 */
public final class PasswordPolicy {
    private static final String DEFAULT_USER_PASSWORD = "123456";
    private static final int MIN_CHARACTERS = 6;
    private final PasswordEncoder encoder = passwordEncoder();
    private final String dummy = encoder.encode(UUID.randomUUID().toString());

    public String forCreation(String password, boolean initial) {
        if (!initial && (password == null || password.isEmpty())) return hash(DEFAULT_USER_PASSWORD);
        return hash(password);
    }

    private static PasswordEncoder passwordEncoder() {
        // 新密码使用带版本前缀的 PBKDF2，保留无前缀 BCrypt 旧账号的登录和改密能力。
        String scheme = "pbkdf2-sha256-600k";
        var pbkdf2 = new Pbkdf2PasswordEncoder(
                "", 16, 600_000, Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
        var passwords = new DelegatingPasswordEncoder(scheme, Map.of(scheme, pbkdf2));
        passwords.setDefaultPasswordEncoderForMatches(new BCryptPasswordEncoder(11));
        return passwords;
    }

    public String hash(String value) {
        if (value == null || value.codePointCount(0, value.length()) < MIN_CHARACTERS) {
            throw new ApiError(400, "密码至少 6 个字符");
        }
        return encoder.encode(value);
    }

    public boolean matches(String value, String digest) {
        if (value == null || value.isEmpty()) return false;
        // 未登记的手机号也进行密码验证，避免直接跳过计算。
        if (digest == null) digest = dummy;
        // 旧库不可能含有超过 BCrypt 字节范围的密码，避免按相同前缀误匹配。
        if (digest.startsWith("$2") && value.getBytes(StandardCharsets.UTF_8).length > 72) return false;
        return encoder.matches(value, digest);
    }
}
