package io.zpb.house.service;

import io.zpb.house.dao.SchemaScripts;
import java.sql.Connection;
import java.sql.SQLException;
import tools.jackson.databind.json.JsonMapper;

/** 按依赖顺序初始化房源主表、附表、检索索引及租约。 */
public final class HouseSchema {
    private HouseSchema() {}

    public static void install(Connection conn, JsonMapper json) throws SQLException {
        SchemaScripts.run(conn, "houses.sql");
        HouseIndex.install(conn, json);
        LeaseService.install(conn);
    }
}
