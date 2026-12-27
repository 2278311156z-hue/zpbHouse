package io.zpb.house.controller;

import io.zpb.house.service.HouseHistory;
import java.sql.SQLException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public record HouseHistoryController(HouseHistory history) {
    @GetMapping("/api/houses/{id}/history")
    public HouseHistory.Page page(@PathVariable long id, @RequestParam(defaultValue = "0") long before)
            throws SQLException {
        return history.history(id, before);
    }
}
