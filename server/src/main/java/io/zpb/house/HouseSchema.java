package io.zpb.house;

import java.sql.Connection;
import java.sql.SQLException;
import tools.jackson.databind.json.JsonMapper;

/** 按依赖顺序初始化房源主表、附表、检索索引及租约。 */
final class HouseSchema {
    private HouseSchema() {}

    static void install(Connection conn, JsonMapper json) throws SQLException {
        try (var schema = conn.createStatement()) {
            schema.execute(
                    """
                CREATE TABLE IF NOT EXISTS houses(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    address_key TEXT NOT NULL UNIQUE,
                    payload TEXT NOT NULL,
                    version INTEGER NOT NULL DEFAULT 1,
                    creator_id INTEGER NOT NULL REFERENCES users(id),
                    created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1))
                )
                """);
            schema.execute(
                    """
                CREATE TABLE IF NOT EXISTS house_photos(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    house_id INTEGER NOT NULL REFERENCES houses(id),
                    storage_key TEXT NOT NULL UNIQUE,
                    category TEXT NOT NULL, position INTEGER NOT NULL,
                    cover INTEGER NOT NULL DEFAULT 0 CHECK(cover IN (0,1)),
                    uploader_id INTEGER NOT NULL REFERENCES users(id),
                    removed_at INTEGER
                )
                """);
            schema.execute("CREATE INDEX IF NOT EXISTS house_photo_order ON house_photos(house_id,position)");
            schema.execute(
                    """
                CREATE UNIQUE INDEX IF NOT EXISTS house_cover ON house_photos(house_id)
                    WHERE cover=1 AND removed_at IS NULL
                """);
            schema.execute(
                    """
                CREATE TABLE IF NOT EXISTS house_follows(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    house_id INTEGER NOT NULL REFERENCES houses(id),
                    author_id INTEGER NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL,
                    method TEXT NOT NULL, subject TEXT NOT NULL, content TEXT NOT NULL,
                    next_date TEXT NOT NULL, assignee_id INTEGER REFERENCES users(id),
                    done INTEGER NOT NULL DEFAULT 0 CHECK(done IN (0,1))
                )
                """);
            schema.execute("CREATE INDEX IF NOT EXISTS house_follow_order ON house_follows(house_id,id)");
            schema.execute(
                    """
                CREATE TABLE IF NOT EXISTS house_history(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    house_id INTEGER NOT NULL REFERENCES houses(id),
                    actor_id INTEGER NOT NULL REFERENCES users(id),
                    event TEXT NOT NULL, happened_at INTEGER NOT NULL,
                    previous_payload TEXT
                )
                """);
            HouseIndex.install(conn, json);
            LeaseBook.install(conn);
        }
    }
}
