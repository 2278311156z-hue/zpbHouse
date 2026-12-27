package io.zpb.house.controller;

import io.zpb.house.model.vo.FollowTasks;
import io.zpb.house.model.vo.HouseViews;
import io.zpb.house.service.HousePageService;
import java.sql.SQLException;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/houses")
public final class HousePageController {
    private final HousePageService pages;

    public HousePageController(HousePageService pages) {
        this.pages = pages;
    }

    @GetMapping("/revision")
    public HouseViews.Revision currentRevision() throws SQLException {
        return pages.currentRevision();
    }

    @GetMapping("/tasks")
    public FollowTasks tasks(
            @RequestParam(defaultValue = "pending") String status,
            @RequestParam(defaultValue = "true") boolean mine,
            @RequestParam(defaultValue = "1") int page)
            throws SQLException {
        return pages.tasks(status, mine, page);
    }

    @GetMapping("/options")
    public HouseViews.Options options(@RequestParam(defaultValue = "false") boolean deleted) throws SQLException {
        return pages.options(deleted);
    }

    @GetMapping("/page")
    public HouseViews.Page page(@RequestParam Map<String, String> params) throws SQLException {
        return pages.page(params);
    }
}
