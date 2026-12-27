package io.zpb.house;

import static org.junit.jupiter.api.Assertions.*;

import io.zpb.house.controller.BackupController;
import io.zpb.house.dao.BackupDisks;
import io.zpb.house.dao.BackupDisks.Volume;
import io.zpb.house.dao.BackupFiles;
import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.AccountModels;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.security.BackupWriteGate;
import io.zpb.house.service.AccountService;
import io.zpb.house.service.BackupMirror;
import io.zpb.house.service.BackupService;
import io.zpb.house.service.LeaseQueries;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.json.JsonMapper;

final class BackupTest {
    @TempDir
    Path temp;

    @TempDir
    Path disks;

    private static final long FREE_BYTES = 1L << 40;
    private final String volumeId = UUID.randomUUID().toString();
    private volatile List<Volume> mounted = List.of();
    private Db db;
    private BackupFiles backups;
    private final String photoId = UUID.randomUUID().toString();
    private Path full, thumb;

    private MockHttpServletRequest request(boolean admin, boolean local) {
        var req = new MockHttpServletRequest();
        req.setRemoteAddr(local ? "127.0.0.1" : "192.168.1.2");
        req.setAttribute(Actor.class.getName(), new Actor(1, "A", "18000000001", admin, false));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
        return req;
    }

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    @BeforeEach
    void setup() throws Exception {
        db = new Db(temp.toString());
        var store = TestServices.houses(db);
        request(true, true);
        try (var c = db.open()) {
            FixtureSql.update(
                    c,
                    "INSERT INTO users(name,phone,password_hash,admin,created_at) VALUES('A','18000000001','-',1,0)");
        }
        store.save(
                null,
                JsonMapper.builder()
                        .build()
                        .readValue(
                                """
                {"district":"碑林区","community":"备份测试小区","building":"1","room":"302",
                 "unit":"1","address":"示例路3号","floor":3,
                 "area":99,"bedrooms":2,"owners":[{"name":"郑先生","phone":"18000000001"}]}
                """,
                                HouseForm.class));
        var photos = Files.createDirectory(temp.resolve("photos"));
        full = Files.writeString(photos.resolve(photoId + ".jpg"), "full");
        thumb = Files.writeString(photos.resolve(photoId + "-thumb.jpg"), "thumb");
        try (var c = db.open()) {
            FixtureSql.update(
                    c,
                    "INSERT INTO house_photos(house_id,storage_key,category,position,uploader_id) VALUES(1,?,'其他',1,1)",
                    photoId);
        }
        backups = new BackupFiles(db);
    }

    private BackupFiles.Item manual() throws Exception {
        return backups.create("manual", System.currentTimeMillis(), null);
    }

    private Path zip(String id) {
        return temp.resolve("backups").resolve(id + ".zip");
    }

    private Path unpack(BackupFiles.Item item) throws IOException {
        Path folder = Files.createTempDirectory(temp, "flat-");
        try (var zip = new ZipFile(zip(item.id()).toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                assertTrue(entry.getName().startsWith(item.id() + "/"));
                if (entry.isDirectory()) continue;
                var file = folder.resolve(entry.getName().substring(item.id().length() + 1))
                        .normalize();
                assertTrue(file.startsWith(folder));
                Files.createDirectories(file.getParent());
                try (var in = zip.getInputStream(entry)) {
                    Files.copy(in, file);
                }
            }
        }
        return folder;
    }

    private void rename(String name) throws SQLException {
        try (var c = db.open()) {
            FixtureSql.update(c, "UPDATE users SET name=? WHERE id=1", name);
        }
    }

    private String name() throws SQLException {
        try (var c = db.open();
                var s = c.createStatement();
                var r = s.executeQuery("SELECT name FROM users WHERE id=1")) {
            assertTrue(r.next());
            return r.getString(1);
        }
    }

