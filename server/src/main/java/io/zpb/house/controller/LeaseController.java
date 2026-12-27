package io.zpb.house.controller;

import io.zpb.house.facade.LeaseFacade;
import io.zpb.house.model.dto.LeaseRequests.Checkout;
import io.zpb.house.model.dto.LeaseRequests.Edit;
import io.zpb.house.model.dto.LeaseRequests.Receipt;
import io.zpb.house.model.dto.LeaseRequests.Sign;
import io.zpb.house.model.dto.LeaseRequests.VoidInput;
import io.zpb.house.model.vo.LeaseViews.Detail;
import io.zpb.house.model.vo.LeaseViews.Page;
import io.zpb.house.model.vo.LeaseViews.RentStatistics;
import io.zpb.house.model.vo.LeaseViews.Settlement;
import io.zpb.house.service.LeaseQueries;
import java.sql.SQLException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/leases")
public final class LeaseController {
    private final LeaseQueries queries;
    private final LeaseFacade leases;

    public LeaseController(LeaseFacade leases, LeaseQueries queries) {
        this.queries = queries;
        this.leases = leases;
    }

    @GetMapping
    public Page page(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "全部租约") String tab,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size)
            throws SQLException {
        return queries.page(q, tab, page, size);
    }

    @GetMapping("/rent-statistics")
    public RentStatistics rentStatistics(@RequestParam String period) throws SQLException {
        return queries.rentStatistics(period);
    }

    // 兼容升级前仍打开的月度统计窗口。
    @GetMapping(
            value = "/rent-statistics",
            params = {"month", "!period"})
    public RentStatistics monthlyRentStatistics(@RequestParam String month) throws SQLException {
        return queries.rentStatistics(month);
    }

    @GetMapping("/{id}")
    public Detail detail(@PathVariable long id) throws SQLException {
        return queries.detail(id);
    }

    @PostMapping
    public Detail sign(@RequestBody Sign form) throws SQLException {
        return leases.sign(form);
    }

    @PostMapping("/{id}/renew")
    public Detail renew(@PathVariable long id, @RequestBody Edit form) throws SQLException {
        return leases.renew(id, form);
    }

    @PutMapping("/{id}")
    public Detail edit(@PathVariable long id, @RequestBody Edit form) throws SQLException {
        return leases.edit(id, form);
    }

    @PostMapping("/{id}/payments")
    public Detail receive(@PathVariable long id, @RequestBody Receipt form) throws SQLException {
        return leases.receive(id, form);
    }

    @PostMapping("/{id}/payments/{paymentId}/void")
    public Detail cancel(@PathVariable long id, @PathVariable long paymentId, @RequestBody VoidInput form)
            throws SQLException {
        return leases.cancel(id, paymentId, form);
    }

    @GetMapping("/{id}/settlement")
    public Settlement preview(@PathVariable long id, @RequestParam String date) throws SQLException {
        return leases.preview(id, date);
    }

    @PostMapping("/{id}/end")
    public Detail checkout(@PathVariable long id, @RequestBody Checkout form) throws SQLException {
        return leases.checkout(id, form);
    }
}
