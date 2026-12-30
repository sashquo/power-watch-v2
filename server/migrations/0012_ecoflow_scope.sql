-- One installation and one interpretation of the signal per model in this D1.
-- Bind on the first authenticated write after upgrade. Preserve all prior rows.
CREATE TABLE ecoflow_scopes (
  device_id TEXT PRIMARY KEY,
  fingerprint TEXT NOT NULL CHECK(length(fingerprint)=64),
  bound_at TEXT NOT NULL
);

-- Keep the cutoff across reconnects, including late official disconnects.
-- Reuse the existing column so no telemetry table needs to be rebuilt.
CREATE TRIGGER ecoflow_official_offline
 AFTER INSERT ON ecoflow_telemetry
 WHEN NEW.retained=0 AND NEW.online=0 AND NEW.source IN ('rest','mqtt')
BEGIN
 INSERT INTO ecoflow_latest(device_id,revision,relay_offline_at,fields_json)
 VALUES(NEW.device_id,0,NEW.observed_at,'{}')
 ON CONFLICT(device_id) DO UPDATE SET
   relay_offline_at=MAX(COALESCE(relay_offline_at,''),NEW.observed_at);
END;

CREATE INDEX ecoflow_events_revision ON ecoflow_events(device_id,at,revision,id);
