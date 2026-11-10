CREATE TABLE IF NOT EXISTS events (
  event_id TEXT PRIMARY KEY,
  device_id TEXT NOT NULL,
  kind TEXT NOT NULL CHECK (kind IN ('startup','heartbeat','transition')),
  state TEXT NOT NULL CHECK (state IN ('POWER_ON','POWER_OFF')),
  observed_at TEXT NOT NULL,
  received_at TEXT NOT NULL,
  battery_percent INTEGER,
  plugged INTEGER
);
CREATE INDEX IF NOT EXISTS idx_events_observed ON events(observed_at DESC);

CREATE TABLE IF NOT EXISTS device_state (
  device_id TEXT PRIMARY KEY,
  last_known_state TEXT NOT NULL,
  last_observed_at TEXT NOT NULL,
  last_received_at TEXT NOT NULL,
  stale_notified INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS schedule_slots (
  id TEXT PRIMARY KEY,
  date_local TEXT NOT NULL,
  start_minute INTEGER NOT NULL,
  end_minute INTEGER NOT NULL,
  start_utc TEXT NOT NULL,
  end_utc TEXT NOT NULL,
  status TEXT NOT NULL,
  source TEXT NOT NULL DEFAULT 'YASNO'
);
CREATE INDEX IF NOT EXISTS idx_schedule_start ON schedule_slots(start_utc);

CREATE TABLE IF NOT EXISTS schedule_meta (
  singleton INTEGER PRIMARY KEY CHECK(singleton = 1),
  content_hash TEXT NOT NULL,
  fetched_at TEXT NOT NULL,
  source_updated_at TEXT,
  group_id TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS notification_log (
  notification_key TEXT PRIMARY KEY,
  text TEXT NOT NULL,
  created_at TEXT NOT NULL,
  sent_at TEXT
);
