package io.zpb.house.dao;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** 隔离探测卷与物理磁盘映射。每轮重新核对，复制期间再按盘符和卷序列号校验。 */
public final class WindowsBackupDisks implements BackupDisks {
    private static final int TIMEOUT_SECONDS = 12;
    private static final int USB = 7;
    // STORAGE_BUS_TYPE 白名单。排除无法判定底层硬盘的虚拟盘、存储池及 RAID 等。
    private static final Set<Integer> PHYSICAL_BUSES = Set.of(3, USB, 10, 11, 17); // ATA、USB、SAS、SATA、NVMe
    private static final Pattern ROW = Pattern.compile(
            "([*A-Z]) ([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}) ([0-9]{1,9}) ([0-9]{1,3}) ([0-9]{1,19}) ([WR]) ([0-9]{1,10})");
    private static final String SCRIPT =
            """
            $ErrorActionPreference = 'Stop'
            Add-Type -TypeDefinition $env:QIJU_DISK_PROBE
            [Qiju.BackupDiskProbe]::Run($env:QIJU_DISK_SOURCE)
            """;
    private volatile Snapshot latest = Snapshot.EMPTY;

    record Snapshot(List<Volume> volumes, Map<String, Integer> serials) {
        static final Snapshot EMPTY = new Snapshot(List.of(), Map.of());

        boolean contains(Volume volume) {
            return volumes.stream()
                    .anyMatch(v -> v.id().equals(volume.id()) && v.root().equals(volume.root()));
        }
    }

    /** 数据目录必须已存在。探测被禁用、超时或无法确认源盘时抛出 IOException，不猜测可用盘。 */
    @Override
    public synchronized List<Volume> candidates(Path dataDirectory) throws IOException {
        var next = Snapshot.EMPTY;
        try {
            next = probe(dataDirectory);
            return next.volumes;
        } finally {
            latest = next;
        }
    }

    /** 对最近探测的卷进行快速复核。盘符已变化或已换盘时拒绝复制，无法读取卷时抛出 IOException。 */
    @Override
    public boolean matches(Volume volume) throws IOException {
        var snapshot = latest;
        if (!snapshot.contains(volume)) return false;
        try {
            var store = Files.getFileStore(volume.root());
            return !store.isReadOnly() && snapshot.serials.get(volume.id()).equals(store.getAttribute("volume:vsn"));
        } catch (UnsupportedOperationException ex) {
            throw new IOException("无法核对备份盘卷序列号", ex);
        }
    }

    private static Snapshot probe(Path dataDirectory) throws IOException {
        String windows = System.getenv("SystemRoot");
        if (windows == null || !System.getProperty("os.name", "").startsWith("Windows")) {
            return Snapshot.EMPTY;
        }
        Path data = dataDirectory.toAbsolutePath().normalize();
        if (!isLocalDrivePath(data)) throw new IOException("请将数据目录设在本地磁盘");
        var executable = Path.of(windows, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        var builder = new ProcessBuilder(
                executable.toString(),
                "-NoLogo",
                "-NoProfile",
                "-NonInteractive",
                "-WindowStyle",
                "Hidden",
                "-Command",
                SCRIPT);
        // 安装版以 LocalService 身份运行。源路径单独传入，绝不拼入命令或源码。
        builder.directory(executable.getParent().toFile());
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        var environment = builder.environment();
        environment.put("QIJU_DISK_SOURCE", data.toString());
        try (var source = WindowsBackupDisks.class.getResourceAsStream("/windows/BackupDiskProbe.cs")) {
            if (source == null) throw new IOException("缺少磁盘探测组件");
            environment.put("QIJU_DISK_PROBE", new String(source.readAllBytes(), StandardCharsets.UTF_8));
        }
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath();
        if (!isLocalDrivePath(temp)) throw new IOException("磁盘探测需要本机临时目录");
        environment.put("TMP", temp.toString());
        environment.put("TEMP", temp.toString());
        return run(builder);
    }

    private static boolean isLocalDrivePath(Path path) {
        return path.getRoot() != null && path.getRoot().toString().matches("[A-Za-z]:\\\\");
    }

    private static Snapshot run(ProcessBuilder builder) throws IOException {
        var process = builder.start();
        try (var output = process.getInputStream()) {
            process.getOutputStream().close();
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) throw new IOException("磁盘探测超时，请稍后重试");
            if (process.exitValue() != 0) throw new IOException("无法核实数据目录所在物理硬盘");
            // 脚本最多返回源盘和 26 个本地盘符，每行不超过 96 个 ASCII 字节。
            return parse(new String(output.readNBytes(4096), StandardCharsets.US_ASCII));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("磁盘探测已中断", ex);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private record Disk(String letter, String id, int number, int bus, long freeBytes, boolean writable, int serial) {
        static Disk read(String line) throws IOException {
            var fields = ROW.matcher(line);
            if (!fields.matches()) throw new IOException("无法识别磁盘探测结果");
            try {
                return new Disk(
                        fields.group(1),
                        fields.group(2),
                        Integer.parseInt(fields.group(3)),
                        Integer.parseInt(fields.group(4)),
                        Long.parseLong(fields.group(5)),
                        fields.group(6).equals("W"),
                        Integer.parseUnsignedInt(fields.group(7)));
            } catch (NumberFormatException ex) {
                throw new IOException("磁盘空间信息异常", ex);
            }
        }
    }

    static Snapshot parse(String text) throws IOException {
        var lines = text.lines().iterator();
        if (!lines.hasNext()) throw new IOException("未读取到本地磁盘");
        Disk source = Disk.read(lines.next());
        if (!source.letter.equals("*") || !PHYSICAL_BUSES.contains(source.bus)) {
            throw new IOException("无法核实数据目录所在物理硬盘");
        }
        var result = new ArrayList<Volume>();
        var serials = new HashMap<String, Integer>();
        while (lines.hasNext()) {
            Disk candidate = Disk.read(lines.next());
            if (candidate.letter.equals("*")) throw new IOException("数据目录所在磁盘不明确");
            if (!candidate.writable || !PHYSICAL_BUSES.contains(candidate.bus)) continue;
            if (candidate.number == source.number || candidate.id.equals(source.id)) continue;
            if (serials.putIfAbsent(candidate.id, candidate.serial) != null) continue;
            result.add(new Volume(
                    Path.of(candidate.letter + ":\\"), candidate.id, candidate.freeBytes, candidate.bus == USB));
        }
        result.sort(Volume.PREFERENCE);
        return new Snapshot(List.copyOf(result), Map.copyOf(serials));
    }
}
