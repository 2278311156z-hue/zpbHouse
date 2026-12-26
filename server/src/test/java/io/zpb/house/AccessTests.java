package io.zpb.house;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import io.zpb.license.LicenseClients;
import io.zpb.license.LicenseStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.json.JsonMapper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AccessTests {
    private static final Accounts.Form ADMIN = new Accounts.Form("杨", "13900001111", true, true, "Test-Adm1", null);
    private static final Accounts.Form STAFF = new Accounts.Form("林", "13900002222", false, true, "Temp-Staff8", null);

    @Test
    void accountsAndSessions(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        new HouseStore(db);
        var accounts = new Accounts(db);
        assertTrue(accounts.needsSetup());
        var admin = accounts.create(ADMIN, true);
        assertFalse(accounts.needsSetup());
        assertTrue(accounts.resolve(admin).admin());
        assertFalse(accounts.resolve(admin).mustChange());
        assertEquals(409, assertThrows(ApiError.class, () -> accounts.create(STAFF, true)).http());
        assertEquals(401, assertThrows(ApiError.class, () -> accounts.authenticate(ADMIN.phone(), "BadPass8")).http());
        assertEquals(admin, accounts.authenticate(ADMIN.phone(), ADMIN.password()));
        var user = accounts.create(STAFF, false);
        assertEquals(409, assertThrows(ApiError.class, () -> accounts.create(STAFF, false)).http());
        assertFalse(accounts.resolve(user).mustChange());
        assertThrows(ApiError.class, () -> accounts.changePassword(user, "WrongPass", STAFF.password()));
        var changed = accounts.changePassword(user, STAFF.password(), "Test-Staff9");
        assertNull(accounts.resolve(user));
        assertFalse(accounts.resolve(changed).mustChange());
        var disabled = new Accounts.Form(STAFF.name(), STAFF.phone(), false, false, null, admin.id());
        assertThrows(ApiError.class, () -> accounts.update(admin, admin.id(), disabled));
        accounts.update(admin, user.id(), disabled);
        assertNull(accounts.resolve(changed));
        assertThrows(ApiError.class, () -> accounts.authenticate(STAFF.phone(), "Test-Staff9"));
        assertEquals(1, accounts.people().size());
        accounts.update(admin, user.id(), STAFF);
        assertFalse(accounts.resolve(accounts.authenticate(STAFF.phone(), STAFF.password())).mustChange());
        assertThrows(ApiError.class, () -> accounts.update(changed, admin.id(),
                new Accounts.Form(ADMIN.name(), ADMIN.phone(), false, true, null, null)));
        assertTrue(accounts.resolve(admin).admin());
    }

    @Test
    void defaultPasswordOnlyForAddedUsersAndChangesAreVoluntary(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        var accounts = new Accounts(db);
        var unset = new Accounts.Form(STAFF.name(), STAFF.phone(), false, true, null, null);
        var sixDigits = new Accounts.Form(STAFF.name(), STAFF.phone(), false, true, "123456", null);
        assertThrows(ApiError.class, () -> accounts.create(unset, true));
        assertThrows(ApiError.class, () -> accounts.create(sixDigits, true));
        var admin = accounts.create(ADMIN, true);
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
        assertFalse(accounts.resolve(accounts.authenticate(STAFF.phone(), "654321")).mustChange());
        accounts.update(admin, initial.id(), sixDigits);
        assertFalse(accounts.resolve(accounts.authenticate(STAFF.phone(), "123456")).mustChange());
        var extra = new Accounts.Form("新管理员", "13900003333", true, true, "", null);
        accounts.create(extra, false);
        assertTrue(accounts.resolve(accounts.authenticate(extra.phone(), "123456")).admin());
    }

    @Test
    void gateRequiresSessionLicenseAndRole(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        var accounts = new Accounts(db);
        var staff = accounts.create(STAFF, false);
        try (var c = db.open()) {
            HouseStore.update(c, "UPDATE users SET must_change=1 WHERE id=?", staff.id());
        }
        assertFalse(accounts.resolve(staff).mustChange());
        var session = new MockHttpSession();
        session.setAttribute("ticket", staff);
        var pair = KeyPairGenerator.getInstance("RSA");
        pair.initialize(3072);
        var keys = pair.generateKeyPair();
        var trust = Map.of("test", (RSAPublicKey)keys.getPublic());
        var dir = root.resolve("license");
        try (var license = LicenseClients.open("house-access-test", dir, trust)) {
            var discovery = new HouseDiscovery(db, Lan.loopback());
            var api = new AccountApi(accounts, Lan.loopback(), license, discovery, new ClientRelease(db, "missing.zip"));
            var state = api.session(new MockHttpServletRequest("GET", "/api/session"));
            var out = JsonMapper.builder().build().valueToTree(state);
            assertEquals("qiju-house", out.path("product").asString());
            assertEquals(discovery.instanceId(), out.path("instanceId").asString());
            assertNotEquals(license.current().licenseId(), state.instanceId());
            assertFalse(out.path("discovery").asBoolean(true));
            var gate = new AccessGate(accounts, license, Lan.loopback(), JsonMapper.builder().build());
            assertEquals(401, check(gate, "/api/houses", null));
            assertEquals(401, check(gate, "/api/addresses", null));
            assertEquals(403, check(gate, "/api/addresses", session));
            assertEquals(403, check(gate, "/api/photos/45", session));
            assertEquals(200, check(gate, "/api/license/status", session));
            assertEquals(403, check(gate, "/api/license/info", session));
            var id = license.current().licenseId();
            assertNotNull(id);
            var header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test")
                    .type(new JOSEObjectType("offline-license+jws")).build();
            var payload = new Payload("""
                    {"version":1,"licenseId":"%s","issuedAt":%d,"expiresAt":null}
                    """.formatted(id, System.currentTimeMillis()));
            var signature = new JWSObject(header, payload);
            signature.sign(new RSASSASigner(keys.getPrivate()));
            assertEquals(LicenseStatus.ACTIVE, license.activate(signature.serialize()).status());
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
            gate.doFilter(req, success, (r, s) -> assertEquals(staff.id(),
                    ((Actor) r.getAttribute(Actor.class.getName())).id()));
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
