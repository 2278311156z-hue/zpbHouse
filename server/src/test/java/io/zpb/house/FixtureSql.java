package io.zpb.house;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** 测试直接构造旧版、异常和并发数据，不经业务入口。 */
final class FixtureSql {
    private FixtureSql() {}

    static PreparedStatement sql(Connection c, String query, Object... args) throws SQLException {
        var stmt = c.prepareStatement(query);
        try {
            for (int i = 0; i < args.length; i++) stmt.setObject(i + 1, args[i]);
            return stmt;
        } catch (SQLException ex) {
            stmt.close();
            throw ex;
        }
    }

    static int update(Connection c, String query, Object... args) throws SQLException {
        try (var stmt = sql(c, query, args)) {
            return stmt.executeUpdate();
        }
    }
}
