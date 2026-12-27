package io.zpb.house;

import io.zpb.house.LeaseBook.Bill;
import io.zpb.house.LeaseBook.Lease;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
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
final class LeaseApi {
    private final LeaseQueries queries;
    private final LeaseService leases;

    LeaseApi(HouseStore store) {
        queries = new LeaseQueries(store);
        leases = new LeaseService(store);
    }

    record Sign(
            long houseId,
            long houseVersion,
            String tenant,
            String phone,
            String start,
            String end,
            BigDecimal rent,
            BigDecimal deposit,
            int cycle,
            String notes) {}

    record Edit(
            long version,
            String tenant,
            String phone,
            String start,
            String end,
            BigDecimal rent,
            BigDecimal deposit,
            int cycle,
            String notes) {}

    record Receipt(long version, String kind, BigDecimal amount, String paidOn, String note) {}

    record Checkout(long version, String date, String note) {}

    record VoidInput(long version, String reason) {}

    record Entry(
            long id,
            String category,
            long delta,
            String paidOn,
            String note,
            String operator,
            long createdAt,
            String voidedBy,
            long voidedAt,
            String reason) {}

    record Detail(Lease lease, List<Bill> bills, List<Entry> payments, String today) {}

    record Settlement(long version, long total, long rentalDifference, long held) {}

    record Page(List<Lease> items, int page, Map<String, Integer> counts, String today) {}

    @GetMapping
    Page page(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "全部租约") String tab,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size)
            throws SQLException {
        return queries.page(q, tab, page, size);
    }

    @GetMapping("/{id}")
    Detail detail(@PathVariable long id) throws SQLException {
        return queries.detail(id);
    }

    @PostMapping
    Detail sign(@RequestBody Sign form) throws SQLException {
        return leases.sign(form);
    }

    @PostMapping("/{id}/renew")
    Detail renew(@PathVariable long id, @RequestBody Edit form) throws SQLException {
        return leases.renew(id, form);
    }

    @PutMapping("/{id}")
    Detail edit(@PathVariable long id, @RequestBody Edit form) throws SQLException {
        return leases.edit(id, form);
    }

    @PostMapping("/{id}/payments")
    Detail receive(@PathVariable long id, @RequestBody Receipt form) throws SQLException {
        return leases.receive(id, form);
    }

    @PostMapping("/{id}/payments/{paymentId}/void")
    Detail cancel(@PathVariable long id, @PathVariable long paymentId, @RequestBody VoidInput form)
            throws SQLException {
        return leases.cancel(id, paymentId, form);
    }

    @GetMapping("/{id}/settlement")
    Settlement preview(@PathVariable long id, @RequestParam String date) throws SQLException {
        return leases.preview(id, date);
    }

    @PostMapping("/{id}/end")
    Detail checkout(@PathVariable long id, @RequestBody Checkout form) throws SQLException {
        return leases.checkout(id, form);
    }
}
