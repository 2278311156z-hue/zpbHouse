package io.zpb.house.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/** 试点使用独立文件，元数据最后落盘。重启只加载版本与摘要均匹配的签名包。 */
record ClientPilot(ClientReleasePackage data, Plan plan) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record Plan(String revision, long build, String digest, boolean force, List<String> targets) {}

    boolean includes(String id) {
        return id != null && plan.targets.contains(id);
    }

    static ClientPilot load(Path directory, long publicBuild) {
        Path file = directory.resolve("pilot.json");
        if (!Files.isRegularFile(file)) return null;
        try {
            if (Files.size(file) > 128 * 1024) throw new IOException();
            Plan plan = JSON.readValue(Files.readAllBytes(file), Plan.class);
            if (plan.build <= publicBuild) return null;
            if (plan.revision == null
                    || plan.targets.isEmpty()
                    || plan.targets.size() > 1024
                    || plan.targets.stream().anyMatch(id -> !id.matches("[a-f0-9]{32}"))) {
                throw new IOException();
            }
            ClientReleasePackage release = ClientReleasePackage.verify(directory.resolve("pilot.zip"));
            if (plan.build != release.build() || !release.digest().equals(plan.digest)) throw new IOException();
            return new ClientPilot(release, plan);
        } catch (IOException | RuntimeException invalid) {
            LoggerFactory.getLogger(ClientPilot.class).warn("试点配置或升级包不可用，继续使用全员版本");
            return null;
        }
    }

    static ClientPilot save(Path stage, ClientReleasePackage release, boolean force, List<String> targets)
            throws IOException {
        Path directory = stage.getParent();
        Plan plan =
                new Plan(UUID.randomUUID().toString(), release.build(), release.digest(), force, List.copyOf(targets));
        Path temp = Files.createTempFile(directory, "pilot-", ".tmp");
        try {
            Files.write(temp, JSON.writeValueAsBytes(plan));
            Files.deleteIfExists(directory.resolve("pilot.json"));
            Files.move(
                    stage,
                    directory.resolve("pilot.zip"),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            Files.move(temp, directory.resolve("pilot.json"), StandardCopyOption.ATOMIC_MOVE);
            return new ClientPilot(release, plan);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static void clear(Path directory) throws IOException {
        Files.deleteIfExists(directory.resolve("pilot.json"));
        try {
            Files.deleteIfExists(directory.resolve("pilot.zip"));
        } catch (IOException ex) {
            LoggerFactory.getLogger(ClientPilot.class).warn("旧试点包暂未清理，已停止分发");
        }
    }
}
