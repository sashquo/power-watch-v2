ALTER TABLE viewer_sessions ADD COLUMN schedule_group TEXT;
CREATE TABLE provider_cache(singleton INTEGER PRIMARY KEY CHECK(singleton=1), payload TEXT NOT NULL, fetched_at TEXT NOT NULL, last_error TEXT);
CREATE TABLE group_revisions(id TEXT PRIMARY KEY, group_id TEXT NOT NULL, content_hash TEXT NOT NULL, fetched_at TEXT NOT NULL, source TEXT NOT NULL, days_json TEXT NOT NULL, slots_json TEXT NOT NULL);
CREATE INDEX idx_group_revisions ON group_revisions(group_id,fetched_at);
