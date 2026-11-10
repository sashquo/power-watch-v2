ALTER TABLE schedule_meta ADD COLUMN revision TEXT;
ALTER TABLE schedule_revisions RENAME TO old_schedule_revisions;
CREATE TABLE schedule_revisions (id TEXT PRIMARY KEY, content_hash TEXT NOT NULL, fetched_at TEXT NOT NULL,
  source TEXT NOT NULL, days_json TEXT NOT NULL, slots_json TEXT NOT NULL);
INSERT INTO schedule_revisions(id,content_hash,fetched_at,source,days_json,slots_json)
  SELECT content_hash,content_hash,fetched_at,source,days_json,slots_json FROM old_schedule_revisions;
DROP TABLE old_schedule_revisions;
UPDATE schedule_meta SET revision=content_hash WHERE revision IS NULL;
CREATE INDEX idx_revisions_fetched ON schedule_revisions(fetched_at,id);
