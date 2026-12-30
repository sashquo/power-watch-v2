-- One expiring foreground request and the current USB reading only.
-- Kept apart from history, sensor events, settings, notifications and credentials.
CREATE TABLE IF NOT EXISTS ecoflow_live (
  singleton INTEGER PRIMARY KEY CHECK(singleton=1),
  requested_until INTEGER NOT NULL DEFAULT 0,
  observed_at TEXT,
  reading TEXT CHECK(reading IS NULL OR (length(reading)<=2048 AND json_valid(reading)))
);
INSERT OR IGNORE INTO ecoflow_live(singleton) VALUES(1);
