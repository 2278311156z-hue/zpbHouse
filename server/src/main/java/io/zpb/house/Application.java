package io.zpb.house;

import io.zpb.house.dao.Db;
import io.zpb.house.dao.WindowsBackupDisks;
import io.zpb.house.network.HouseDiscovery;
import io.zpb.house.network.LanMonitor;
import io.zpb.house.service.BackupMirror;
import io.zpb.license.LicenseClient;
import io.zpb.license.LicenseClients;
import io.zpb.license.LicenseKeys;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class Application {
    // 发行模式只能由打包步骤决定，不能通过客户端请求或运行时参数切换。
    public static final boolean DEMO = readEdition();

    private static boolean readEdition() {
        try {
            return switch (new ClassPathResource("edition.txt")
                    .getContentAsString(StandardCharsets.US_ASCII)
                    .trim()) {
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
            while ((line = input.readLine()) != null
                    && !line.replace("\uFEFF", "").trim().equals("STOP")) {
                // 忽略与停服无关的内容。
            }
        } catch (IOException ignored) {
            // 启动器异常退出时管道也会断开。
        }
        System.exit(0);
    }

    /** 仅默认安装和便携数据目录自动启用。演示、隔离验证及临时数据目录不接触外部磁盘。 */
    @Bean
    public BackupMirror backupMirror(Db db) {
        String common = System.getenv("ProgramData");
        Path portable = Path.of(System.getProperty("user.home"), ".zpb", "house");
        boolean installed = common != null && db.dir().equals(Path.of(common, "QijuHouse"));
        boolean enabled = !DEMO && (installed || db.dir().equals(portable));
        return new BackupMirror(db, enabled ? new WindowsBackupDisks() : null);
    }

    @Bean
    public LanMonitor lanMonitor(HouseDiscovery discovery) {
        return new LanMonitor(discovery, DEMO);
    }

    @Bean(destroyMethod = "close")
    public LicenseClient licenseClient(Db db) throws IOException {
        var pem = new ClassPathResource("license-keys/main.pub.pem");
        if (!pem.exists()) throw new IllegalStateException("缺少正式或演示公钥 main.pub.pem，请检查打包参数");
        var key = LicenseKeys.parsePem(pem.getContentAsString(StandardCharsets.US_ASCII));
        var directory = db.dir().resolve("license");
        return DEMO
                ? LicenseClients.open("house-manager-demo", directory, Map.of("main", key))
                : LicenseClients.openForDevice("house-manager", directory, Map.of("main", key));
    }
}
