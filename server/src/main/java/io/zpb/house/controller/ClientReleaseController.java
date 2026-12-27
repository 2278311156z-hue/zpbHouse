package io.zpb.house.controller;

import io.zpb.house.service.ClientDevices;
import io.zpb.house.service.ClientReleaseService;
import io.zpb.house.service.ClientReleaseService.Change;
import io.zpb.house.service.ClientReleaseService.Overview;
import io.zpb.house.service.ClientReleaseService.PilotAction;
import io.zpb.house.service.ClientReleaseService.Policy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
public final class ClientReleaseController {
    private static final String DEVICE = "client.pilotDevice";
    private static final String PILOT_HEADER = "X-Qiju-Pilot";
    private final ClientReleaseService releases;

    public ClientReleaseController(ClientReleaseService releases) {
        this.releases = releases;
    }

    @GetMapping(value = "/client", produces = "text/html;charset=UTF-8")
    public String page() throws IOException {
        var release = releases.downloadInfo();
        return new ClassPathResource("client.html")
                .getContentAsString(StandardCharsets.UTF_8)
                .replace("{{build}}", Long.toString(release.build()))
                .replace("{{sha256}}", release.digest());
    }

    @GetMapping(value = "/client/download.zip", produces = "application/zip")
    public ResponseEntity<byte[]> download() {
        var name = ContentDisposition.attachment()
                .filename("栖居房屋管理系统.zip", StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header("Content-Disposition", name.toString())
                .body(releases.download());
    }

    @GetMapping(value = "/client/HouseClient.zip", produces = "application/zip")
    public ResponseEntity<byte[]> update(HttpServletRequest request) {
        var session = request.getSession(false);
        String device = session != null && "1".equals(request.getHeader(PILOT_HEADER))
                ? (String) session.getAttribute(DEVICE)
                : null;
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"HouseClient.zip\"")
                .header("Cache-Control", "private, no-store")
                .body(releases.update(device));
    }

    @PostMapping(value = "/api/client-release", consumes = "multipart/form-data")
    public long publish(
            HttpServletRequest request,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "force", defaultValue = "false") boolean force)
            throws IOException {
        long size = file.isEmpty() ? 0 : file.getSize();
        return releases.publish(request.getRemoteAddr(), size, file::transferTo, force);
    }

    @PostMapping(value = "/api/client-release/pilot", consumes = "multipart/form-data")
    public long pilot(
            HttpServletRequest request,
            @RequestParam("file") MultipartFile file,
            @RequestParam("force") boolean force,
            @RequestParam("targets") List<String> targets)
            throws IOException {
        return releases.publishPilot(request.getRemoteAddr(), file.getSize(), file::transferTo, force, targets);
    }

    @PostMapping(value = "/api/client-release/pilot/promote", consumes = "application/json")
    public Policy promote(HttpServletRequest request, @RequestBody PilotAction action) throws IOException {
        return releases.promote(request.getRemoteAddr(), action);
    }

    @PostMapping(value = "/api/client-release/pilot/cancel", consumes = "application/json")
    public Policy cancelPilot(HttpServletRequest request, @RequestBody PilotAction action) throws IOException {
        return releases.cancelPilot(request.getRemoteAddr(), action);
    }

    @PostMapping(value = "/api/client-release/mode", consumes = "application/json")
    public Policy mode(HttpServletRequest request, @RequestBody Change change) throws IOException {
        return releases.mode(request.getRemoteAddr(), change);
    }

    @PostMapping(value = "/api/client-release/heartbeat", consumes = "application/json")
    public Policy heartbeat(HttpServletRequest request, @RequestBody ClientDevices.Report report) {
        boolean capable =
                report != null && "1".equals(request.getHeader(PILOT_HEADER)) && !Boolean.TRUE.equals(report.legacy());
        var policy = releases.heartbeat(request.getRemoteAddr(), report, capable);
        // 仅将客户端专用心跳会话用于下载路由，不从 IP、登录用户或查询字符串推测电脑。
        request.getSession().setAttribute(DEVICE, capable ? report.id() : null);
        return policy;
    }

    @GetMapping("/api/client-release/devices")
    public Overview devices() {
        return releases.devices();
    }
}