    @Test
    void snapshotReadsCommittedWalAndRestoresPhotosAccountsAndSafetyCopyOnlyOnce() throws Exception {
        var license =
                Files.writeString(Files.createDirectory(temp.resolve("license")).resolve("state"), "license");
        var config = Files.writeString(temp.resolve("instance.id"), "original");
        BackupFiles.Item item;
        try (var keepWal = db.open();
                var q = keepWal.createStatement();
                var reader = q.executeQuery("SELECT name FROM users")) {
            assertTrue(reader.next());
            rename("WAL");
            assertTrue(Files.exists(temp.resolve("house.db-wal")));
            item = manual();
        }
        var copy = unpack(item);
        assertFalse(Files.exists(copy.resolve("license")));
        assertFalse(Files.isSameFile(full, copy.resolve("photos").resolve(full.getFileName())));
        Files.writeString(license, "real");
        Files.writeString(config, "updated");
        Files.writeString(full, "changed");
        Files.delete(thumb);
        rename("Before");
        backups.prepare(item.id());
        assertEquals("Before", name());
        db = new Db(temp.toString());
        assertTrue(db.restoreResult.startsWith("已恢复"), db.restoreResult);
        assertEquals("WAL", name());
        assertEquals("full", Files.readString(full));
        assertEquals("thumb", Files.readString(thumb));
        assertEquals("real", Files.readString(license));
        assertEquals("updated", Files.readString(config));
        assertEquals(1, TestServices.houses(db).get(1).photos().size());
        assertFalse(backups.hasPending());
        var safety = backups.list().stream()
                .filter(x -> x.kind().equals("safety"))
                .findFirst()
                .orElseThrow();
        backups.prepare(safety.id());
        db = new Db(temp.toString());
        assertEquals("Before", name());
        assertEquals("changed", Files.readString(full));
        rename("Next");
        db = new Db(temp.toString());
        assertEquals("Next", name());
    }

    @Test
    void incompleteOrCorruptSnapshotCannotOverwriteLiveData() throws Exception {
        var item = manual();
        var dir = zip(item.id());
        rename("Current");
        assertThrows(IOException.class, () -> backups.prepare("../house.db"));
        backups.prepare(item.id());
        Files.writeString(dir, "bad");
        db = new Db(temp.toString());
        assertTrue(db.restoreResult.startsWith("恢复失败"));
        assertEquals("Current", name());
        assertEquals("full", Files.readString(full));
        assertFalse(backups.hasPending());
        assertThrows(IOException.class, () -> backups.prepare(item.id()));
        Files.writeString(dir, "invalid database");
        assertThrows(IOException.class, () -> backups.prepare(item.id()));
        Files.delete(thumb);
        assertThrows(IOException.class, this::manual);
        assertEquals(1, backups.list().size());
    }

    private void addLeaseWithPayment() throws SQLException {
        try (var c = db.open()) {
            FixtureSql.update(
                    c,
                    """
                    INSERT INTO leases(house_id,tenant,phone,start_date,end_date,rent,deposit,cycle,notes,creator_id,created_at)
                    VALUES(1,'李','18000000002','2026-01-01','2026-12-31',150000,100000,1,'',1,1)
                    """);
            FixtureSql.update(
                    c,
                    """
                    INSERT INTO lease_payments(lease_id,category,delta,paid_on,note,operator_id,created_at)
                    VALUES(1,'租金',12345,'2026-01-01','',1,1)
                    """);
        }
    }

    @Test
    void restoresLeasesPaymentsAndAddressHistoryAsOneSnapshot() throws Exception {
        addLeaseWithPayment();
        var item = manual();
        try (var c = db.open()) {
            FixtureSql.update(c, "UPDATE lease_payments SET delta=222");
            FixtureSql.update(c, "UPDATE leases SET rent=333");
            FixtureSql.update(c, "UPDATE address_community SET name='后改小区' WHERE name='备份测试小区'");
            FixtureSql.update(c, "DELETE FROM house_history");
        }
        backups.prepare(item.id());
        db = new Db(temp.toString());
        try (var c = db.open();
                var s = c.createStatement();
                var result = s.executeQuery(
                        """
                SELECT l.rent,p.delta,d.name FROM leases l JOIN lease_payments p ON p.lease_id=l.id
                  JOIN house_history h ON h.house_id=l.house_id JOIN house_index i ON i.id=l.house_id
                  JOIN address_community d ON i.community_id=d.id
                """)) {
            assertTrue(result.next());
            assertEquals(150000, result.getInt(1));
            assertEquals(12345, result.getInt(2));
            assertEquals("备份测试小区", result.getString(3));
        }
        var queries = new LeaseQueries(TestServices.houses(db).transactions());
        var page = queries.page("李", "全部租约", 1, 10);
        assertEquals(1, page.counts().get("全部租约"));
        assertEquals(12345, page.items().getFirst().received());
    }

