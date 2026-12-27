package io.zpb.house.service;

import io.zpb.house.dao.HouseQueryRepository;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseFilter;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.vo.HouseViews;
import io.zpb.house.model.vo.HouseViews.Options;
import io.zpb.house.model.vo.HouseViews.Page;
import io.zpb.house.model.vo.HouseViews.Revision;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 计数、主键和档案必须来自同一读事务，防止翻页期间发生增删导致结果错位。 */
@Service
public record HousePageService(BusinessTransactions transactions, HouseQueryRepository queries) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String START_ID = UUID.randomUUID().toString();

    static String revision(Connection c, LocalDate day) throws SQLException {
        Long value = HouseQueryRepository.revision(c);
        if (value == null) throw new SQLException("缺少房源修订标识");
        return START_ID + "-" + day + "-" + value;
    }

    public Revision currentRevision() throws SQLException {
        return transactions.read(c -> new Revision(revision(c, LeaseService.today())));
    }

    public Options options(boolean deleted) throws SQLException {
        if (deleted) Actor.requireAdmin();
        return transactions.read(c -> queries.options(c, deleted));
    }

    public Page page(Map<String, String> params) throws SQLException {
        HouseFilter filter = HouseFilter.parse(params);
        if (filter.deleted()) Actor.requireAdmin();
        return transactions.read(c -> readPage(c, filter));
    }

    /** 复用分页筛选，在同一读快照内分批取出档案。 */
    public List<HouseForm> export(HouseFilter filter) throws SQLException {
        return transactions.read(c -> {
            var rows = new ArrayList<HouseForm>();
            int chars = 0;
            int batchSize = 256;
            while (true) {
                var batch = queries.exportBatch(c, filter, rows.size(), batchSize);
                for (String json : batch) {
                    chars += json.length();
                    if (rows.size() >= 20_000 || chars > 24_000_000) throw new ApiError(413, "结果过多，请按区县或小区筛选后分批导出");
                    rows.add(JSON.readValue(json, HouseForm.class));
                }
                if (batch.size() < batchSize) break;
            }
            if (rows.isEmpty()) throw new ApiError(400, "当前筛选没有可导出的房源");
            return rows;
        });
    }

    private Page readPage(Connection c, HouseFilter filter) throws SQLException {
        var day = LeaseService.today();
        var counts = new LinkedHashMap<String, Long>();
        HouseFilter.STATES.forEach(state -> counts.put(state, 0L));
        var groups = queries.counts(c, filter);
        groups.forEach(row -> counts.put(row.status(), row.total()));
        long total = filter.status().isEmpty()
                ? counts.values().stream().mapToLong(Long::longValue).sum()
                : counts.get(filter.status());
        long lastPage = Math.max(1, (total + filter.size() - 1) / filter.size());
        int number = (int) Math.min(filter.requested(), lastPage);
        long offset = (number - 1L) * filter.size();
        List<Long> ids = total == 0 ? List.of() : queries.pageIds(c, filter, offset);
        // 编号仅供预览，最终值由保存时生成。
        Long lastId = queries.lastId(c);
        String nextCode = HouseViews.code(lastId == null ? 1 : lastId + 1);
        return new Page(queries.pageItems(c, ids, filter.deleted()), total, counts, number, revision(c, day), nextCode);
    }
}
