package io.zpb.house.dao.mapper;

import io.zpb.house.dao.entity.LeasePageFilter;
import io.zpb.house.dao.entity.LeaseRow;
import io.zpb.house.dao.entity.LeaseTotals;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 列表按轻量索引筛选，仅对当前页取合同、房源及实收明细。 */
public interface LeasePageMapper {
    record Snapshot(long id, long version, String firstUnpaid, boolean missingDeposit, boolean credit) {}

    LeaseTotals totals(@Param("filter") LeasePageFilter filter);

    List<LeaseRow> page(
            @Param("filter") LeasePageFilter filter,
            @Param("tab") String tab,
            @Param("limit") int limit,
            @Param("offset") long offset);

    List<LeaseRow> missing(long afterId);

    void index(@Param("rows") List<Snapshot> rows);
}
