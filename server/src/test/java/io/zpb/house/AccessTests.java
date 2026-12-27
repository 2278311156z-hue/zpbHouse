package io.zpb.house;

import static org.junit.jupiter.api.Assertions.*;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import io.zpb.house.controller.AccountController;
import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.AccountModels;
import io.zpb.house.model.Actor;
import io.zpb.house.network.HouseDiscovery;
import io.zpb.house.network.Lan;
import io.zpb.house.security.AccessGate;
import io.zpb.house.service.AccountService;
import io.zpb.house.service.ClientReleaseService;
import io.zpb.house.service.HouseService;
import io.zpb.license.LicenseClients;
import io.zpb.license.LicenseStatus;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.json.JsonMapper;

class AccessTests {
    private static final AccountModels.Form ADMIN =
            new AccountModels.Form("杨", "13900001111", true, true, "Test-Adm1", null);
    private static final AccountModels.Form STAFF =
            new AccountModels.Form("林", "13900002222", false, true, "Temp-Staff8", null);

    private static void assertLoginDenied(AccountService accounts, String phone, String password, String message) {
        var error = assertThrows(ApiError.class, () -> accounts.authenticate(phone, password));
        assertEquals(401, error.http());
        assertEquals(message, error.getMessage());
    }

    @Test
    void accountsAndSessions(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        new HouseService(db);
        var accounts = new AccountService(db);
        assertTrue(accounts.needsSetup());
        var admin = accounts.create(ADMIN, true);
        assertFalse(accounts.needsSetup());
        assertTrue(accounts.resolve(admin).admin());
        assertFalse(accounts.resolve(admin).mustChange());
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> accounts.create(STAFF, true)).http());
        assertLoginDenied(accounts, ADMIN.phone(), "BadPass8", "手机号或密码错误");
        assertLoginDenied(accounts, "13900009999", ADMIN.password(), "手机号或密码错误");
        assertEquals(admin, accounts.authenticate(ADMIN.phone(), ADMIN.password()));
        var user = accounts.create(STAFF, false);
        assertEquals(
                409,
                assertThrows(ApiError.class, () -> accounts.create(STAFF, false))
                        .http());
        assertFalse(accounts.resolve(user).mustChange());
        assertThrows(ApiError.class, () -> accounts.changePassword(user, "WrongPass", STAFF.password()));
        var changed = accounts.changePassword(user, STAFF.password(), "Test-Staff9");
        assertNull(accounts.resolve(user));
        assertFalse(accounts.resolve(changed).mustChange());
        var disabled = new AccountModels.Form(STAFF.name(), STAFF.phone(), false, false, null, admin.id());
        assertThrows(ApiError.class, () -> accounts.update(admin, admin.id(), disabled));
        accounts.update(admin, user.id(), disabled);
        assertNull(accounts.resolve(changed));
        assertLoginDenied(accounts, STAFF.phone(), STAFF.password(), "手机号或密码错误");
        assertLoginDenied(accounts, STAFF.phone(), "Test-Staff9", "账号已停用，请联系管理员");
        assertEquals(1, accounts.people().size());
        accounts.update(admin, user.id(), STAFF);
        assertFalse(accounts.resolve(accounts.authenticate(STAFF.phone(), STAFF.password()))
                .mustChange());
        assertThrows(
                ApiError.class,
                () -> accounts.update(
                        changed,
                        admin.id(),
                        new AccountModels.Form(ADMIN.name(), ADMIN.phone(), false, true, null, null)));
        assertTrue(accounts.resolve(admin).admin());
    }

    @Test
    void defaultPasswordOnlyForAddedUsersAndChangesAreVoluntary(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        var accounts = new AccountService(db);
        var unset = new AccountModels.Form(STAFF.name(), STAFF.phone(), false, true, null, null);
        var sixDigits = new AccountModels.Form(STAFF.name(), STAFF.phone(), false, true, "123456", null);
        assertThrows(ApiError.class, () -> accounts.create(unset, true));
        var tooShort = new AccountModels.Form(ADMIN.name(), ADMIN.phone(), true, true, "12345", null);
        assertEquals(
                "密码至少 6 个字符",
                assertThrows(ApiError.class, () -> accounts.create(tooShort, true))
                        .getMessage());
        var admin =
                accounts.create(new AccountModels.Form(ADMIN.name(), ADMIN.phone(), true, true, "123456", null), true);
        assertEquals(admin, accounts.authenticate(ADMIN.phone(), "123456"));
        var initial = accounts.create(unset, false);
        assertEquals(initial, accounts.authenticate(STAFF.phone(), "123456"));
        assertFalse(accounts.resolve(initial).mustChange());
        assertThrows(ApiError.class, () -> accounts.changePassword(initial, "123456", "12345"));
        var same = accounts.changePassword(initial, "123456", "123456");
        assertNull(accounts.resolve(initial));
        assertEquals(same, accounts.authenticate(STAFF.phone(), "123456"));
        var changed = accounts.changePassword(same, "123456", "654321");
        assertEquals(changed, accounts.authenticate(STAFF.phone(), "654321"));
        accounts.update(admin, initial.id(), unset);
        assertFalse(
                accounts.resolve(accounts.authenticate(STAFF.phone(), "654321")).mustChange());
        accounts.update(admin, initial.id(), sixDigits);
        assertFalse(
                accounts.resolve(accounts.authenticate(STAFF.phone(), "123456")).mustChange());
        var extra = new AccountModels.Form("新管理员", "13900003333", true, true, "", null);
        accounts.create(extra, false);
        assertTrue(
                accounts.resolve(accounts.authenticate(extra.phone(), "123456")).admin());
    }

    @Test
    void passwordLengthCountsCharactersAndPreservesLongValues(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        var accounts = new AccountService(db);
        var admin = accounts.create(ADMIN, true);
        String five = "🌟".repeat(5);
        var shortForm = new AccountModels.Form(STAFF.name(), STAFF.phone(), false, true, five, null);
        assertThrows(ApiError.class, () -> accounts.create(shortForm, false));
        var user = accounts.create(
                new AccountModels.Form(STAFF.name(), STAFF.phone(), false, true, five + "星", null), false);
        assertThrows(ApiError.class, () -> accounts.update(admin, user.id(), shortForm));
        assertEquals(user, accounts.authenticate(STAFF.phone(), five + "星"));
        String prefix = "中文".repeat(4096);
        accounts.update(
                admin, user.id(), new AccountModels.Form(STAFF.name(), STAFF.phone(), false, true, prefix + "甲", null));
        var reopened = new AccountService(db);
        assertLoginDenied(reopened, STAFF.phone(), prefix + "乙", "手机号或密码错误");
        var ticket = reopened.authenticate(STAFF.phone(), prefix + "甲");
        var changed = reopened.changePassword(ticket, prefix + "甲", " 中文密码 ");
        assertEquals(changed, reopened.authenticate(STAFF.phone(), " 中文密码 "));
        assertLoginDenied(reopened, STAFF.phone(), "中文密码", "手机号或密码错误");
    }

    @Test
    void existingBcryptPasswordsStillWorkAndCanBeChanged(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        var accounts = new AccountService(db);
        var admin = accounts.create(ADMIN, true);
        String legacy = "x".repeat(72);
        var bcrypt = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(4);
        try (var conn = db.open()) {
            FixtureSql.update(conn, "UPDATE users SET password_hash=? WHERE id=?", bcrypt.encode(legacy), admin.id());
        }
        assertEquals(admin, accounts.authenticate(ADMIN.phone(), legacy));
        assertLoginDenied(accounts, ADMIN.phone(), legacy + "a", "手机号或密码错误");
        var changed = accounts.changePassword(admin, legacy, legacy + "a");
        assertEquals(changed, accounts.authenticate(ADMIN.phone(), legacy + "a"));
        assertLoginDenied(accounts, ADMIN.phone(), legacy + "b", "手机号或密码错误");
    }

    @Test
    void gateRequiresSessionLicenseAndRole(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        var accounts = new AccountService(db);
        var staff = accounts.create(STAFF, false);
        try (var c = db.open()) {
            FixtureSql.update(c, "UPDATE users SET must_change=1 WHERE id=?", staff.id());
        }
        assertFalse(accounts.resolve(staff).mustChange());
        var session = new MockHttpSession();
        session.setAttribute("ticket", staff);
        var pair = KeyPairGenerator.getInstance("RSA");
        pair.initialize(3072);
        var keys = pair.generateKeyPair();
        var trust = Map.of("test", (RSAPublicKey) keys.getPublic());
        var dir = root.resolve("license");
        try (var license = LicenseClients.open("house-access-test", dir, trust)) {
            var discovery = new HouseDiscovery(db, Lan.loopback());
            var api = new AccountController(
                    accounts, Lan.loopback(), license, discovery, new ClientReleaseService(db, "missing.zip"));
            var state = api.session(new MockHttpServletRequest("GET", "/api/session"));
            var out = JsonMapper.builder().build().valueToTree(state);
            assertEquals("qiju-house", out.path("product").asString());
            assertEquals(discovery.instanceId(), out.path("instanceId").asString());
            assertNotEquals(license.current().licenseId(), state.instanceId());
            assertFalse(out.path("discovery").asBoolean(true));
            var gate = new AccessGate(
                    accounts, license, Lan.loopback(), JsonMapper.builder().build());
            assertEquals(401, check(gate, "/api/houses", null));
            assertEquals(401, check(gate, "/api/addresses", null));
            assertEquals(403, check(gate, "/api/addresses", session));
            assertEquals(403, check(gate, "/api/photos/45", session));
            assertEquals(200, check(gate, "/api/license/status", session));
            assertEquals(403, check(gate, "/api/license/info", session));
            var id = license.current().licenseId();
            assertNotNull(id);
            var header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                    .keyID("test")
                    .type(new JOSEObjectType("offline-license+jws"))
                    .build();
            var payload = new Payload(
                    """
                    {"version":1,"licenseId":"%s","issuedAt":%d,"expiresAt":null}
                    """
                            .formatted(id, System.currentTimeMillis()));
            var signature = new JWSObject(header, payload);
            signature.sign(new RSASSASigner(keys.getPrivate()));
            assertEquals(
                    LicenseStatus.ACTIVE,
                    license.activate(signature.serialize()).status());
            assertEquals(200, check(gate, "/api/houses", session));
            assertEquals(200, check(gate, "/api/addresses", session));
            assertEquals(403, check(gate, "/api/users", session));
            var req = new MockHttpServletRequest("POST", "/api/houses");
            req.setSession(session);
            var res = new MockHttpServletResponse();
            gate.doFilter(req, res, (r, s) -> fail("Missing CSRF"));
            assertEquals(403, res.getStatus());
            req.addHeader("X-CSRF-TOKEN", AccessGate.csrf(session));
            var success = new MockHttpServletResponse();
            gate.doFilter(
                    req,
                    success,
                    (r, s) -> assertEquals(staff.id(), ((Actor) r.getAttribute(Actor.class.getName())).id()));
            assertEquals(200, success.getStatus());
        }
        try (var reopened = LicenseClients.open("house-access-test", dir, trust)) {
            assertEquals(LicenseStatus.ACTIVE, reopened.current().status());
        }
    }

    private static int check(AccessGate gate, String path, MockHttpSession session) throws Exception {
        var request = new MockHttpServletRequest("GET", path);
        request.setSession(session);
        var response = new MockHttpServletResponse();
        gate.doFilter(request, response, (req, res) -> {});
        return response.getStatus();
    }

    @Test
    void subnetMask() throws Exception {
        var ip = (Inet4Address) InetAddress.getByName("192.168.20.131");
        var lan = new Lan(ip, 25);
        assertTrue(lan.allows("192.168.20.254"));
        assertFalse(lan.allows("192.168.20.2"));
        assertFalse(lan.allows("192.168.21.254"));
        assertFalse(Lan.loopback().allows("192.168.20.131"));
    }
}
