package io.zpb.house;

import static org.junit.jupiter.api.Assertions.*;

import io.zpb.house.controller.BackupController;
import io.zpb.house.dao.BackupFiles;
import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseForm;
import io.zpb.house.security.BackupWriteGate;
import io.zpb.house.service.BackupService;
import io.zpb.house.service.HouseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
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
        var store = new HouseService(db);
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
        var copy = temp.resolve("backups").resolve(item.id());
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
        assertEquals(1, new HouseService(db).get(1).photos().size());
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
        var dir = temp.resolve("backups").resolve(item.id());
        rename("Current");
        assertThrows(IOException.class, () -> backups.prepare("../house.db"));
        backups.prepare(item.id());
        Files.writeString(dir.resolve("photos").resolve(full.getFileName()), "bad");
        db = new Db(temp.toString());
        assertTrue(db.restoreResult.startsWith("恢复失败"));
        assertEquals("Current", name());
        assertEquals("full", Files.readString(full));
        assertFalse(backups.hasPending());
        assertThrows(IOException.class, () -> backups.prepare(item.id()));
        Files.writeString(dir.resolve("house.db"), "bad");
        assertThrows(IOException.class, () -> backups.prepare(item.id()));
        Files.delete(thumb);
        assertThrows(IOException.class, this::manual);
        assertEquals(1, backups.list().size());
    }

    @Test
    void restoresLeasesPaymentsAndAddressHistoryAsOneSnapshot() throws Exception {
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
    }

    @Test
    void automaticRetentionDoesNotRemoveManualOrQueuedRecovery() throws Exception {
        var chosen = manual();
        long time = System.currentTimeMillis();
        for (int i = 0; i < 9; i++) {
            backups.daily(time);
            backups.daily(time);
            time += Duration.ofDays(1).toMillis();
        }
        assertEquals(8, backups.list().size());
        assertTrue(backups.list().contains(chosen));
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
        var service = new BackupService(db);
        var api = new BackupController(service);
        var item = manual();
        var employee = request(false, true);
        assertEquals(403, assertThrows(ApiError.class, api::state).http());
        assertEquals(403, assertThrows(ApiError.class, api::create).http());
        assertEquals(
                403,
                assertThrows(ApiError.class, () -> api.restore(item.id(), employee))
                        .http());
        var remoteAdmin = request(true, false);
        assertEquals(1, api.state().items().size());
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
        var gate = new BackupWriteGate(service);
        var response = new MockHttpServletResponse();
        local.setRequestURI("/api/houses");
        local.setMethod("POST");
        gate.doFilter(local, response, (req, res) -> fail("不应执行写入"));
        assertEquals(409, response.getStatus());
        api.cancel(local);
        assertFalse(service.pending());
        assertEquals("手动备份", api.create().busy());
        await(api);
        assertEquals(2, api.state().items().size());
    }

    private static void await(BackupController api) {
        assertTimeout(Duration.ofSeconds(5), () -> {
            var deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
            while (System.nanoTime() < deadline && !api.state().busy().isEmpty()) Thread.sleep(20);
            assertEquals("", api.state().busy());
            assertEquals("", api.state().error());
        });
    }
}
