-- SQLite cannot widen existing source CHECK constraints with ALTER COLUMN.
-- Copy the telemetry parent and its raw-payload child together with foreign keys on.
-- Restore projection triggers only after the existing rows have been copied.
CREATE TABLE ecoflow_telemetry_relay (
 id TEXT PRIMARY KEY,
 device_id TEXT NOT NULL REFERENCES ecoflow_devices(device_id),
 source TEXT NOT NULL CHECK(source IN ('rest','mqtt','relay')),
 observed_at TEXT NOT NULL,
 received_at TEXT NOT NULL,
 timestamp_basis TEXT NOT NULL CHECK(timestamp_basis IN ('vendor','received','relay')),
 online INTEGER CHECK(online IN (0,1)),
 retained INTEGER NOT NULL CHECK(retained IN (0,1)),
 fields_json TEXT NOT NULL CHECK(json_valid(fields_json)),
 CHECK((source='relay') = (timestamp_basis='relay'))
);

CREATE TABLE ecoflow_raw_payloads_relay (
 id TEXT PRIMARY KEY REFERENCES ecoflow_telemetry_relay(id) ON DELETE CASCADE,
 received_at TEXT NOT NULL,
 payload_json TEXT NOT NULL CHECK(json_valid(payload_json))
);

CREATE TABLE ecoflow_latest_relay (
 device_id TEXT PRIMARY KEY REFERENCES ecoflow_devices(device_id),
 revision INTEGER NOT NULL,
 observed_at TEXT,
 received_at TEXT,
 observation_id TEXT,
 source TEXT CHECK(source IN ('rest','mqtt','relay')),
 mqtt_observed_at TEXT,
 rest_observed_at TEXT,
 relay_observed_at TEXT,
 relay_offline_at TEXT,
 online INTEGER CHECK(online IN (0,1)),
 online_observed_at TEXT,
 online_received_at TEXT,
 online_observation_id TEXT,
 fields_json TEXT NOT NULL CHECK(json_valid(fields_json)),
 fields_truncated INTEGER NOT NULL DEFAULT 0 CHECK(fields_truncated IN (0,1)),
 fields_dropped_count INTEGER NOT NULL DEFAULT 0
);

INSERT INTO ecoflow_telemetry_relay
 (id,device_id,source,observed_at,received_at,timestamp_basis,online,retained,fields_json)
 SELECT id,device_id,source,observed_at,received_at,timestamp_basis,online,retained,fields_json
 FROM ecoflow_telemetry;
INSERT INTO ecoflow_raw_payloads_relay (id,received_at,payload_json)
 SELECT id,received_at,payload_json FROM ecoflow_raw_payloads;
INSERT INTO ecoflow_latest_relay (
 device_id,revision,observed_at,received_at,observation_id,source,mqtt_observed_at,rest_observed_at,
 online,online_observed_at,online_received_at,online_observation_id,fields_json,fields_truncated,fields_dropped_count
)
 SELECT device_id,revision,observed_at,received_at,observation_id,source,mqtt_observed_at,rest_observed_at,
 online,online_observed_at,online_received_at,online_observation_id,fields_json,fields_truncated,fields_dropped_count
 FROM ecoflow_latest;

DROP TABLE ecoflow_raw_payloads;
DROP TABLE ecoflow_telemetry;
DROP TABLE ecoflow_latest;
ALTER TABLE ecoflow_telemetry_relay RENAME TO ecoflow_telemetry;
ALTER TABLE ecoflow_raw_payloads_relay RENAME TO ecoflow_raw_payloads;
ALTER TABLE ecoflow_latest_relay RENAME TO ecoflow_latest;

CREATE INDEX ecoflow_telemetry_device_observation ON ecoflow_telemetry(device_id,observed_at,received_at,id);
CREATE INDEX ecoflow_telemetry_observation ON ecoflow_telemetry(observed_at);
CREATE INDEX ecoflow_raw_ingress ON ecoflow_raw_payloads(received_at);

-- A logical device ID keeps the same model for its archived observations.
CREATE TRIGGER ecoflow_keep_device_model
 BEFORE UPDATE OF model ON ecoflow_devices
 WHEN NEW.model<>OLD.model
BEGIN
 SELECT RAISE(ABORT,'ecoflow_device_model_mismatch');
END;

-- Incoming fields carry separate observation clocks. An older field may fill a hole,
-- but it never rewinds a field confirmed by a newer packet.
CREATE TRIGGER ecoflow_project_telemetry
 AFTER INSERT ON ecoflow_telemetry
 WHEN NEW.retained=0 AND (NEW.fields_json<>'{}' OR NEW.online IS NOT NULL)
