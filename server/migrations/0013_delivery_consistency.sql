-- A mismatched snapshot aborts the whole D1 batch before any side effects.
-- Successful transactions insert no rows. Only this named constraint is retried.
CREATE TABLE ingest_guard (
  mismatch INTEGER NOT NULL CONSTRAINT ingest_snapshot_changed CHECK(mismatch=0)
);
CREATE INDEX idx_unsent_notices ON notification_log(expires_at) WHERE sent_at IS NULL AND canceled_at IS NULL;
CREATE INDEX idx_pending_plan ON notification_log(category,expires_at) WHERE canceled_at IS NULL;
CREATE INDEX idx_notice_age ON notification_log(created_at);
CREATE INDEX idx_sent_push ON push_delivery(sent_at) WHERE sent_at IS NOT NULL;
CREATE INDEX idx_push_recipient ON push_delivery(session_hash,lease_until) WHERE sent_at IS NULL;
CREATE INDEX idx_delivery_session ON push_delivery(session_hash);
CREATE INDEX idx_viewer_revoked ON viewer_sessions(revoked_at) WHERE revoked_at IS NOT NULL;
CREATE INDEX idx_viewer_expiry ON viewer_sessions(expires_at);
CREATE INDEX idx_cleanup_auth ON auth_limits(expires_at);
CREATE INDEX idx_cleanup_pair ON pairing_codes(expires_at);
CREATE INDEX idx_state_transition ON events(device_id,observed_at DESC) WHERE kind IN ('transition','startup');
CREATE TABLE provider_group_checks (
  group_id TEXT NOT NULL,
  checked_at TEXT NOT NULL,
  PRIMARY KEY(group_id,checked_at)
);
CREATE INDEX idx_group_check_expiry ON provider_group_checks(checked_at);
DELETE FROM push_delivery WHERE NOT EXISTS (SELECT 1 FROM notification_log n WHERE n.notification_key=push_delivery.notification_key);
CREATE TRIGGER remove_delivery AFTER DELETE ON notification_log
BEGIN
  DELETE FROM push_delivery WHERE notification_key=OLD.notification_key;
END;

-- A second, conflicting USB sample may arrive after a transition. Preserve
-- the original event for diagnosis, but exclude it from verified history.
CREATE TABLE grid_conflicts(event_id TEXT PRIMARY KEY);
