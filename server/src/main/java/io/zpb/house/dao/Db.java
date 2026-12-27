package io.zpb.house.dao;

import io.zpb.house.Application;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 只有服务端进程读写数据库，调用者用 try-with-resources 关闭独立连接。 */
@Component
public final class Db {
    private final Path dir;
    private final String url;
    public final String restoreResult;

    public Db(@Value("${house.dir:}") String location) throws IOException, SQLException {
        Path data = location.isBlank()
                ? Path.of(System.getProperty("user.home"), ".zpb", Application.DEMO ? "house-demo" : "house")
                : Path.of(location);
        dir = Files.createDirectories(data.toAbsolutePath().normalize());
        var edition = dir.resolve("edition.txt");
        String expected = Application.DEMO ? "demo" : "prod";
        if (!Files.exists(edition)) Files.writeString(edition, expected, java.nio.file.StandardOpenOption.CREATE_NEW);
        if (!Files.readString(edition).trim().equals(expected)) {
            throw new IllegalStateException("演示版和正式版不能共用房管数据目录");
        }
        url = "jdbc:sqlite:" + dir.resolve("house.db");
        restoreResult = new BackupFiles(this).restore();
        try (var conn = open()) {
            // journal_mode 会返回结果集，建表前须先关闭该语句，避免阻塞 SQLite 自动提交。
            try (var sql = conn.createStatement()) {
                sql.execute("PRAGMA journal_mode=WAL");
            }
            SchemaScripts.run(conn, "users.sql");
        }
    }

    public Path dir() {
        return dir;
    }

    public Connection open() throws SQLException {
        var conn = DriverManager.getConnection(url);
        try (var sql = conn.createStatement()) {
            sql.execute("PRAGMA foreign_keys=ON");
            sql.execute("PRAGMA busy_timeout=5000");
            return conn;
        } catch (SQLException e) {
            conn.close();
            throw e;
        }
    }
}
