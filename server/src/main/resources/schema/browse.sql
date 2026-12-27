CREATE INDEX IF NOT EXISTS browse_updated_at ON house_index(deleted,updated_at DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_rent ON house_index(deleted,rent DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_area ON house_index(deleted,area DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_follow_at ON house_index(deleted,follow_at DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_district ON house_index(deleted,district DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_community ON house_index(deleted,community DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_orientation ON house_index(deleted,orientation DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_decoration ON house_index(deleted,decoration DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_creator_id ON house_index(deleted,creator_id DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_bedrooms ON house_index(deleted,bedrooms DESC,id DESC);
--
CREATE INDEX IF NOT EXISTS browse_status ON house_index(deleted,status,updated_at DESC,id DESC);
