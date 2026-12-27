package io.zpb.house.security;

import io.zpb.house.service.BackupService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 等待重启期间防止其他人继续写入随后会回退的数据。允许登录和撤销恢复。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 11)
public final class BackupWriteGate extends OncePerRequestFilter {
    private static final Set<String> ALLOWED =
            Set.of("POST /api/login", "POST /api/logout", "POST /api/license/activate", "DELETE /api/backups/pending");
    private final BackupService backups;

    public BackupWriteGate(BackupService backups) {
        this.backups = backups;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!"GET".equals(req.getMethod())
                && !"HEAD".equals(req.getMethod())
                && !ALLOWED.contains(req.getMethod() + " " + req.getRequestURI())
                && backups.pending()) {
            res.setStatus(409);
            res.setContentType("application/json;charset=UTF-8");
            res.getWriter()
                    .write(
                            """
                    {"code":"RESTORE_PENDING","message":"服务端等待恢复备份，暂时只读。请联系管理员重启服务或撤销恢复。"}
                    """);
            return;
        }
        chain.doFilter(req, res);
    }
}
