ALTER TABLE notification_log ADD COLUMN context_json TEXT;
CREATE INDEX idx_pending_push ON push_delivery(next_attempt_at) WHERE sent_at IS NULL;
CREATE INDEX idx_sensor_transition ON events(device_id,kind,state,observed_at);
CREATE TABLE provider_refresh_lock(singleton INTEGER PRIMARY KEY CHECK(singleton=1),last_attempt_at TEXT NOT NULL);
