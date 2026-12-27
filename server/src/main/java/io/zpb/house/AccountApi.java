package io.zpb.house;

import io.zpb.license.LicenseClient;
import io.zpb.license.LicenseStatus;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
final class AccountApi {
    private static final Map<String, Boolean> OK = Map.of("ok", true);
    private final Accounts accounts;
    private final Lan lan;
    private final LicenseClient client;
    private final HouseDiscovery discovery;
    private final ClientRelease release;
    private final LoginAttempts attempts = new LoginAttempts();

    AccountApi(Accounts accounts, Lan lan, LicenseClient client, HouseDiscovery discovery, ClientRelease release) {
        this.release = release;
        this.accounts = accounts;
        this.lan = lan;
        this.client = client;
        this.discovery = discovery;
    }

    record Session(
            boolean setup,
            boolean local,
            boolean demo,
            Actor user,
            String csrf,
            LicenseStatus status,
            String lan,
            String product,
            String instanceId,
            boolean discovery,
            long clientBuild,
            boolean clientForce) {}

    record SignIn(String phone, String password) {}

    record Password(String oldPassword, String newPassword) {}

    @GetMapping("/session")
    Session session(HttpServletRequest request) throws SQLException {
        Actor user = (Actor) request.getAttribute(Actor.class.getName());
        var policy = release.policy();
        return new Session(
                accounts.needsSetup(),
                Lan.local(request.getRemoteAddr()),
                Application.DEMO,
                user,
                AccessGate.csrf(request.getSession()),
                client.current().status(),
                lan.lanAvailable() ? lan.host() : null,
                "qiju-house",
                discovery.instanceId(),
                discovery.listening(),
                policy.build(),
                policy.force());
    }

    @PostMapping(path = "/setup", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Boolean> setup(@RequestBody Accounts.Form form, HttpServletRequest req) throws SQLException {
        if (!Lan.local(req.getRemoteAddr())) throw new ApiError(403, "只允许在服务器本机初始化");
        if (!accounts.needsSetup()) throw new ApiError(409, "管理员已初始化，请直接登录");
        AccessGate.login(req, accounts.create(form, true));
        return OK;
    }

    @PostMapping(path = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Boolean> login(@RequestBody SignIn form, HttpServletRequest req) throws SQLException {
        String key = req.getRemoteAddr();
        attempts.begin(key);
        AccessGate.login(req, accounts.authenticate(form.phone(), form.password()));
        attempts.success(key);
        return OK;
    }

    @PostMapping("/logout")
    Map<String, Boolean> logout(HttpServletRequest req) {
        var session = req.getSession(false);
        if (session != null) session.invalidate();
        return OK;
    }

    @PostMapping(path = "/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Boolean> password(@RequestBody Password form, HttpServletRequest req) throws SQLException {
        var key = req.getRemoteAddr();
        attempts.begin(key);
        AccessGate.login(req, accounts.changePassword(AccessGate.ticket(req), form.oldPassword(), form.newPassword()));
        attempts.success(key);
        return OK;
    }

    @GetMapping("/users")
    List<Accounts.User> users() throws SQLException {
        Actor.requireAdmin();
        return accounts.users();
    }

    @PostMapping(path = "/users", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Boolean> create(@RequestBody Accounts.Form user) throws SQLException {
        Actor.requireAdmin();
        accounts.create(user, false);
        return OK;
    }

    @PutMapping(path = "/users/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Boolean> edit(@PathVariable long id, @RequestBody Accounts.Form user, HttpServletRequest req)
            throws SQLException {
        Actor.requireAdmin();
        var ticket = AccessGate.ticket(req);
        accounts.update(ticket, id, user);
        if (ticket.id() == id) {
            req.getSession().setAttribute("ticket", new Accounts.Ticket(id, ticket.revision() + 1));
        }
        return OK;
    }

    @GetMapping("/people")
    List<Accounts.Person> people() throws SQLException {
        return accounts.people();
    }
}