BEGIN
 INSERT INTO ecoflow_latest (
   device_id,revision,observed_at,received_at,observation_id,source,mqtt_observed_at,rest_observed_at,
   relay_observed_at,relay_offline_at,
   online,online_observed_at,online_received_at,online_observation_id,fields_json
 )
 SELECT NEW.device_id,1,
   CASE WHEN NEW.fields_json<>'{}' THEN NEW.observed_at END,
   CASE WHEN NEW.fields_json<>'{}' THEN NEW.received_at END,
   CASE WHEN NEW.fields_json<>'{}' THEN NEW.id END,
   CASE WHEN NEW.fields_json<>'{}' THEN NEW.source END,
   CASE WHEN NEW.source='mqtt' AND NEW.fields_json<>'{}' THEN NEW.observed_at END,
   CASE WHEN NEW.source='rest' AND NEW.fields_json<>'{}' THEN NEW.observed_at END,
   CASE WHEN NEW.source='relay' AND NEW.fields_json<>'{}' THEN NEW.observed_at END,
   CASE WHEN NEW.source='relay' AND NEW.online=0 THEN NEW.observed_at END,
   NEW.online,
   CASE WHEN NEW.online IS NOT NULL THEN NEW.observed_at END,
   CASE WHEN NEW.online IS NOT NULL THEN NEW.received_at END,
   CASE WHEN NEW.online IS NOT NULL THEN NEW.id END,
   (
    SELECT json_group_object(key,json_object(
     'value',json(CASE type
       WHEN 'true' THEN 'true' WHEN 'false' THEN 'false' WHEN 'null' THEN 'null'
       WHEN 'array' THEN value WHEN 'object' THEN value ELSE json_quote(value) END),
     'observed_at',NEW.observed_at,'received_at',NEW.received_at,
     'source',NEW.source,'timestamp_basis',NEW.timestamp_basis,'observation_id',NEW.id
    )) FROM json_each(NEW.fields_json)
   )
 WHERE TRUE
 ON CONFLICT(device_id) DO UPDATE SET
   revision=ecoflow_latest.revision+1,
   observed_at=COALESCE(MAX(ecoflow_latest.observed_at,excluded.observed_at),ecoflow_latest.observed_at,excluded.observed_at),
   received_at=CASE WHEN (excluded.observed_at,excluded.received_at,excluded.observation_id)
     >= (ecoflow_latest.observed_at,ecoflow_latest.received_at,ecoflow_latest.observation_id)
     OR ecoflow_latest.observed_at IS NULL THEN excluded.received_at ELSE ecoflow_latest.received_at END,
   observation_id=CASE WHEN (excluded.observed_at,excluded.received_at,excluded.observation_id)
     >= (ecoflow_latest.observed_at,ecoflow_latest.received_at,ecoflow_latest.observation_id)
     OR ecoflow_latest.observed_at IS NULL THEN excluded.observation_id ELSE ecoflow_latest.observation_id END,
   source=CASE WHEN (excluded.observed_at,excluded.received_at,excluded.observation_id)
     >= (ecoflow_latest.observed_at,ecoflow_latest.received_at,ecoflow_latest.observation_id)
     OR ecoflow_latest.observed_at IS NULL THEN excluded.source ELSE ecoflow_latest.source END,
   mqtt_observed_at=COALESCE(MAX(ecoflow_latest.mqtt_observed_at,excluded.mqtt_observed_at),
     ecoflow_latest.mqtt_observed_at,excluded.mqtt_observed_at),
   rest_observed_at=COALESCE(MAX(ecoflow_latest.rest_observed_at,excluded.rest_observed_at),
     ecoflow_latest.rest_observed_at,excluded.rest_observed_at),
   relay_observed_at=COALESCE(MAX(ecoflow_latest.relay_observed_at,excluded.relay_observed_at),
     ecoflow_latest.relay_observed_at,excluded.relay_observed_at),
   -- A late explicit disconnect invalidates earlier field evidence even if a later
   -- packet already marked the transport up, so track this independently of online.
   relay_offline_at=COALESCE(MAX(ecoflow_latest.relay_offline_at,excluded.relay_offline_at),
     ecoflow_latest.relay_offline_at,excluded.relay_offline_at),
   online=CASE WHEN excluded.online IS NOT NULL AND (
     ecoflow_latest.online IS NULL OR (excluded.online_observed_at,excluded.online_received_at,excluded.online_observation_id)
     >= (ecoflow_latest.online_observed_at,ecoflow_latest.online_received_at,ecoflow_latest.online_observation_id)
   ) THEN excluded.online ELSE ecoflow_latest.online END,
   online_observed_at=COALESCE(MAX(ecoflow_latest.online_observed_at,excluded.online_observed_at),
     ecoflow_latest.online_observed_at,excluded.online_observed_at),
   online_received_at=CASE WHEN excluded.online IS NOT NULL AND (
     ecoflow_latest.online IS NULL OR (excluded.online_observed_at,excluded.online_received_at,excluded.online_observation_id)
     >= (ecoflow_latest.online_observed_at,ecoflow_latest.online_received_at,ecoflow_latest.online_observation_id)
   ) THEN excluded.online_received_at ELSE ecoflow_latest.online_received_at END,
   online_observation_id=CASE WHEN excluded.online IS NOT NULL AND (
     ecoflow_latest.online IS NULL OR (excluded.online_observed_at,excluded.online_received_at,excluded.online_observation_id)
     >= (ecoflow_latest.online_observed_at,ecoflow_latest.online_received_at,ecoflow_latest.online_observation_id)
   ) THEN excluded.online_observation_id ELSE ecoflow_latest.online_observation_id END,
   fields_json=CASE WHEN excluded.fields_json='{}' THEN ecoflow_latest.fields_json ELSE (
     SELECT json_group_object(key,json(value)) FROM (
       SELECT key,value,ROW_NUMBER() OVER(PARTITION BY key ORDER BY
         json_extract(value,'$.observed_at') DESC,json_extract(value,'$.received_at') DESC,
         json_extract(value,'$.observation_id') DESC,incoming DESC) AS rank
       FROM (
        SELECT key,value,0 AS incoming FROM json_each(ecoflow_latest.fields_json)
        UNION ALL
        SELECT key,value,1 AS incoming FROM json_each(excluded.fields_json)
       )
     ) WHERE rank=1
   ) END;
