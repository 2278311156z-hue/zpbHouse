package io.zpb.house.service;

import io.zpb.house.exception.ApiError;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.springframework.core.io.ClassPathResource;

/** 更新使用原始签名包，首次下载使用同一批已验证的文件并保留中文程序名。 */
record ClientReleasePackage(long build, byte[] update, byte[] download, String digest) {
    private static final List<String> FILES = List.of(
            "HouseClient.exe",
            "Microsoft.Web.WebView2.Core.dll",
            "Microsoft.Web.WebView2.WinForms.dll",
            "WebView2Loader.dll",
            "WebView2-LICENSE.txt",
            "WebView2-NOTICE.txt");
    static final int LIMIT = 12 * 1024 * 1024;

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

    static ClientReleasePackage verify(Path path) {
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
                    || !lines[1].matches("[0-9]{14}")) {
                throw invalid();
            }
            var sha = MessageDigest.getInstance("SHA-256");
            var hex = HexFormat.of().withUpperCase();
            // 老客户端只识别原始英文文件名，员工下载包必须单独构建。
            var buffer = new ByteArrayOutputStream();
            try (var out = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
                int remaining = 2 * LIMIT;
                for (int i = 0; i < FILES.size(); i++) {
                    String name = FILES.get(i);
                    var content = part(zip, name, remaining);
                    remaining -= content.length;
                    if (!lines[i + 2].equals(name + " " + hex.formatHex(sha.digest(content)))) throw invalid();
                    var entry = new ZipEntry(name.equals("HouseClient.exe") ? "栖居房屋管理系统.exe" : name);
                    entry.setTimeLocal(LocalDateTime.of(2000, 1, 1, 0, 0)); // 固定时间以保持重启前后校验值一致。
                    out.putNextEntry(entry);
                    out.write(content);
                    out.closeEntry();
                }
            }
            var download = buffer.toByteArray();
            return new ClientReleasePackage(
                    Long.parseLong(lines[1]), Files.readAllBytes(path), download, hex.formatHex(sha.digest(download)));
        } catch (Exception ex) {
            throw invalid();
        }
    }
}
