package io.zpb.house.controller;

import io.zpb.house.service.BackupService;
import io.zpb.house.service.BackupService.State;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/backups")
public final class BackupController {
    private final BackupService backups;

    public BackupController(BackupService backups) {
        this.backups = backups;
    }

    @GetMapping
    public State state() throws IOException {
        return backups.state();
    }

    @PostMapping
    public State create() throws IOException {
        return backups.create();
    }

    @PostMapping("/mirror")
    public State mirror(HttpServletRequest req) throws IOException {
        return backups.mirror(req.getRemoteAddr());
    }

    /** ZIP 单独流式上传，不调整图片和 Excel 的 multipart 限制。 */
    @PostMapping(
            value = "/import",
            consumes = {"application/zip", "application/octet-stream"})
    public State importZip(HttpServletRequest req) throws IOException {
        return backups.importZip(req.getRemoteAddr(), req.getInputStream(), req.getContentLengthLong());
    }

    @GetMapping("/{id}/download.zip")
    public void exportZip(@PathVariable String id, HttpServletRequest req, HttpServletResponse res) throws IOException {
        res.setContentType("application/zip");
        res.setHeader("Content-Disposition", "attachment; filename=qiju-backup.zip");
        backups.exportZip(id, req.getRemoteAddr(), res.getOutputStream());
    }

    @PostMapping("/{id}/restore")
    public State restore(@PathVariable String id, HttpServletRequest req) throws IOException {
        return backups.restore(id, req.getRemoteAddr());
    }

    @DeleteMapping("/pending")
    public State cancel(HttpServletRequest req) throws IOException {
        return backups.cancel(req.getRemoteAddr());
    }
}
