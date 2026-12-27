package io.zpb.house.service;

import io.zpb.house.dao.HouseTransactions;
import io.zpb.house.dao.Mappers;
import io.zpb.house.dao.SchemaScripts;
import io.zpb.house.dao.mapper.HouseMapper;
import io.zpb.house.model.HouseForm;
import io.zpb.house.model.SearchKey;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/** 可从原档重建的查询索引。基础档案、历史记录和原有业务表保持不变。 */
public final class HouseIndex {
    private static final Pattern PHONE_SEPARATORS = Pattern.compile("[()（）\\- ]");
    private static final Pattern BUILDING = Pattern.compile("[0-9]+[a-zA-Z]?");
    private static final Pattern UNIT = Pattern.compile("[0-9]+");

    private HouseIndex() {}

    public static void install(Connection c, JsonMapper mapper) throws SQLException {
        HouseTransactions.transaction(c, true, connection -> {
            SchemaScripts.run(connection, "house-index.sql");
            AddressService.install(connection);
            backfill(connection, mapper);
            AddressService.linkExisting(connection);
            SchemaScripts.run(connection, "browse.sql");
            return null;
        });
    }

    /** 首次升级按主键分批重建，避免把全部档案放进内存。 */
    private static void backfill(Connection c, JsonMapper json) throws SQLException {
        long last = 0;
        while (true) {
            long cursor = last;
            var batch = Mappers.call(c, HouseMapper.class, m -> m.missingIndex(cursor));
            for (var row : batch) {
                last = row.id();
                index(c, last, json.readValue(row.payload(), HouseForm.class), null);
            }
            if (batch.size() < 256) return;
        }
    }

    private static String keywords(long id, HouseForm f) {
        StringBuilder text = new StringBuilder(HouseService.code(id));
        text.append('|').append(f.district()).append(f.community()).append(f.building());
        if (BUILDING.matcher(f.building()).matches()) text.append("栋");
        text.append(f.unit());
        if (UNIT.matcher(f.unit()).matches()) text.append("单元");
        text.append(f.room()).append('|').append(String.join("", f.addressKey()));
        text.append('|').append(f.address()).append('|').append(f.tags());
        for (var owner : f.owners()) {
            text.append('|').append(owner.name()).append('|').append(owner.phone());
            text.append('|').append(PHONE_SEPARATORS.matcher(owner.phone()).replaceAll(""));
        }
        return SearchKey.normalize(text.toString());
    }

    public static void index(Connection c, long id, HouseForm f, Long communityId) throws SQLException {
        var entry = new HouseMapper.IndexEntry(
                id,
                f.status(),
                f.district(),
                f.community(),
                f.orientation(),
                f.decoration(),
                f.bedrooms(),
                f.area().doubleValue(),
                f.rent().doubleValue(),
                keywords(id, f),
                communityId);
        Mappers.call(c, HouseMapper.class, mapper -> mapper.addIndex(entry));
    }
}
