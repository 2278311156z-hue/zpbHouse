package io.zpb.house.service;

import io.zpb.house.dao.Mappers;
import io.zpb.house.dao.mapper.HousePageMapper;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.Actor;
import io.zpb.house.model.HouseFilter;
import io.zpb.house.model.HouseForm;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 计数、主键和档案必须来自同一读事务，防止翻页期间发生增删导致结果错位。 */
@Service
public record HousePageService(HouseService store) {
    public record Page(
            List<HouseService.View> items,
            long total,
            Map<String, Long> counts,
            int page,
            String revision,
            String nextCode) {}

    public record Options(
            List<String> districts, List<String> communities, List<String> orientations, List<String> decorations) {}

    public record Revision(String revision) {}

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String START_ID = UUID.randomUUID().toString();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static String revision(Connection c) throws SQLException {
        Long value = Mappers.call(c, HousePageMapper.class, HousePageMapper::revision);
        if (value == null) throw new SQLException("缺少房源修订标识");
        return START_ID + "-" + LocalDate.now(ZONE) + "-" + value;
    }

    public Revision currentRevision() throws SQLException {
        return store.tx(false, c -> new Revision(revision(c)));
    }

    public Options options(boolean deleted) throws SQLException {
        if (deleted) Actor.requireAdmin();
        return store.tx(
                false,
                c -> Mappers.call(
                        c,
                        HousePageMapper.class,
                        m -> new Options(
                                m.choices(deleted, "district"), m.choices(deleted, "community"),
                                m.choices(deleted, "orientation"), m.choices(deleted, "decoration"))));
    }

    public Page page(Map<String, String> params) throws SQLException {
        HouseFilter filter = HouseFilter.parse(params);
        if (filter.deleted()) Actor.requireAdmin();
        return store.tx(false, c -> readPage(c, filter));
    }

    /** 复用分页筛选，在同一读快照内分批取出档案。 */
    public List<HouseForm> export(HouseFilter filter) throws SQLException {
        return store.tx(
                false,
                c -> Mappers.call(c, HousePageMapper.class, mapper -> {
                    var rows = new ArrayList<HouseForm>();
                    int chars = 0;
                    int batchSize = 256;
                    while (true) {
                        var batch = mapper.exportBatch(filter, rows.size(), batchSize);
                        for (String json : batch) {
                            chars += json.length();
                            if (rows.size() >= 20_000 || chars > 24_000_000)
                                throw new ApiError(413, "结果过多，请按区县或小区筛选后分批导出");
                            rows.add(JSON.readValue(json, HouseForm.class));
                        }
                        if (batch.size() < batchSize) break;
                    }
                    if (rows.isEmpty()) throw new ApiError(400, "当前筛选没有可导出的房源");
                    return rows;
                }));
    }

    private Page readPage(Connection c, HouseFilter filter) throws SQLException {
        var counts = new LinkedHashMap<String, Long>();
        HouseFilter.STATES.forEach(state -> counts.put(state, 0L));
        var groups = Mappers.call(c, HousePageMapper.class, m -> m.statusCounts(filter));
        groups.forEach(row -> counts.put(row.status(), row.total()));
        long total = filter.status().isEmpty()
                ? counts.values().stream().mapToLong(Long::longValue).sum()
                : counts.get(filter.status());
        long lastPage = Math.max(1, (total + filter.size() - 1) / filter.size());
        int number = (int) Math.min(filter.requested(), lastPage);
        long offset = (number - 1L) * filter.size();
        List<Long> ids = total == 0 ? List.of() : Mappers.call(c, HousePageMapper.class, m -> m.ids(filter, offset));
        // 编号仅供预览，最终值由保存时生成。
        Long lastId = Mappers.call(c, HousePageMapper.class, HousePageMapper::lastId);
        String nextCode = HouseService.code(lastId == null ? 1 : lastId + 1);
        return new Page(store.pageItems(c, ids, filter.deleted()), total, counts, number, revision(c), nextCode);
    }
}
