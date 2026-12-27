CREATE INDEX IF NOT EXISTS history_by_house ON house_history(house_id,id);
--
CREATE TABLE IF NOT EXISTS house_index (
    id INTEGER PRIMARY KEY REFERENCES houses(id) ON DELETE CASCADE,
    deleted INTEGER NOT NULL, updated_at INTEGER NOT NULL, creator_id INTEGER NOT NULL,
    status TEXT NOT NULL, district TEXT NOT NULL, community TEXT NOT NULL,
    orientation TEXT NOT NULL, decoration TEXT NOT NULL,
    bedrooms INTEGER NOT NULL, area REAL NOT NULL, rent REAL NOT NULL,
    follow_at INTEGER NOT NULL, keywords TEXT NOT NULL
);
--
CREATE INDEX IF NOT EXISTS house_latest_note
ON house_follows(house_id,created_at DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS house_task_assignee
ON house_follows(assignee_id,done,next_date,id,house_id) WHERE next_date<>'';
--
CREATE INDEX IF NOT EXISTS house_active_photos
ON house_photos(house_id,cover DESC,position,id) WHERE removed_at IS NULL;
--
CREATE TRIGGER IF NOT EXISTS house_reindex AFTER UPDATE OF payload ON houses BEGIN
    DELETE FROM house_index WHERE id=NEW.id;
END;
--
CREATE TRIGGER IF NOT EXISTS house_touch AFTER UPDATE OF deleted,updated_at ON houses BEGIN
    UPDATE house_index SET deleted=NEW.deleted,updated_at=NEW.updated_at WHERE id=NEW.id;
END;
--
CREATE TRIGGER IF NOT EXISTS house_note_time AFTER INSERT ON house_follows BEGIN
    UPDATE house_index SET follow_at=max(follow_at,NEW.created_at) WHERE id=NEW.house_id;
END;
--
CREATE TABLE IF NOT EXISTS house_revision (
    id INTEGER PRIMARY KEY CHECK(id=1), value INTEGER NOT NULL
);
--
INSERT OR IGNORE INTO house_revision VALUES(1,1);
--
CREATE TRIGGER IF NOT EXISTS rev_INSERT_ON_house_history AFTER INSERT ON house_history
BEGIN UPDATE house_revision SET value=value+1 WHERE id=1; END;
--
CREATE TRIGGER IF NOT EXISTS rev_INSERT_ON_users AFTER INSERT ON users
BEGIN UPDATE house_revision SET value=value+1 WHERE id=1; END;
--
CREATE TRIGGER IF NOT EXISTS rev_UPDATE_ON_users AFTER UPDATE ON users
BEGIN UPDATE house_revision SET value=value+1 WHERE id=1; END;
