package io.zpb.house;

import static org.junit.jupiter.api.Assertions.*;

import io.zpb.house.controller.ClientReleaseController;
import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.service.ClientDevices;
import io.zpb.house.service.ClientReleaseService;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class ClientDevicesTest {
    private static final String ID = "a".repeat(32);
    private static final String IP = "192.168.31.42";
    private static final long BUILD = 20261226143259L;
    private static final long NOW = 1_798_000_000_000L;

    private static ClientDevices.Report report(long build, String state) {
        return new ClientDevices.Report(ID, "前台电脑", build, state, null);
    }

    @Test
    void oldDeviceHistoryRequiresNewHeartbeatBeforePilot(@TempDir Path root) throws Exception {
        var path = root.resolve("devices.json");
        Files.writeString(
                path,
                """
                [{"id":"%s","name":"前台","ip":"%s","build":%d,
                  "state":"idle","lastSeen":%d,"online":true,"legacy":false}]
                """
                        .formatted(ID, IP, BUILD, NOW));
        var devices = new ClientDevices(path);
        var existing = devices.list(NOW).getFirst();
        assertFalse(existing.online());
        assertFalse(existing.pilotCapable());
        devices.accept(report(BUILD, "idle"), IP, NOW + 1, true);
        devices.flush();
        var restored = new ClientDevices(path);
        assertTrue(restored.list(NOW + 2).getFirst().pilotCapable());
        restored.accept(report(BUILD, "idle"), IP, NOW + 3);
        assertFalse(restored.list(NOW + 4).getFirst().pilotCapable());
    }

    @Test
    void reportsUseServerTimeSurviveRestartAndRejectStaleShutdown(@TempDir Path root) {
        Path path = root.resolve("devices.json");
        var devices = new ClientDevices(path);
        devices.accept(report(BUILD, "countdown"), IP, NOW);
        var row = devices.list(NOW).getFirst();
        assertEquals(IP, row.ip());
        assertEquals(NOW, row.lastSeen());
        assertTrue(devices.list(NOW + 44_999).getFirst().online());
        assertFalse(devices.list(NOW + 45_000).getFirst().online());
        devices.accept(report(BUILD, "restarting"), IP, NOW + 50_000);
        devices.accept(report(BUILD + 1, "updated"), IP, NOW + 52_000);
        devices.accept(report(BUILD, "closed"), IP, NOW + 53_000);
        assertEquals(1, devices.list(NOW + 54_000).size());
        row = devices.list(NOW + 54_000).getFirst();
        assertEquals(BUILD + 1, row.build());
        assertEquals("updated", row.state());
        assertTrue(row.online());
        devices.flush();
        var restored = new ClientDevices(path);
        var prior = restored.list(NOW + 55_000).getFirst();
        assertFalse(prior.online());
        assertEquals(row.lastSeen(), prior.lastSeen());
        assertEquals(row.build(), prior.build());
        restored.accept(report(BUILD + 1, "idle"), IP, NOW + 56_000);
        assertTrue(restored.list(NOW + 56_000).getFirst().online());
        restored.accept(report(BUILD + 1, "closed"), IP, NOW + 57_000);
        assertFalse(restored.list(NOW + 57_000).getFirst().online());
    }

    @Test
    void legacyUsesOnlySourceIpAndYieldsToNativeClient(@TempDir Path root) {
        var devices = new ClientDevices(root.resolve("devices.json"));
        var legacy = new ClientDevices.Report("", "", BUILD, "idle", true);
        devices.accept(legacy, IP, NOW);
        devices.accept(legacy, IP, NOW + 1);
        assertEquals(1, devices.list(NOW + 2).size());
        assertTrue(devices.list(NOW + 2).getFirst().legacy());
        devices.accept(report(BUILD + 1, "idle"), IP, NOW + 3);
        devices.accept(legacy, IP, NOW + 4);
        assertEquals(1, devices.list(NOW + 5).size());
        assertFalse(devices.list(NOW + 5).getFirst().legacy());
        devices.accept(legacy, "192.168.31.43", NOW + 6);
        assertEquals(2, devices.list(NOW + 7).size());
    }

    @Test
    void untrustedReportsAreValidatedBoundedAndCanRecover(@TempDir Path root) throws Exception {
        Path path = root.resolve("devices.json");
        Files.writeString(path, "corrupt history");
        var devices = new ClientDevices(path);
        assertTrue(devices.list(NOW).isEmpty());
        assertThrows(ApiError.class, () -> devices.accept(report(12, "idle"), IP, NOW));
        assertThrows(ApiError.class, () -> devices.accept(report(BUILD, "other"), IP, NOW));
        assertThrows(
                ApiError.class,
                () -> devices.accept(new ClientDevices.Report(ID, "a\nb", BUILD, "idle", false), IP, NOW));
        assertThrows(
                ApiError.class, () -> devices.accept(new ClientDevices.Report(ID, "pc", BUILD, "idle", true), IP, NOW));
        assertThrows(
                ApiError.class,
                () -> devices.accept(new ClientDevices.Report("?", "pc", BUILD, "idle", false), IP, NOW));
        for (int i = 0; i < 100; i++) {
            devices.accept(new ClientDevices.Report("%032x".formatted(i), "pc", BUILD, "idle", false), IP, NOW + i);
        }
        assertEquals(24, devices.list(NOW + 102).size());
        devices.accept(report(BUILD, "idle"), IP, NOW + 60_000);
        assertEquals(25, devices.list(NOW + 60_000).size());
        devices.flush();
        assertEquals(25, new ClientDevices(path).list(NOW + 60_001).size());
    }

    @Test
    void modeRequiresLocalAdminAndExactPublishedBuild(@TempDir Path root) throws Exception {
        var service = new ClientReleaseService(
                new Db(root.toString()), root.resolve("missing.zip").toString());
        var release = new ClientReleaseController(service);
        var req = new MockHttpServletRequest("POST", "/api/client-release/mode");
        var change = new ClientReleaseService.Change(BUILD, true);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
        try {
            assertEquals(401, assertThrows(ApiError.class, release::devices).http());
            req.setAttribute(Actor.class.getName(), new Actor(1L, "员工", "18000000001", false, false));
            assertEquals(403, assertThrows(ApiError.class, release::devices).http());
            assertEquals(
                    403,
                    assertThrows(ApiError.class, () -> release.mode(req, change))
                            .http());
            req.setAttribute(Actor.class.getName(), new Actor(2L, "管理员", "18000000002", true, false));
            req.setRemoteAddr(IP);
            assertEquals(
                    403,
                    assertThrows(ApiError.class, () -> release.mode(req, change))
                            .http());
            req.setRemoteAddr("127.0.0.1");
            assertEquals(
                    409,
                    assertThrows(ApiError.class, () -> release.mode(req, change))
                            .http());
            assertEquals(
                    400,
                    assertThrows(ApiError.class, () -> release.mode(req, new ClientReleaseService.Change(BUILD, null)))
                            .http());
            assertFalse(service.policy().force());
            assertEquals(0, service.policy().build());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }
}
