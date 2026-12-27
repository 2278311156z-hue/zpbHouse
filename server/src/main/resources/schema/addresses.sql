CREATE TABLE IF NOT EXISTS address_district (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL,
    name_key TEXT NOT NULL UNIQUE,
    builtin INTEGER NOT NULL DEFAULT 0
);
--
CREATE TABLE IF NOT EXISTS address_community (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    district_id INTEGER NOT NULL REFERENCES address_district(id),
    name TEXT NOT NULL,
    name_key TEXT NOT NULL,
    builtin INTEGER NOT NULL DEFAULT 0,
    version INTEGER NOT NULL DEFAULT 1,
    UNIQUE(district_id, name_key)
);
--
CREATE TABLE IF NOT EXISTS address_default (
    user_id INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    district_id INTEGER NOT NULL REFERENCES address_district(id) ON DELETE CASCADE
);
--
CREATE TABLE IF NOT EXISTS address_seed (
    district_key TEXT NOT NULL,
    community_key TEXT NOT NULL,
    PRIMARY KEY(district_key, community_key)
) WITHOUT ROWID;
--
CREATE TABLE IF NOT EXISTS address_source (
    id INTEGER PRIMARY KEY CHECK(id=1),
    checksum INTEGER NOT NULL
);
