package io.zpb.house.dao;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;

/** 每段脚本只执行一条完整语句。以独占一行的双连字符分段，保留 SQLite 触发器内的分号。 */
public final class SchemaScripts {
    private SchemaScripts() {}

    public static void run(Connection connection, String name) throws SQLException {
        try (var stream = SchemaScripts.class.getResourceAsStream("/schema/" + name);
                var statement = connection.createStatement()) {
            if (stream == null) throw new SQLException("缺少数据库初始化脚本 " + name);
            var script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            for (String sql : script.split("(?m)^--\\h*$")) {
                if (!sql.isBlank()) statement.execute(sql.strip());
            }
        } catch (IOException error) {
            throw new SQLException("读取数据库初始化脚本失败 " + name, error);
        }
    }
}
