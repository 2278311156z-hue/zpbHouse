package io.zpb.house.service;

import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.network.Lan;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.List;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 登录页和客户端更新接口共用同一份发布状态，策略和签名包一起切换。 */
@Service
public final class ClientReleaseService {
    public record Policy(long build, boolean force) {}

    public record Change(Long build, Boolean force) {}

    public record Overview(long build, boolean force, List<ClientDevices.Device> devices) {}

    public record DownloadInfo(long build, String digest) {}

    @FunctionalInterface
    public interface Upload {
        void transferTo(Path target) throws IOException;
    }

    private record Active(ClientReleasePackage data, boolean force, boolean bundled) {}

    private final Path published;
    private final Path forced;
    private final ClientDevices devices;
    private volatile Active current;

    public ClientReleaseService(Db db, @Value("${house.client.bundle:app/HouseClient.zip}") String bundled) {
        published = db.dir().resolve("client-release/HouseClient.zip");
        forced = published.resolveSibling("HouseClient.force.zip");
        devices = new ClientDevices(db.dir().resolve("client-devices.json"));
        // 策略随文件名持久化，随程序附带的更新版本默认使用普通更新。
        for (Path path : List.of(published, forced, Path.of(bundled))) {
            if (!Files.isRegularFile(path)) continue;
            try {
                var candidate = ClientReleasePackage.verify(path);
                if (candidate.build() > policy().build()) {
                    boolean isBundled = !path.equals(published) && !path.equals(forced);
                    current = new Active(candidate, path.equals(forced), isBundled);
                }
            } catch (Exception ex) {
                LoggerFactory.getLogger(ClientReleaseService.class)
                        .warn("客户端发布包不可用，已跳过 [{}]", ex.getClass().getSimpleName());
            }
        }
    }

    public Policy policy() {
        var active = current;
        return active == null ? new Policy(0, false) : new Policy(active.data.build(), active.force);
    }

    private ClientReleasePackage ready() {
        var release = current;
        if (release == null) throw new ApiError(404, "暂未发布客户端，请联系管理员");
        return release.data;
    }

    public DownloadInfo downloadInfo() {
        var release = ready();
        return new DownloadInfo(release.build(), release.digest());
    }

    public byte[] download() {
        return ready().download();
    }

    public byte[] update() {
        return ready().update();
    }

    private static void requireLocalAdmin(String remoteAddress) {
        Actor.requireAdmin();
        if (!Lan.local(remoteAddress)) throw new ApiError(403, "请从服务端打开客户端后发布");
    }

    private void activate(Path source, ClientReleasePackage next, boolean force) throws IOException {
        Files.move(
                source,
                force ? forced : published,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        current = new Active(next, force, false);
        // 清理失败时重启仍会按版本号选取最新包。
        try {
            Files.deleteIfExists(force ? published : forced);
        } catch (IOException e) {
            LoggerFactory.getLogger(ClientReleaseService.class).warn("上个客户端版本暂未清理");
        }
    }

    /** 先校验权限、大小、签名和版本，全部通过后才替换当前包。 */
    public synchronized long publish(String remoteAddress, long size, Upload file, boolean force) throws IOException {
        requireLocalAdmin(remoteAddress);
        if (size <= 0 || size > ClientReleasePackage.LIMIT) {
            throw new ApiError(400, "请选择不超过 12 MB 的客户端包");
        }
        Files.createDirectories(published.getParent());
        Path stage = Files.createTempFile(published.getParent(), "release-", ".tmp");
        try {
            file.transferTo(stage);
            var release = ClientReleasePackage.verify(stage);
            if (release.build() <= policy().build()) throw new ApiError(409, "此版本已发布或低于当前版本，请选择更新的客户端包");
            activate(stage, release, force);
            return release.build();
        } finally {
            Files.deleteIfExists(stage);
        }
    }

    public synchronized Policy mode(String remoteAddress, Change change) throws IOException {
        requireLocalAdmin(remoteAddress);
        if (change == null || change.build == null || change.force == null) throw new ApiError(400, "请选择版本和更新方式");
        var active = current;
        if (active == null || active.data.build() != change.build) throw new ApiError(409, "客户端版本已变化，请刷新后重试");
        if (active.force == change.force) return policy();
        if (active.bundled) {
            // 安装目录可能只读。切换内置包的策略时将原包复制到数据目录。
            Files.createDirectories(published.getParent());
            var stage = Files.createTempFile(published.getParent(), "release-", ".tmp");
            try {
                Files.write(stage, active.data.update());
                activate(stage, active.data, change.force);
            } finally {
                Files.deleteIfExists(stage);
            }
        } else {
            var source = active.force ? forced : published;
            if (Files.size(source) != active.data.update().length
                    || !MessageDigest.isEqual(Files.readAllBytes(source), active.data.update())) {
                throw new ApiError(409, "客户端升级包已变化，请检查服务端文件");
            }
            activate(source, active.data, change.force);
        }
        return policy();
    }

    public Policy heartbeat(String remoteAddress, ClientDevices.Report report) {
        devices.accept(report, remoteAddress, System.currentTimeMillis());
        return policy();
    }

    public Overview devices() {
        Actor.requireAdmin();
        var policy = policy();
        return new Overview(policy.build, policy.force, devices.list(System.currentTimeMillis()));
    }

    @Scheduled(initialDelay = 15_000, fixedDelay = 15_000)
    @PreDestroy
    public void flushDevices() {
        devices.flush();
    }
}
