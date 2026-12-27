CREATE INDEX IF NOT EXISTS community_by_name ON address_community(name_key);
--
CREATE INDEX IF NOT EXISTS house_by_community ON house_index(community_id, deleted);
--
CREATE INDEX IF NOT EXISTS house_unlinked ON house_index(district, community)
WHERE community_id IS NULL;
