package io.zpb.house.service;

import io.zpb.house.exception.ApiError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/** 客户端状态只用于展示，不作为身份或权限凭证。 */
public final class ClientDevices {
    public record Report(String id, String name, Long build, String state, Boolean legacy) {}

    public record Device(
            String id,
            String name,
            String ip,
            long build,
            String state,
            long lastSeen,
            boolean online,
            boolean legacy,
            Boolean pilotCapable) {
        boolean live(long now) {
            return online && now - lastSeen < 45_000;
        }

        Device asOf(long now) {
            return new Device(id, name, ip, build, state, lastSeen, live(now), legacy, pilotCapable);
        }
    }

    private static final Set<String> STATES =
            Set.of("idle", "countdown", "downloading", "installing", "restarting", "failed", "updated", "closed");
    private static final Pattern ID = Pattern.compile("[a-f0-9]{32}");
    private static final int LIMIT = 1024;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final Map<String, Device> rows = new LinkedHashMap<>();
    private final Path file;
    private boolean dirty;

    // Bound anonymous login-screen reports and writes. The service still returns its update
    // policy when telemetry is throttled, so a noisy client cannot suppress an upgrade.
    private static final class Budget {
        int reports, additions;
    }

    private final Map<String, Budget> budgets = new LinkedHashMap<>();
    private long window;

    public ClientDevices(Path file) {
        this.file = file;
        if (!Files.isRegularFile(file)) return;
        try {
            if (Files.size(file) > 2_000_000) throw new IOException();
            var previous = JSON.readValue(Files.readAllBytes(file), Device[].class);
            if (previous.length > LIMIT) throw new IOException();
            for (var row : previous) {
                if (row == null
                        || row.id == null
                        || row.ip == null
                        || row.name == null
                        || row.state == null
                        || !STATES.contains(row.state)
                        || !validBuild(row.build)
                        || row.lastSeen <= 0) continue;
                // After restart the last contact time remains visible but we require a fresh heartbeat.
                rows.put(
                        row.id,
                        new Device(
                                row.id,
                                row.name,
                                row.ip,
                                row.build,
                                row.state,
                                row.lastSeen,
                                false,
                                row.legacy,
                                Boolean.TRUE.equals(row.pilotCapable)));
            }
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(ClientDevices.class).warn("客户端状态历史不可用，等待重新连接");
        }
    }

    private static boolean validBuild(long build) {
        return build >= 10_000_000_000_000L && build < 100_000_000_000_000L;
    }

    public void accept(Report report, String ip, long now) {
        accept(report, ip, now, false);
    }

    public synchronized void accept(Report report, String ip, long now, boolean pilotCapable) {
        if (report == null
                || report.build == null
                || !validBuild(report.build)
                || report.state == null
                || !STATES.contains(report.state)) throw new ApiError(400, "客户端版本或更新状态无效");
        boolean legacy = Boolean.TRUE.equals(report.legacy);
        if (legacy) {
            if (!"".equals(report.id) || !"".equals(report.name)) throw new ApiError(400, "旧版客户端信息无效");
        } else if (report.id == null
                || !ID.matcher(report.id).matches()
                || report.name == null
                || report.name.length() > 64
                || report.name.isBlank()
                || report.name.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiError(400, "客户端标识或电脑名无效");
        }
        if (now - window >= 60_000 || now < window) {
            budgets.clear();
            window = now;
        }
        String legacyId = "legacy:" + ip;
        String id = legacy ? legacyId : report.id;
        var old = rows.get(id);
        if (budgets.size() >= LIMIT && !budgets.containsKey(ip)) return;
        var budget = budgets.computeIfAbsent(ip, k -> new Budget());
        if (++budget.reports > 180 || (old == null && ++budget.additions > 24)) return;
        if (legacy) {
            if (rows.values().stream().anyMatch(row -> !row.legacy && row.ip.equals(ip) && row.live(now))) return;
        } else {
            rows.remove(legacyId);
        }
        if (old != null && old.live(now)) {
            // A late shutdown/failure from the previous build must not obscure a successful restart.
            if (old.build > report.build || !old.ip.equals(ip) && report.state.equals("closed")) return;
        }
        if (old == null && rows.size() >= LIMIT) {
            var stale = rows.values().stream().filter(row -> !row.live(now)).findFirst();
            if (stale.isEmpty()) return;
            rows.remove(stale.get().id);
        }
        String state = report.state;
        if (old != null && old.live(now) && old.build < report.build && state.equals("idle")) state = "updated";
        rows.remove(id);
        rows.put(
                id,
                new Device(
                        id,
                        legacy ? "旧版客户端" : report.name.strip(),
                        ip,
                        report.build,
                        state,
                        now,
                        !state.equals("closed"),
                        legacy,
                        !legacy && pilotCapable));
        dirty = true;
    }

    public synchronized List<Device> list(long now) {
        return rows.values().stream()
                .map(row -> row.asOf(now))
                .sorted(Comparator.comparing(Device::online)
                        .reversed()
                        .thenComparing(Device::name)
                        .thenComparing(Device::ip))
                .toList();
    }

    synchronized void validateTargets(List<String> targets, long build) {
        if (targets == null
                || targets.isEmpty()
                || targets.size() > LIMIT
                || targets.stream().distinct().count() != targets.size()) {
            throw new ApiError(400, "请选择一台或多台试点电脑");
        }
        for (String id : targets) {
            var row = rows.get(id);
            if (row == null
                    || row.legacy
                    || !Boolean.TRUE.equals(row.pilotCapable)
                    || !ID.matcher(id).matches()) {
                throw new ApiError(400, "所选电脑不支持试点，请先升级到支持试点的客户端");
            }
            if (row.build >= build) throw new ApiError(409, "试点包版本须高于所选电脑的当前版本");
        }
    }

    public synchronized void flush() {
        if (!dirty) return;
        try {
            var stage = Files.createTempFile(file.getParent(), "client-devices-", ".tmp");
            try {
                Files.write(stage, JSON.writeValueAsBytes(rows.values()));
                Files.move(stage, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                dirty = false;
            } finally {
                Files.deleteIfExists(stage);
            }
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(ClientDevices.class).warn("未能保存客户端状态历史，将重试");
        }
    }
}
