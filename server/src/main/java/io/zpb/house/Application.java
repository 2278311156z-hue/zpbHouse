package io.zpb.house;

import io.zpb.license.LicenseClient;
import io.zpb.license.LicenseClients;
import io.zpb.license.LicenseException;
import io.zpb.license.LicenseKeys;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@SpringBootApplication
@EnableScheduling
public class Application {
    // 发行模式只能由打包步骤决定，不能通过客户端请求或运行时参数切换。
    static final boolean DEMO = readEdition();

    private static boolean readEdition() {
        try {
            return switch (new ClassPathResource("edition.txt").getContentAsString(StandardCharsets.US_ASCII).trim()) {
                case "demo" -> true;
                case "prod" -> false;
                default -> throw new IllegalStateException("请检查房管服务构建模式");
            };
        } catch (IOException ex) {
            throw new IllegalStateException("请重新构建房管服务", ex);
        }
    }

    public static void main(String[] args) {
        if (DEMO) System.setProperty("server.address", "127.0.0.1");
        var app = new SpringApplication(Application.class);
        app.setAddCommandLineProperties(false);
        app.run(args);
        // 启动器显式开启进程控制，普通命令行运行不依赖标准输入。
        if (Boolean.getBoolean("house.stdio")) {
            Thread.ofPlatform().daemon().name("house-launcher-control").start(Application::watchLauncher);
        }
    }

    private static void watchLauncher() {
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null && !line.replace("\uFEFF", "").trim().equals("STOP")) {
                // 忽略与停服无关的内容。
            }
        } catch (IOException ignored) {
            // 启动器异常退出时管道也会断开。
        }
        System.exit(0);
    }

    @Bean
    Lan lan() {
        return DEMO ? Lan.loopback() : Lan.detect();
    }

    @Bean(destroyMethod = "close")
    LicenseClient licenseClient(Db db) throws IOException {
        var pem = new ClassPathResource("license-keys/main.pub.pem");
        if (!pem.exists()) throw new IllegalStateException("缺少正式或演示公钥 main.pub.pem，请检查打包参数");
        var key = LicenseKeys.parsePem(pem.getContentAsString(StandardCharsets.US_ASCII));
        var directory = db.dir().resolve("license");
        return DEMO ? LicenseClients.open("house-manager-demo", directory, Map.of("main", key))
                : LicenseClients.openForDevice("house-manager", directory, Map.of("main", key));
    }
}

@Component
record LicenseCheckpoint(LicenseClient client) {
    @Scheduled(initialDelay = 60_000, fixedRate = 60_000)
    public void save() {
        try {
            client.checkpoint();
        } catch (LicenseException ex) {
            LoggerFactory.getLogger(LicenseCheckpoint.class).warn("授权状态落盘失败，将重试 [{}]", ex.code());
        }
    }
}