    @Test
    void automaticAndManualBackupsShareTwoSlotsAndDoNotRemoveQueuedRecovery() throws Exception {
        var chosen = manual();
        long time = System.currentTimeMillis();
        for (int i = 0; i < 9; i++) {
            backups.daily(time);
            backups.daily(time);
            time += Duration.ofDays(1).toMillis();
        }
        assertEquals(2, backups.list().size());
        assertFalse(backups.list().contains(chosen));
        assertFalse(Files.exists(zip(chosen.id())));
        var selected = backups.list().stream()
                .filter(x -> x.kind().equals("auto"))
                .findFirst()
                .orElseThrow();
        backups.prepare(selected.id());
        backups.daily(time);
        assertEquals(selected.id(), backups.pendingId());
        backups.cancel();
        assertFalse(backups.hasPending());
        assertEquals("", new Db(temp.toString()).restoreResult);
    }

    @Test
    void onlyLocalAdminMayRestoreAndPendingModeRejectsNewWrites() throws Exception {
        var service = new BackupService(db, new BackupMirror(db, dir -> List.of()));
        var api = new BackupController(service);
        var item = manual();
        var employee = request(false, true);
        assertEquals(403, assertThrows(ApiError.class, api::state).http());
        assertEquals(403, assertThrows(ApiError.class, api::create).http());
        assertEquals(
                403, assertThrows(ApiError.class, () -> api.mirror(employee)).http());
        assertEquals(
                403,
                assertThrows(ApiError.class, () -> api.restore(item.id(), employee))
                        .http());
        var remoteAdmin = request(true, false);
        assertEquals(1, api.state().items().size());
        assertEquals(
                403, assertThrows(ApiError.class, () -> api.mirror(remoteAdmin)).http());
        assertEquals(
                403,
                assertThrows(ApiError.class, () -> api.restore(item.id(), remoteAdmin))
                        .http());
        assertEquals(
                403, assertThrows(ApiError.class, () -> api.cancel(remoteAdmin)).http());
        var local = request(true, true);
        assertEquals(
                404,
                assertThrows(ApiError.class, () -> api.restore("bad", local)).http());
        assertEquals("备份校验", api.restore(item.id(), local).busy());
        await(api);
        assertTrue(service.pending());
        service.daily();
        assertEquals(item.id(), api.state().pending());
        assertEquals("", api.state().busy());
        assertEquals(409, assertThrows(ApiError.class, api::create).http());
        assertEquals(409, assertThrows(ApiError.class, () -> api.mirror(local)).http());
        var gate = new BackupWriteGate(service);
        var response = new MockHttpServletResponse();
        local.setRequestURI("/api/houses");
        local.setMethod("POST");
        gate.doFilter(local, response, (req, res) -> fail("不应执行写入"));
        assertEquals(409, response.getStatus());
        api.cancel(local);
        assertFalse(service.pending());
        assertEquals("手动备份", api.create().busy());
        var state = await(api);
        assertEquals(2, state.items().size());
        assertEquals("missing", state.mirror().status());
    }

