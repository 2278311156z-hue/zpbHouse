package io.zpb.house;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 只分发经构建端签名的固定文件集。运行时没有签名私钥，发布不接收路径或命令。 */
@RestController
final class ClientRelease {
    private static final List<String> FILES = List.of(
            "HouseClient.exe",
            "Microsoft.Web.WebView2.Core.dll",
            "Microsoft.Web.WebView2.WinForms.dll",
            "WebView2Loader.dll",
            "WebView2-LICENSE.txt",
            "WebView2-NOTICE.txt");
    private static final int LIMIT = 12 * 1024 * 1024;

    private record Release(long build, byte[] update, byte[] download, String digest) {}

    record Policy(long build, boolean force) {}

    record Change(Long build, Boolean force) {}

    record Overview(long build, boolean force, List<ClientDevices.Device> devices) {}

    private record Active(Release data, boolean force, boolean bundled) {}

    private final Path published, forced;
    private final ClientDevices devices;
    private volatile Active current;

    ClientRelease(Db db, @Value("${house.client.bundle:app/HouseClient.zip}") String bundled) {
        published = db.dir().resolve("client-release/HouseClient.zip");
        forced = published.resolveSibling("HouseClient.force.zip");
        devices = new ClientDevices(db.dir().resolve("client-devices.json"));
        // The filename and signed ZIP move together. A crash between installs cannot
        // apply a new policy to an old build. A later bundled build defaults to normal.
        for (Path path : List.of(published, forced, Path.of(bundled))) {
            if (!Files.isRegularFile(path)) continue;
            try {
                Release candidate = verify(path);
                if (candidate.build > build())
                    current =
                            new Active(candidate, path.equals(forced), !path.equals(published) && !path.equals(forced));
            } catch (Exception ex) {
                LoggerFactory.getLogger(ClientRelease.class)
                        .warn("客户端发布包不可用，已跳过 [{}]", ex.getClass().getSimpleName());
            }
        }
    }

    Policy policy() {
        var active = current;
        return active == null ? new Policy(0, false) : new Policy(active.data.build, active.force);
    }

    long build() {
        return policy().build;
    }

    boolean force() {
        return policy().force;
    }

    private static ApiError invalid() {
        return new ApiError(400, "请选择签名有效的客户端升级包，不能使用员工下载的安装包");
    }

