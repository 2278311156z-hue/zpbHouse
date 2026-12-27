package io.zpb.house.security;

import io.zpb.house.exception.ApiError;
import io.zpb.house.model.AccountModels;
import io.zpb.house.model.Actor;
import io.zpb.house.network.Lan;
import io.zpb.house.network.LanMonitor;
import io.zpb.house.service.AccountService;
import io.zpb.license.LicenseClient;
import io.zpb.license.LicenseException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** HTTP 入口统一处理内网来源、会话、授权及 CSRF，默认所有未列举的业务路径都受保护。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public final class AccessGate extends OncePerRequestFilter {
    private static final Set<String> PUBLIC = Set.of(
            "GET /api/session",
            "POST /api/login",
            "POST /api/logout",
            "POST /api/setup",
            "POST /api/client-release/heartbeat");
    private static final Set<String> LICENSE =
            Set.of("GET /api/license/status", "GET /api/license/info", "POST /api/license/activate");
    private static final SecureRandom RANDOM = new SecureRandom();
    private final AccountService accounts;
    private final LicenseClient licenses;
    private final LanMonitor network;
    private final JsonMapper json;

    public AccessGate(AccountService accounts, LicenseClient licenses, LanMonitor network, JsonMapper json) {
        this.accounts = accounts;
        this.licenses = licenses;
        this.network = network;
        this.json = json;
    }

    public static String csrf(HttpSession session) {
        synchronized (session) {
            if (session.getAttribute("csrf") instanceof String token) return token;
            var bytes = new byte[32];
            RANDOM.nextBytes(bytes);
            var token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            session.setAttribute("csrf", token);
            return token;
        }
    }

    public static AccountModels.Ticket ticket(HttpServletRequest req) {
        if (req.getSession(false) instanceof HttpSession session
                && session.getAttribute("ticket") instanceof AccountModels.Ticket current) return current;
        throw new ApiError(401, "请重新登录");
    }

    public static void login(HttpServletRequest req, AccountModels.Ticket ticket) {
        HttpSession session = req.getSession();
        req.changeSessionId();
        session.setAttribute("ticket", ticket);
        session.removeAttribute("csrf");
    }

    private void verifyHost(HttpServletRequest req) {
        // 单次请求只取一次快照，避免混用切换前后的地址和子网掩码。
        Lan lan = network.current();
        boolean local = Lan.local(req.getRemoteAddr());
        boolean sameLan = lan.lanAvailable() && lan.allows(req.getRemoteAddr());
        String host = req.getServerName();
        if ((local && (Lan.local(host) || "localhost".equalsIgnoreCase(host) || "[::1]".equals(host)))
                || (sameLan && lan.host().equals(host) && lan.host().equals(req.getLocalAddr()))) return;
        throw new ApiError(403, "请通过房管服务器显示的内网地址访问");
    }

    private void verifyWrite(HttpServletRequest req) {
        String origin = req.getHeader("Origin");
        if (origin != null && !origin.equalsIgnoreCase(req.getScheme() + "://" + req.getHeader("Host"))) {
            throw new ApiError(403, "无法验证请求来源，请刷新后重试");
        }
        var session = req.getSession(false);
        String supplied = req.getHeader("X-CSRF-TOKEN");
        if (session == null
                || !(session.getAttribute("csrf") instanceof String expected)
                || supplied == null
                || !MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiError(403, "CSRF_INVALID", "页面已过期，请刷新后重试");
        }
    }

    private void verify(HttpServletRequest req) throws SQLException {
        verifyHost(req);
        String path = req.getRequestURI();
        String action = req.getMethod() + " " + path;
        boolean safe = "GET".equals(req.getMethod()) || "HEAD".equals(req.getMethod());
        if (safe
                && (path.equals("/client")
                        || path.equals("/client/HouseClient.zip")
                        || path.equals("/client/download.zip")
                        || path.equals("/")
                        || path.equals("/index.html")
                        || path.equals("/favicon.ico")
                        || path.equals("/favicon.svg")
                        || path.matches("/assets/[A-Za-z0-9_-][A-Za-z0-9._-]*"))) return;
        if ("POST /api/setup".equals(action) && !Lan.local(req.getRemoteAddr())) {
            throw new ApiError(403, "请在服务器本机完成首次设置");
        }
        if (!safe) verifyWrite(req);
        if (action.equals("POST /api/client-release/heartbeat") && req.getContentLengthLong() > 2048)
            throw new ApiError(413, "客户端状态过长");
        Actor actor = null;
        HttpSession session = req.getSession(false);
        if (session != null && session.getAttribute("ticket") instanceof AccountModels.Ticket t) {
            actor = accounts.resolve(t);
            if (actor == null) session.invalidate();
            else req.setAttribute(Actor.class.getName(), actor);
        }
        if (PUBLIC.contains(action)) return;
        if (actor == null) throw new ApiError(401, "请登录后继续");
        if (action.equals("POST /api/password")) return;
        if (LICENSE.contains(action)) {
            if (!actor.admin() && !action.equals("GET /api/license/status")) throw new ApiError(403, "请联系管理员更新授权");
            return;
        }
        licenses.requireActive();
        if (path.startsWith("/api/users") && !actor.admin()) throw new ApiError(403, "仅管理员可管理用户");
        if (path.startsWith("/api/client-release") && !actor.admin()) throw new ApiError(403, "仅管理员可管理客户端");
    }

    private void failure(HttpServletResponse res, int status, Object body) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json;charset=UTF-8");
        res.getOutputStream().write(json.writeValueAsBytes(body));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("Cache-Control", "no-store");
        res.setHeader(
                "Content-Security-Policy",
                "default-src 'self'; img-src 'self' blob: data:; "
                        + "font-src 'self' data:; style-src 'self' 'unsafe-inline'; object-src 'none'; "
                        + "frame-ancestors 'none'; form-action 'self'; base-uri 'none'");
        try {
            verify(req);
        } catch (ApiError e) {
            failure(res, e.http(), Map.of("code", e.code(), "message", e.getMessage()));
            return;
        } catch (LicenseException e) {
            failure(res, 403, Map.of("code", e.code(), "status", e.status(), "message", e.getMessage()));
            return;
        } catch (SQLException e) {
            failure(res, 503, Map.of("code", "STORAGE_ERROR", "message", "数据库暂不可用，请稍后重试"));
            return;
        } catch (IllegalStateException e) {
            failure(res, 401, Map.of("code", "UNAUTHENTICATED", "message", "会话失效，请重新登录"));
            return;
        }
        chain.doFilter(req, res);
    }
}
