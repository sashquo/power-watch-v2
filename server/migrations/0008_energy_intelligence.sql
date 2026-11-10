ALTER TABLE group_revisions ADD COLUMN published_at TEXT;
ALTER TABLE group_revisions ADD COLUMN changes_indexed INTEGER NOT NULL DEFAULT 0;
CREATE INDEX idx_group_revisions_unindexed ON group_revisions(group_id,changes_indexed,fetched_at);
CREATE TABLE schedule_changes (
 id TEXT PRIMARY KEY,
 group_id TEXT NOT NULL,
 detected_at TEXT NOT NULL,
 published_at TEXT,
 source TEXT NOT NULL,
 previous_revision_id TEXT NOT NULL,
 revision_id TEXT NOT NULL,
 diff_json TEXT NOT NULL,
 legacy INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX idx_schedule_changes_group_time ON schedule_changes(group_id,detected_at DESC,id DESC);
CREATE TABLE provider_checks (
 checked_at TEXT PRIMARY KEY,
 source TEXT NOT NULL,
 published_at TEXT
);
CREATE TABLE energy_cache (
 source TEXT PRIMARY KEY,
 fetched_at TEXT,
 last_attempt_at TEXT,
 last_error TEXT,
 payload TEXT
);