    private static byte[] part(ZipFile zip, String name, int max) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null || entry.getSize() < 1 || entry.getSize() > max) throw invalid();
        try (var in = zip.getInputStream(entry)) {
            var bytes = in.readNBytes((int) entry.getSize() + 1);
            if (bytes.length != entry.getSize()) throw invalid();
            return bytes;
        }
    }

    private static Release verify(Path path) {
        try (var zip = new ZipFile(path.toFile())) {
            if (Files.size(path) > LIMIT || zip.size() != FILES.size() + 2) throw invalid();
            var text = part(zip, "manifest.txt", 2048);
            var key = new ClassPathResource("client-key.txt")
                    .getContentAsString(StandardCharsets.US_ASCII)
                    .trim();
            var modulus = new BigInteger(1, Base64.getDecoder().decode(key));
            var signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(KeyFactory.getInstance("RSA")
                    .generatePublic(new RSAPublicKeySpec(modulus, BigInteger.valueOf(65537))));
            signature.update(text);
            if (!signature.verify(part(zip, "manifest.sig", 512))) throw invalid();
            String[] lines = new String(text, StandardCharsets.US_ASCII).split("\n");
            if (lines.length != FILES.size() + 2
                    || !"QIJU-HOUSE-CLIENT-1".equals(lines[0])
                    || !lines[1].matches("[0-9]{14}")) throw invalid();
            var sha = MessageDigest.getInstance("SHA-256");
            var hex = HexFormat.of().withUpperCase();
            // Existing desktop updaters require the original signed archive and ASCII names.
            // Build a separate employee download from verified program files only.
            var buffer = new ByteArrayOutputStream();
            try (var out = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
                int remaining = 2 * LIMIT;
                for (int i = 0; i < FILES.size(); i++) {
                    String name = FILES.get(i);
                    var content = part(zip, name, remaining);
                    remaining -= content.length;
                    if (!lines[i + 2].equals(name + " " + hex.formatHex(sha.digest(content)))) throw invalid();
                    var entry = new ZipEntry(name.equals("HouseClient.exe") ? "栖居管理系统.exe" : name);
                    entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0)); // Stable checksum after restart.
                    out.putNextEntry(entry);
                    out.write(content);
                    out.closeEntry();
                }
            }
            var download = buffer.toByteArray();
            return new Release(
                    Long.parseLong(lines[1]), Files.readAllBytes(path), download, hex.formatHex(sha.digest(download)));
        } catch (Exception ex) {
            throw invalid();
        }
    }

    private Release ready() {
        var release = current;
        if (release == null) throw new ApiError(404, "暂未发布客户端，请联系管理员");
        return release.data;
    }

    @GetMapping(value = "/client", produces = "text/html;charset=UTF-8")
    String page() throws IOException {
        var release = ready();
        return new ClassPathResource("client.html")
                .getContentAsString(StandardCharsets.UTF_8)
                .replace("{{build}}", Long.toString(release.build))
                .replace("{{sha256}}", release.digest);
    }

    @GetMapping(value = "/client/download.zip", produces = "application/zip")
    ResponseEntity<byte[]> download() {
        var name = ContentDisposition.attachment()
                .filename("栖居管理系统.zip", StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header("Content-Disposition", name.toString())
                .body(ready().download);
    }

    @GetMapping(value = "/client/HouseClient.zip", produces = "application/zip")
    ResponseEntity<byte[]> update() {
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"HouseClient.zip\"")
                .body(ready().update);
    }

    private static void requireLocalAdmin(HttpServletRequest request) {
        Actor.requireAdmin();
        if (!Lan.local(request.getRemoteAddr())) throw new ApiError(403, "请从服务端打开客户端后发布");
    }

    private void activate(Path source, Release next, boolean force) throws IOException {
        Files.move(
                source,
                force ? forced : published,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        current = new Active(next, force, false);
        // Old files are never selected over a newer version, even when cleanup fails.
        try {
            Files.deleteIfExists(force ? published : forced);
        } catch (IOException e) {
            LoggerFactory.getLogger(ClientRelease.class).warn("上个客户端版本暂未清理");
        }
    }

    @PostMapping(value = "/api/client-release", consumes = "multipart/form-data")
    synchronized long publish(
            HttpServletRequest request,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "force", defaultValue = "false") boolean force)
            throws IOException {
        requireLocalAdmin(request);
        if (file.isEmpty() || file.getSize() > LIMIT) throw new ApiError(400, "请选择不超过 12 MB 的客户端包");
        Files.createDirectories(published.getParent());
        Path stage = Files.createTempFile(published.getParent(), "release-", ".tmp");
        try {
            file.transferTo(stage);
            var release = verify(stage);
            if (release.build <= build()) throw new ApiError(409, "此版本已发布或低于当前版本，请选择更新的客户端包");
            activate(stage, release, force);
            return release.build;
        } finally {
            Files.deleteIfExists(stage);
        }
    }

    @PostMapping(value = "/api/client-release/mode", consumes = "application/json")
    synchronized Policy mode(HttpServletRequest request, @RequestBody Change change) throws IOException {
        requireLocalAdmin(request);
        if (change == null || change.build == null || change.force == null) throw new ApiError(400, "请选择版本和更新方式");
        var active = current;
        if (active == null || active.data.build != change.build) throw new ApiError(409, "客户端版本已变化，请刷新后重试");
        if (active.force == change.force) return policy();
        if (active.bundled) {
            // Never alter the program folder, which may also be read-only.
            Files.createDirectories(published.getParent());
            var stage = Files.createTempFile(published.getParent(), "release-", ".tmp");
            try {
                Files.write(stage, active.data.update);
                activate(stage, active.data, change.force);
            } finally {
                Files.deleteIfExists(stage);
            }
        } else {
            var source = active.force ? forced : published;
            if (Files.size(source) != active.data.update.length
                    || !MessageDigest.isEqual(Files.readAllBytes(source), active.data.update))
                throw new ApiError(409, "客户端升级包已变化，请检查服务端文件");
            activate(source, active.data, change.force);
        }
        return policy();
    }

    @PostMapping(value = "/api/client-release/heartbeat", consumes = "application/json")
    Policy heartbeat(HttpServletRequest request, @RequestBody ClientDevices.Report report) {
        devices.accept(report, request.getRemoteAddr(), System.currentTimeMillis());
        return policy();
    }

    @GetMapping("/api/client-release/devices")
    Overview devices() {
        Actor.requireAdmin();
        var policy = policy();
        return new Overview(policy.build, policy.force, devices.list(System.currentTimeMillis()));
    }

    @Scheduled(initialDelay = 15_000, fixedDelay = 15_000)
    @PreDestroy
    void flushDevices() {
        devices.flush();
    }
}
