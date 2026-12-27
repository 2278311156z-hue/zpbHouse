package io.zpb.house.security;

import io.zpb.license.LicenseClient;
import io.zpb.license.LicenseException;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public record LicenseCheckpoint(LicenseClient client) {
    @Scheduled(initialDelay = 60_000, fixedRate = 60_000)
    public void save() {
        try {
            client.checkpoint();
        } catch (LicenseException ex) {
            LoggerFactory.getLogger(LicenseCheckpoint.class).warn("授权状态落盘失败，将重试 [{}]", ex.code());
        }
    }
}