    @Test
    void archivesRequireLocalAdminAndCannotChangePendingRecovery() throws Exception {
        var api = new BackupController(backupService());
        var id = manual().id();
        for (var local : List.of(true, false)) {
            var forbidden = request(!local, local);
            assertEquals(
                    403,
                    assertThrows(ApiError.class, () -> api.importZip(forbidden)).http());
            assertEquals(
                    403,
                    assertThrows(ApiError.class, () -> api.exportZip(id, forbidden, new MockHttpServletResponse()))
                            .http());
        }
        var admin = request(true, true);
        backups.prepare(id);
        assertEquals(
                409, assertThrows(ApiError.class, () -> api.importZip(admin)).http());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> api.exportZip(id, admin, new MockHttpServletResponse()))
                        .http());
        assertEquals(id, backups.pendingId());
    }

    @Test
    void exportedZipImportsAsIndependentSnapshotAndOnlyRestoresAfterConfirmationAndRestart() throws Exception {
        var api = new BackupController(backupService());
        var original = manual();
        var response = new MockHttpServletResponse();
        api.exportZip(original.id(), request(true, true), response);
        assertEquals("application/zip", response.getContentType());
        rename("未恢复");
        var local = request(true, true);
        local.setContent(response.getContentAsByteArray());
        var imported = api.importZip(local);
        assertEquals(2, imported.items().size());
        assertTrue(imported.items().contains(original));
        var item = imported.items().stream()
                .filter(i -> i.kind().equals("import"))
                .findFirst()
                .orElseThrow();
        assertNotEquals(item.id(), original.id());
        assertEquals(original.createdAt(), item.createdAt());
        assertEquals(original.size(), item.size());
        assertEquals("", imported.pending());
        assertEquals("未恢复", name());
        Files.writeString(full, "changed");
        Files.delete(thumb);
        api.restore(item.id(), local);
        assertEquals(item.id(), await(api).pending());
        db = new Db(temp.toString());
        assertTrue(db.restoreResult.startsWith("已恢复"));
        assertEquals("A", name());
        assertEquals("full", Files.readString(full));
        assertEquals("thumb", Files.readString(thumb));
    }

    @Test
    void zipTransferExceedsPhotoUploadLimitAndRejectsOversizedOrTruncatedRequests() throws Exception {
        var service = backupService();
        var randomPhoto = new byte[16 * 1024 * 1024];
        new java.util.Random(7).nextBytes(randomPhoto);
        Files.write(full, randomPhoto);
        var snapshot = manual();
        var archive = temp.resolve("large.zip");
        try (var output = Files.newOutputStream(archive)) {
            service.exportZip(snapshot.id(), "127.0.0.1", output);
        }
        long length = Files.size(archive);
        assertTrue(length > 15L * 1024 * 1024);
        try (var input = Files.newInputStream(archive)) {
            var result = service.importZip("127.0.0.1", input, length);
            assertEquals(-1, Files.mismatch(archive, zip(result.importedId())));
        }
        try (var content = java.io.InputStream.nullInputStream()) {
            assertEquals(
                    413,
                    assertThrows(ApiError.class, () -> service.importZip("127.0.0.1", content, 9L << 30))
                            .http());
            assertEquals(
                    400,
                    assertThrows(ApiError.class, () -> service.importZip("127.0.0.1", content, length))
                            .http());
        }
        assertEquals("", service.state().importedId());
        assertEquals(2, backups.list().size());
    }

    private byte[] archive(Path snapshot, String extra) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes);
                var paths = Files.walk(snapshot)) {
            for (var path : paths.filter(Files::isRegularFile).toList()) {
                zip.putNextEntry(
                        new ZipEntry(snapshot.relativize(path).toString().replace('\\', '/')));
                Files.copy(path, zip);
                zip.closeEntry();
            }
            if (extra != null) {
                zip.putNextEntry(new ZipEntry(extra));
                zip.write(1);
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    @Test
    void acceptsFlatSnapshotButRejectsTraversalExtraFilesAndPartialUploadsWithoutLeavingStagingFiles()
            throws Exception {
        var api = new BackupController(backupService());
        var local = request(true, true);
        var root = temp.resolve("backups");
        var snapshot = unpack(manual());
        var valid = archive(snapshot, null);
        local.setContent(valid);
        assertEquals(2, api.importZip(local).items().size());
        var before = backups.list();
        for (var extra : List.of(
                "../escape",
                "photos\\..\\pending.txt",
                "/outside",
                "C:\\file",
                "other/house.db",
                "config",
                "photos/" + UUID.randomUUID() + ".jpg")) {
            local.setContent(archive(snapshot, extra));
            assertEquals(
                    400,
                    assertThrows(ApiError.class, () -> api.importZip(local)).http());
        }
        local.setContent(java.util.Arrays.copyOf(valid, valid.length - 10));
        assertEquals(
                400, assertThrows(ApiError.class, () -> api.importZip(local)).http());
        Files.writeString(snapshot.resolve("photos").resolve(full.getFileName()), "changed");
        local.setContent(archive(snapshot, null));
        assertEquals(
                400, assertThrows(ApiError.class, () -> api.importZip(local)).http());
        assertEquals("full", Files.readString(full));
        assertEquals("", api.state().busy());
        assertFalse(backups.hasPending());
        assertEquals(before, backups.list());
        try (var paths = Files.list(root)) {
            assertEquals(2, paths.count());
        }
    }

    private BackupService backupService() {
        BackupDisks fakeDisks = dir -> mounted;
        return new BackupService(db, new BackupMirror(db, fakeDisks));
    }

    private static BackupService.State await(BackupController api) {
        return await(api, true);
    }

    private static BackupService.State await(BackupController api, boolean includeMirror) {
        return assertTimeout(Duration.ofSeconds(15), () -> {
            var deadline = System.nanoTime() + Duration.ofSeconds(14).toNanos();
            while (true) {
                var state = api.state();
                String status = state.mirror().status();
                boolean scanning = status.equals("checking") || status.equals("copying");
                if (state.busy().isEmpty() && (!includeMirror || !scanning)) {
                    assertEquals("", state.error());
                    return state;
                }
                if (System.nanoTime() >= deadline) fail("备份任务未完成，当前状态 " + state.busy() + " / " + status);
                Thread.sleep(20);
            }
        });
    }

    private static Path synced(BackupController api, Path volume) throws IOException {
        var mirror = await(api).mirror();
        assertEquals("synced", mirror.status());
        assertTrue(mirror.lastSuccess() > 0);
        Path path = Path.of(mirror.path()).toRealPath();
        assertTrue(path.startsWith(volume.toRealPath()));
        return path;
    }

    @Test
    void reconnectCopiesOfflineSnapshotOnceAndSupportsStandardRestore() throws Exception {
        var local = request(true, true);
        var api = new BackupController(backupService());
        rename("已备份");
        api.create();
        var offline = await(api);
        assertEquals("missing", offline.mirror().status());
        assertEquals(1, offline.items().size());
        String id = offline.items().getFirst().id();
        Path original = zip(id);

        Path volume = Files.createDirectory(disks.resolve("外接盘"));
        mounted = List.of(new Volume(volume, volumeId, FREE_BYTES, true));
        api.mirror(local);
        Path copy = synced(api, volume).resolve(id + ".zip");
        assertEquals(List.of(id), api.state().mirror().ids());
        assertFalse(Files.isSameFile(copy, original));
        assertEquals(-1, Files.mismatch(copy, original));

        // 只改文件时间，不破坏清单。重复扫描应复用完整快照。
        Path database = copy;
        Files.setLastModifiedTime(database, FileTime.fromMillis(1_600_000_000_000L));
        var stamp = Files.getLastModifiedTime(database);
        api.mirror(local);
        synced(api, volume);
        assertEquals(stamp, Files.getLastModifiedTime(database));

        // 模拟本机快照丢失，将异盘快照拷回备份目录，经过真实的校验和重启恢复流程。
        Files.move(original, temp.resolve("原快照"));
        Files.copy(copy, original);
        rename("恢复前");
        Files.writeString(full, "changed");
        Files.delete(thumb);
        api.restore(id, local);
        assertEquals(id, await(api).pending());
        db = new Db(temp.toString());
        assertTrue(db.restoreResult.startsWith("已恢复"), db.restoreResult);
        assertEquals("已备份", name());
        assertEquals("full", Files.readString(full));
        assertEquals("thumb", Files.readString(thumb));
    }

    @Test
    void restoresFromOnlyAnExternalSnapshotOnFreshServer(@TempDir Path newHome) throws Exception {
        addLeaseWithPayment();
        var originalAdmin = new AccountModels.Form("原管理员", "13900000001", true, true, "123456", null);
        new AccountService(db).create(originalAdmin, false);
        Files.writeString(Files.createDirectory(temp.resolve("license")).resolve("installation.id"), "old-device");
        Path volume = Files.createDirectory(disks.resolve("灾备盘"));
        mounted = List.of(new Volume(volume, volumeId, FREE_BYTES, true));
        var source = new BackupController(backupService());
        source.create();
        Path root = synced(source, volume);
        String id = source.state().mirror().ids().getFirst();

        // 新机只有临时管理员与本机授权。恢复唯一输入是从异盘拷回的完整 ZIP。
        db = new Db(newHome.toString());
        TestServices.houses(db);
        var accounts = new AccountService(db);
        var ticket = accounts.create(new AccountModels.Form("临时管理员", "13900000002", true, true, "654321", null), true);
        var local = request(true, true);
        local.setAttribute(Actor.class.getName(), accounts.resolve(ticket));
        Path identity = Files.createDirectory(newHome.resolve("license")).resolve("installation.id");
        Files.writeString(identity, "new-device");
        mounted = List.of();
        var destination = new BackupController(backupService());
        assertTrue(destination.state().items().isEmpty());
        Files.copy(
                root.resolve(id + ".zip"),
                Files.createDirectories(newHome.resolve("backups")).resolve(id + ".zip"));
        assertEquals(id, destination.state().items().getFirst().id());
        destination.restore(id, local);
        assertEquals(id, await(destination).pending());
        assertEquals("临时管理员", name());

        db = new Db(newHome.toString());
        assertTrue(db.restoreResult.startsWith("已恢复"), db.restoreResult);
        assertEquals("new-device", Files.readString(identity));
        var restored = new AccountService(db);
        var login = restored.authenticate(originalAdmin.phone(), originalAdmin.password());
        var actor = restored.resolve(login);
        assertEquals(originalAdmin.name(), actor.name());
        assertTrue(actor.admin());
        assertFalse(restored.users().stream().anyMatch(user -> user.phone().equals("13900000002")));
        request(true, true).setAttribute(Actor.class.getName(), actor);
        var houses = TestServices.houses(db);
        var house = houses.get(1);
        assertEquals("备份测试小区", house.form().community());
        assertEquals(1, house.photos().size());
        assertEquals("full", Files.readString(newHome.resolve("photos").resolve(full.getFileName())));
        assertEquals("thumb", Files.readString(newHome.resolve("photos").resolve(thumb.getFileName())));
        var lease = new LeaseQueries(houses.transactions()).detail(1);
        assertEquals(12345, lease.lease().received());
        assertEquals(1, lease.payments().size());
        var state = new BackupController(backupService()).state();
        assertEquals("", state.pending());
        assertEquals(
                1,
                state.items().stream()
                        .filter(item -> item.kind().equals("safety"))
                        .count());
    }

    @Test
    void damagedZipStaysUnverifiedAcrossDailyRetriesAndRestartUntilRepaired() throws Exception {
        Path volume = Files.createDirectory(disks.resolve("复检盘"));
        mounted = List.of(new Volume(volume, volumeId, FREE_BYTES, true));
        var service = backupService();
        var api = new BackupController(service);
        service.daily();
        Path root = synced(api, volume);
        var previous = api.state().mirror();
        String id = previous.ids().getFirst();
        Path mirrored = root.resolve(id + ".zip");
        byte[] damaged = Files.readAllBytes(mirrored);
        damaged[100] ^= 1;
        Files.write(mirrored, damaged);
        api.mirror(request(true, true));
        var result = await(api).mirror();
        assertEquals("error", result.status());
        assertEquals(previous.lastSuccess(), result.lastSuccess());
        assertFalse(result.ids().contains(id));

        // 定时任务没有生成新快照时也必须复核已知损坏项，重启后沿用本机持久化状态。
        service.daily();
        assertEquals("error", await(api).mirror().status());
        var restarted = backupService();
        var afterRestart = new BackupController(restarted);
        restarted.daily();
        var retry = await(afterRestart);
        assertEquals("error", retry.mirror().status());
        assertFalse(retry.mirror().ids().contains(id));
        assertArrayEquals(damaged, Files.readAllBytes(mirrored));
        assertNotEquals(-1, Files.mismatch(zip(id), mirrored));
        Files.copy(zip(id), mirrored, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        restarted.daily();
        synced(afterRestart, volume);
        assertTrue(afterRestart.state().mirror().ids().contains(id));
    }

    @Test
    void blockedDiskProbeDoesNotDelayLocalManualOrAutomaticBackups() throws Exception {
        Path volume = Files.createDirectory(disks.resolve("慢盘"));
        var probing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        BackupDisks slowProbe = dir -> {
            probing.countDown();
            try {
                if (!release.await(20, TimeUnit.SECONDS)) throw new IOException("模拟探测等待超时");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("模拟探测被中断", interrupted);
            }
            return List.of(new Volume(volume, volumeId, FREE_BYTES, true));
        };
        var service = new BackupService(db, new BackupMirror(db, slowProbe));
        var api = new BackupController(service);
        api.mirror(request(true, true));
        try {
            assertTrue(probing.await(5, TimeUnit.SECONDS));
            api.create();
            var manual = await(api, false);
            assertEquals("checking", manual.mirror().status());
            assertEquals("manual", manual.items().getFirst().kind());
            service.daily();
            var automatic = await(api, false);
            assertEquals("checking", automatic.mirror().status());
            assertEquals(2, automatic.items().size());
        } finally {
            release.countDown();
        }
        Path root = synced(api, volume);
        assertEquals(2, api.state().mirror().ids().size());
        for (var item : backups.list()) {
            assertTrue(Files.isRegularFile(root.resolve(item.id() + ".zip")));
        }
    }

    @Test
    void picksAnInternalDiskWithEnoughRoomAndNeverReplacesAnUnrelatedFile() throws Exception {
        Path usb = Files.createDirectory(disks.resolve("外接"));
        Path small = Files.createDirectory(disks.resolve("小盘"));
        Path conflict = Files.createDirectory(disks.resolve("占用"));
        Path fixed = Files.createDirectory(disks.resolve("可用"));
        Path existing = Files.writeString(conflict.resolve("栖居备份"), "其他文件");
        mounted = List.of(
                new Volume(usb, UUID.randomUUID().toString(), FREE_BYTES, true),
                new Volume(small, UUID.randomUUID().toString(), 1, false),
                new Volume(conflict, UUID.randomUUID().toString(), FREE_BYTES, false),
                new Volume(fixed, volumeId, FREE_BYTES - 1, false));
        var api = new BackupController(backupService());
        api.create();
        synced(api, fixed);
        assertEquals("其他文件", Files.readString(existing));
        assertFalse(Files.exists(usb.resolve("栖居备份")));
        assertFalse(Files.exists(small.resolve("栖居备份")));
    }

    @Test
    void failedFirstTransferLeavesNoPublishedBackupAndRecoversInSameDirectory() throws Exception {
        Path volume = Files.createDirectory(disks.resolve("校验失败"));
        mounted = List.of(new Volume(volume, volumeId, FREE_BYTES, false));
        var source = manual();
        Path photo = zip(source.id());
        byte[] original = Files.readAllBytes(photo);
        Files.writeString(photo, "损坏");
        var api = new BackupController(backupService());
        var admin = request(true, true);
        api.mirror(admin);
        var failure = await(api).mirror();
        assertEquals("error", failure.status());
        assertEquals(0, failure.lastSuccess());
        Path folder = Path.of(failure.path());
        try (var children = Files.list(folder)) {
            assertEquals(0, children.count());
        }
        Files.write(photo, original);
        api.mirror(admin);
        assertEquals(folder, synced(api, volume));
        assertEquals(List.of(source.id()), api.state().mirror().ids());
    }

    @Test
    void remembersVolumeAcrossRestartAndNeverWritesToReplacementAtOldPath() throws Exception {
        Path first = Files.createDirectory(disks.resolve("原盘符"));
        mounted = List.of(new Volume(first, volumeId, FREE_BYTES, true));
        var api = new BackupController(backupService());
        api.create();
        Path root = synced(api, first);
        Path relative = first.toRealPath().relativize(root);
        String originalId = backups.list().getFirst().id();

        Path moved = Files.move(first, disks.resolve("新盘符"));
        Files.createDirectory(first);
        var replacement = new Volume(first, UUID.randomUUID().toString(), FREE_BYTES, true);
        mounted = List.of(replacement);
        var restarted = new BackupController(backupService());
        restarted.create();
        var missing = await(restarted);
        assertEquals("missing", missing.mirror().status());
        assertEquals(2, missing.items().size());

        mounted = List.of(replacement, new Volume(moved, volumeId, FREE_BYTES, true));
        restarted.mirror(request(true, true));
        Path destination = synced(restarted, moved);
        assertTrue(Files.isSameFile(moved.resolve(relative), destination));
        assertTrue(Files.exists(destination.resolve(originalId + ".zip")));
        assertEquals(2, restarted.state().mirror().ids().size());
        try (var contents = Files.list(first)) {
            assertEquals(0, contents.count());
        }
    }

    @Test
    void insufficientSpacePreservesLocalBackupAndRetriesWhenSpaceReturns() throws Exception {
        Path volume = Files.createDirectory(disks.resolve("空间不足"));
        mounted = List.of(new Volume(volume, volumeId, FREE_BYTES, false));
        var service = backupService();
        var api = new BackupController(service);
        api.create();
        Path root = synced(api, volume);
        String firstId = backups.list().getFirst().id();

        mounted = List.of(new Volume(volume, volumeId, 1, false));
        service.daily();
        var failed = await(api);
        assertEquals("error", failed.mirror().status());
        assertEquals(2, failed.items().size());
        String autoId = failed.items().stream()
                .filter(item -> item.kind().equals("auto"))
                .findFirst()
                .orElseThrow()
                .id();
        assertTrue(Files.isRegularFile(root.resolve(firstId + ".zip")));
        assertTrue(Files.notExists(root.resolve(autoId + ".zip")));

        mounted = List.of(new Volume(volume, volumeId, FREE_BYTES, false));
        api.mirror(request(true, true));
        synced(api, volume);
        assertEquals(Set.of(firstId, autoId), Set.copyOf(api.state().mirror().ids()));
        assertTrue(Files.isRegularFile(root.resolve(autoId + ".zip")));
    }

    @Test
    void retainsNewlyImportedOldZipAndRestoredTargetAlongsideSafetyOnBothDisks() throws Exception {
        Path volume = Files.createDirectory(disks.resolve("移动盘"));
        mounted = List.of(new Volume(volume, volumeId, FREE_BYTES, true));
        var local = request(true, true);
        var api = new BackupController(backupService());
        var old = backups.create("manual", 1600000000000L, null);
        byte[] original = Files.readAllBytes(zip(old.id()));
        rename("稍后恢复");
        api.create();
        var root = synced(api, volume);
        api.create();
        synced(api, volume);
        assertFalse(Files.exists(zip(old.id())));
        assertFalse(Files.exists(root.resolve(old.id() + ".zip")));
        local.setContent(original);
        var imported = api.importZip(local);
        synced(api, volume);
        assertEquals(2, imported.items().size());
        assertEquals(imported.importedId(), imported.items().getFirst().id());
        assertEquals(old.createdAt(), imported.items().getFirst().createdAt());
        api.create();
        synced(api, volume);
        assertEquals(imported.importedId(), api.state().items().getLast().id());
        api.restore(imported.importedId(), local);
        assertEquals(imported.importedId(), await(api).pending());
        db = new Db(temp.toString());
        assertEquals("A", name());
        var restarted = backupService();
        restarted.daily();
        var afterRestart = new BackupController(restarted);
        synced(afterRestart, volume);
        var items = afterRestart.state().items();
        assertEquals(
                List.of("safety", "import"),
                items.stream().map(BackupFiles.Item::kind).toList());
        assertEquals(imported.importedId(), items.getLast().id());
        for (var folder : List.of(root, temp.resolve("backups"))) {
            try (var entries = Files.list(folder)) {
                assertEquals(
                        items.stream().map(item -> item.id() + ".zip").collect(Collectors.toSet()),
                        entries.map(path -> path.getFileName().toString()).collect(Collectors.toSet()));
            }
        }
    }

    @Test
    void oldDirectoriesAndCustomerFilesSurviveRotationAndFailedWrites() throws Exception {
        var first = manual();
        Path root = temp.resolve("backups");
        String legacyId = "1600000000000-auto-000000000001";
        var folder = Files.move(unpack(first), root.resolve(legacyId));
        Path customer = Files.copy(zip(first.id()), root.resolve("1600000000000-manual-000000000002.zip"));
        Path unrelated = Files.writeString(root.resolve("说明.txt"), "无关文件");
        manual();
        manual();
        List<BackupFiles.Item> retained = backups.managed();
        assertEquals(2, retained.size());
        Files.delete(thumb);
        assertThrows(IOException.class, this::manual);
        assertEquals(retained, backups.managed());
        try (var entries = Files.list(root)) {
            assertEquals(5, entries.count());
        }
        Files.writeString(thumb, "thumb");
        var legacy = backups.list().stream()
                .filter(item -> item.id().equals(legacyId))
                .findFirst()
                .orElseThrow();
        assertFalse(legacy.archive());
        rename("原库");
        backups.prepare(legacy.id());
        db = new Db(temp.toString());
        assertEquals("A", name());
        assertTrue(Files.exists(folder.resolve("house.db")));
        assertTrue(Files.exists(customer));
        assertEquals("无关文件", Files.readString(unrelated));
    }

    @Test
    void dailyMirrorKeepsOnlyTheTwoLatestManagedZipsWithoutTouchingUserFiles() throws Exception {
        Path volume = Files.createDirectory(disks.resolve("备份盘"));
        mounted = List.of(new Volume(volume, volumeId, FREE_BYTES, false));
        var service = backupService();
        var api = new BackupController(service);
        var manualBackup = manual();
        long now = System.currentTimeMillis();
        for (int days = 7; days > 0; days--) {
            backups.daily(now - Duration.ofDays(days).toMillis());
        }
        String oldest = backups.list().getLast().id();
        api.mirror(request(true, true));
        Path root = synced(api, volume);
        assertTrue(Files.exists(root.resolve(oldest + ".zip")));
        Path untouched = Files.writeString(root.resolve("客户自存.zip"), "unchanged");
        Path legacy = Files.createDirectory(root.resolve(manualBackup.id()));

        service.daily();
        synced(api, volume);
        var local = backups.list();
        assertEquals(
                2, local.stream().filter(item -> item.kind().equals("auto")).count());
        assertFalse(local.contains(manualBackup));
        assertEquals("unchanged", Files.readString(untouched));
        assertTrue(Files.isDirectory(legacy));
        var expected = local.stream().map(BackupFiles.Item::id).collect(Collectors.toSet());
        assertEquals(expected, Set.copyOf(api.state().mirror().ids()));
        assertTrue(Files.notExists(root.resolve(oldest + ".zip")));
        for (String id : expected) {
            assertTrue(Files.isRegularFile(root.resolve(id + ".zip")));
        }
    }
}
