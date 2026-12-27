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

/** 登录页和公开下载始终使用全员版本。试点按设备覆盖心跳和升级包，策略和签名包一起切换。 */
@Service
public final class ClientReleaseService {
    public record Policy(long build, boolean force) {}

    public record Change(Long build, Boolean force) {}

    public record PilotAction(String revision, Boolean force) {}

    public record Trial(String revision, long build, boolean force, List<String> targets) {}

    public record Overview(long build, boolean force, List<ClientDevices.Device> devices, Trial pilot) {}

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
    private volatile ClientPilot pilot;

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
        pilot = ClientPilot.load(published.getParent(), policy().build());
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

    /** 无专用心跳会话时传入空标识，始终返回全员包，未发布时返回 404。 */
    public byte[] update(String deviceId) {
        var trial = pilot;
        if (trial != null && trial.includes(deviceId)) return trial.data().update();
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
    public long publish(String remoteAddress, long size, Upload file, boolean force) throws IOException {
        return publish(remoteAddress, size, file, force, null);
    }

    /** 校验试点设备及签名后返回包版本号。空列表不得作为全员发布。 */
    public long publishPilot(String remoteAddress, long size, Upload file, boolean force, List<String> targets)
            throws IOException {
        if (targets == null || targets.isEmpty()) throw new ApiError(400, "请选择试点电脑");
        return publish(remoteAddress, size, file, force, targets);
    }

    private synchronized long publish(String remoteAddress, long size, Upload file, boolean force, List<String> targets)
            throws IOException {
        requireLocalAdmin(remoteAddress);
        if (pilot != null) throw new ApiError(409, "已有试点，请先转为全员发布或取消试点");
        if (size <= 0 || size > ClientReleasePackage.LIMIT) {
            throw new ApiError(400, "请选择不超过 12 MB 的客户端包");
        }
        Files.createDirectories(published.getParent());
        Path stage = Files.createTempFile(published.getParent(), "release-", ".tmp");
        try {
            file.transferTo(stage);
            var release = ClientReleasePackage.verify(stage);
            if (release.build() <= policy().build()) throw new ApiError(409, "此版本已发布或低于当前版本，请选择更新的客户端包");
            if (targets == null) {
                activate(stage, release, force);
            } else {
                devices.validateTargets(targets, release.build());
                pilot = ClientPilot.save(stage, release, force, targets);
                devices.flush();
            }
            return release.build();
        } finally {
            Files.deleteIfExists(stage);
        }
    }

    private ClientPilot checkPilot(String remoteAddress, PilotAction action) {
        requireLocalAdmin(remoteAddress);
        var trial = pilot;
        if (trial == null || action == null || !trial.plan().revision().equals(action.revision())) {
            throw new ApiError(409, "试点已变化，请重新打开版本管理确认");
        }
        return trial;
    }

    /** 由本机管理员明确全员更新方式。试点标识已失效时拒绝推广。 */
    public synchronized Policy promote(String remoteAddress, PilotAction action) throws IOException {
        var trial = checkPilot(remoteAddress, action);
        if (action.force() == null) throw new ApiError(400, "请指定全员更新方式");
        // 只使用已校验签名的内存副本。推广时重新明确策略，绝不自动继承试点强制更新。
        var stage = Files.createTempFile(published.getParent(), "promote-", ".tmp");
        try {
            Files.write(stage, trial.data().update());
            activate(stage, trial.data(), action.force());
            pilot = null;
        } finally {
            Files.deleteIfExists(stage);
        }
        try {
            ClientPilot.clear(published.getParent());
        } catch (IOException cleanup) {
            // 全员版本已生效，重启不会再加载等于或低于全员版本的试点。
            LoggerFactory.getLogger(ClientReleaseService.class).warn("试点已推广，旧配置暂未清理");
        }
        return policy();
    }

    /** 撤销指定试点后返回原全员策略，不回滚已安装的客户端。 */
    public synchronized Policy cancelPilot(String remoteAddress, PilotAction action) throws IOException {
        checkPilot(remoteAddress, action);
        ClientPilot.clear(published.getParent());
        pilot = null;
        return policy();
    }

    public synchronized Policy mode(String remoteAddress, Change change) throws IOException {
        requireLocalAdmin(remoteAddress);
        if (change == null || change.build == null || change.force == null) throw new ApiError(400, "请选择版本和更新方式");
        var active = current;
        if (active == null || active.data.build() != change.build) throw new ApiError(409, "客户端版本已变化，请重新打开版本管理");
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

    public Policy heartbeat(String remoteAddress, ClientDevices.Report report, boolean capable) {
        devices.accept(report, remoteAddress, System.currentTimeMillis(), capable);
        var trial = pilot;
        if (capable && trial != null && trial.includes(report.id())) {
            return new Policy(trial.plan().build(), trial.plan().force());
        }
        return policy();
    }

    public synchronized Overview devices() {
        Actor.requireAdmin();
        var policy = policy();
        var plan = pilot == null ? null : pilot.plan();
        var trial = plan == null ? null : new Trial(plan.revision(), plan.build(), plan.force(), plan.targets());
        return new Overview(policy.build, policy.force, devices.list(System.currentTimeMillis()), trial);
    }

    @Scheduled(initialDelay = 15_000, fixedDelay = 15_000)
    @PreDestroy
    public void flushDevices() {
        devices.flush();
    }
}
