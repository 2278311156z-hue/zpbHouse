package io.zpb.house.security;

import io.zpb.house.exception.ApiError;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 小型内网按实际客户端地址限制连续失败的次数，使用单调时间。 */
public final class LoginAttempts {
    private static final long WINDOW = TimeUnit.MINUTES.toNanos(1);

    private record Window(long start, int count) {}

    private final Map<String, Window> failures = new HashMap<>();

    public synchronized void begin(String address) {
        long now = System.nanoTime();
        failures.values().removeIf(attempt -> now - attempt.start() >= WINDOW);
        var entry = failures.getOrDefault(address, new Window(now, 0));
        if (entry.count() >= 8) throw new ApiError(429, "登录尝试过于频繁，请一分钟后再试");
        failures.put(address, new Window(entry.start(), entry.count() + 1));
    }

    public synchronized void success(String address) {
        failures.remove(address);
    }
}
