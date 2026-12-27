package io.zpb.house.model.vo;

import io.zpb.house.model.LeaseModels.Bill;
import io.zpb.house.model.LeaseModels.Lease;
import java.util.List;
import java.util.Map;

public final class LeaseViews {
    private LeaseViews() {}

    public record Entry(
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

    public record Detail(Lease lease, List<Bill> bills, List<Entry> payments, String today) {}

    /** 所有金额以分计。账单按应收日归属，现金按实际收付日归属。 */
    public record RentStatistics(
            String period,
            String today,
            List<String> years,
            int billCount,
            int unpaidCount,
            long billed,
            long paid,
            long overdue,
            long collected,
            long refunded,
            String revision) {
        public String getMonth() {
            return period.length() == 7 ? period : "";
        }
    }

    public record Settlement(long version, long total, long rentalDifference, long held) {}

    public record Page(List<Lease> items, int page, Map<String, Integer> counts, String today, String revision) {}
}
