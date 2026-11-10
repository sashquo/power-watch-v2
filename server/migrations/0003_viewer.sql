CREATE INDEX IF NOT EXISTS idx_events_device_observed ON events(device_id,observed_at,event_id);
CREATE TABLE pairing_codes (code_hash TEXT PRIMARY KEY, expires_at TEXT NOT NULL, used_at TEXT);
CREATE TABLE viewer_sessions (session_hash TEXT PRIMARY KEY, installation_id TEXT NOT NULL, created_at TEXT NOT NULL,
  expires_at TEXT NOT NULL, revoked_at TEXT, push_token TEXT, preferences TEXT NOT NULL DEFAULT '{}');
CREATE INDEX idx_viewer_installation ON viewer_sessions(installation_id);
CREATE TABLE auth_limits (bucket TEXT PRIMARY KEY, count INTEGER NOT NULL, expires_at TEXT NOT NULL);
CREATE TABLE schedule_revisions (content_hash TEXT PRIMARY KEY, fetched_at TEXT NOT NULL, source TEXT NOT NULL,
  days_json TEXT NOT NULL, slots_json TEXT NOT NULL);
CREATE TABLE push_delivery (notification_key TEXT NOT NULL, session_hash TEXT NOT NULL, sent_at TEXT,
  attempts INTEGER NOT NULL DEFAULT 0, next_attempt_at TEXT NOT NULL, lease_until TEXT, last_error TEXT,
  PRIMARY KEY(notification_key,session_hash));
ALTER TABLE notification_log ADD COLUMN category TEXT NOT NULL DEFAULT 'power';
ALTER TABLE notification_log ADD COLUMN revision TEXT;
ALTER TABLE notification_log ADD COLUMN expires_at TEXT;
ALTER TABLE notification_log ADD COLUMN canceled_at TEXT;