END;

-- A device which introduces many disjoint keys cannot exceed D1's row limit.
-- Keep the most recent evidence, with a deterministic tie break. The source
-- packet and complete field patch remain in the archive even when latest clips.
CREATE TRIGGER ecoflow_bound_latest_fields_after_update
 AFTER UPDATE OF fields_json ON ecoflow_latest
 WHEN length(CAST(NEW.fields_json AS BLOB))>262144
BEGIN
 UPDATE ecoflow_latest
 SET (fields_json,fields_truncated,fields_dropped_count)=(
  SELECT json_group_object(key,json(value)),1,
   NEW.fields_dropped_count+(SELECT COUNT(*) FROM json_each(NEW.fields_json))-COUNT(*)
  FROM (
   SELECT key,value,
    SUM(length(CAST(json_quote(key) AS BLOB))+length(CAST(value AS BLOB))+3) OVER(
     ORDER BY json_extract(value,'$.observed_at') DESC,json_extract(value,'$.received_at') DESC,
     json_extract(value,'$.observation_id') DESC,key
     ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW
    ) AS bytes_total
   FROM json_each(NEW.fields_json)
  ) WHERE bytes_total<=262142
 ) WHERE device_id=NEW.device_id;
END;
CREATE TRIGGER ecoflow_bound_latest_fields_after_insert
 AFTER INSERT ON ecoflow_latest
 WHEN length(CAST(NEW.fields_json AS BLOB))>262144
BEGIN
 UPDATE ecoflow_latest SET fields_json=fields_json WHERE device_id=NEW.device_id;
END;

-- An observation within 15 minutes of an hour boundary can replace evidence on both sides.
-- Dirty revisions use the source observation ID, so a stale job cannot clear a newer correction.
CREATE TRIGGER ecoflow_mark_dirty_hours
 AFTER INSERT ON ecoflow_telemetry
 WHEN NEW.retained=0 AND (NEW.fields_json<>'{}' OR NEW.online IS NOT NULL)
  AND NEW.observed_at>=strftime('%Y-%m-%dT%H:%M:%fZ',NEW.received_at,'-90 days')
BEGIN
 INSERT INTO ecoflow_dirty_hours(device_id,bucket_start,revision)
 SELECT NEW.device_id,bucket_start,NEW.id FROM (
    SELECT strftime('%Y-%m-%dT%H:00:00.000Z',NEW.observed_at) AS bucket_start
    UNION ALL
    SELECT strftime('%Y-%m-%dT%H:00:00.000Z',NEW.observed_at,'-1 hour')
     WHERE CAST(strftime('%M',NEW.observed_at) AS INTEGER)<15
    UNION ALL
    SELECT strftime('%Y-%m-%dT%H:00:00.000Z',NEW.observed_at,'+1 hour')
     WHERE CAST(strftime('%M',NEW.observed_at) AS INTEGER)>=45
 )
 WHERE TRUE
 ON CONFLICT(device_id,bucket_start) DO UPDATE SET revision=excluded.revision;
END;
