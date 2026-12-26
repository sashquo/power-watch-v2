CREATE TABLE ecoflow_devices (
 device_id TEXT PRIMARY KEY,
 model TEXT NOT NULL DEFAULT 'DELTA 3 Max',
 created_at TEXT NOT NULL
);

-- Immutable source observations. The wire payload and normalized field patch have separate TTLs.
CREATE TABLE ecoflow_telemetry (
 id TEXT PRIMARY KEY,
 device_id TEXT NOT NULL REFERENCES ecoflow_devices(device_id),
 source TEXT NOT NULL CHECK(source IN ('rest','mqtt')),
 observed_at TEXT NOT NULL,
 received_at TEXT NOT NULL,
 timestamp_basis TEXT NOT NULL CHECK(timestamp_basis IN ('vendor','received')),
 online INTEGER CHECK(online IN (0,1)),
 retained INTEGER NOT NULL CHECK(retained IN (0,1)),
 fields_json TEXT NOT NULL CHECK(json_valid(fields_json))
);
CREATE INDEX ecoflow_telemetry_device_observation ON ecoflow_telemetry(device_id,observed_at,received_at,id);
CREATE INDEX ecoflow_telemetry_observation ON ecoflow_telemetry(observed_at);

CREATE TABLE ecoflow_raw_payloads (
 id TEXT PRIMARY KEY REFERENCES ecoflow_telemetry(id) ON DELETE CASCADE,
 received_at TEXT NOT NULL,
 payload_json TEXT NOT NULL CHECK(json_valid(payload_json))
);
CREATE INDEX ecoflow_raw_ingress ON ecoflow_raw_payloads(received_at);

CREATE TABLE ecoflow_latest (
 device_id TEXT PRIMARY KEY REFERENCES ecoflow_devices(device_id),
 revision INTEGER NOT NULL,
 observed_at TEXT,
 received_at TEXT,
 observation_id TEXT,
 source TEXT CHECK(source IN ('rest','mqtt')),
 mqtt_observed_at TEXT,
 rest_observed_at TEXT,
 online INTEGER CHECK(online IN (0,1)),
 online_observed_at TEXT,
 online_received_at TEXT,
 online_observation_id TEXT,
 fields_json TEXT NOT NULL CHECK(json_valid(fields_json)),
 fields_truncated INTEGER NOT NULL DEFAULT 0 CHECK(fields_truncated IN (0,1)),
 fields_dropped_count INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE ecoflow_state (
 device_id TEXT PRIMARY KEY REFERENCES ecoflow_devices(device_id),
 revision INTEGER NOT NULL,
 projected_at TEXT NOT NULL,
 normalized_json TEXT NOT NULL CHECK(json_valid(normalized_json))
);

CREATE TABLE ecoflow_events (
 id TEXT PRIMARY KEY,
 device_id TEXT NOT NULL REFERENCES ecoflow_devices(device_id),
 at TEXT NOT NULL,
 observed_at TEXT,
 kind TEXT NOT NULL CHECK(kind IN ('grid','battery','availability')),
 before_state TEXT NOT NULL,
 after_state TEXT NOT NULL,
 revision INTEGER NOT NULL
);
CREATE INDEX ecoflow_events_device_at ON ecoflow_events(device_id,at,id);
CREATE INDEX ecoflow_events_at ON ecoflow_events(at);

CREATE TABLE ecoflow_diagnostics (
 id INTEGER PRIMARY KEY,
 device_id TEXT,
 source TEXT NOT NULL,
 kind TEXT NOT NULL,
 code TEXT NOT NULL,
 http_status INTEGER NOT NULL DEFAULT 0,
 bucket_at TEXT NOT NULL,
 first_at TEXT NOT NULL,
 last_at TEXT NOT NULL,
 occurrences INTEGER NOT NULL DEFAULT 1
);
CREATE UNIQUE INDEX ecoflow_diagnostics_buckets
 ON ecoflow_diagnostics(COALESCE(device_id,''),source,kind,code,http_status,bucket_at);
CREATE INDEX ecoflow_diagnostics_device_at ON ecoflow_diagnostics(device_id,last_at DESC,id DESC);
CREATE INDEX ecoflow_diagnostics_at ON ecoflow_diagnostics(last_at);

CREATE TABLE ecoflow_aggregates (
 device_id TEXT NOT NULL REFERENCES ecoflow_devices(device_id),
 bucket_start TEXT NOT NULL,
 bucket_end TEXT NOT NULL,
 statistics_json TEXT NOT NULL CHECK(json_valid(statistics_json)),
 updated_at TEXT NOT NULL,
 PRIMARY KEY(device_id,bucket_start)
);
CREATE INDEX ecoflow_aggregates_start ON ecoflow_aggregates(bucket_start);

CREATE TABLE ecoflow_dirty_hours (
 device_id TEXT NOT NULL REFERENCES ecoflow_devices(device_id),
 bucket_start TEXT NOT NULL,
 revision TEXT NOT NULL,
 PRIMARY KEY(device_id,bucket_start)
);
CREATE INDEX ecoflow_dirty_hours_start ON ecoflow_dirty_hours(bucket_start);

CREATE TABLE ecoflow_jobs (
 name TEXT PRIMARY KEY,
 next_run_ms INTEGER NOT NULL
);

-- Incoming fields carry separate observation clocks. An older field may fill a hole,
-- but it never rewinds a field confirmed by a newer packet.
CREATE TRIGGER ecoflow_project_telemetry
 AFTER INSERT ON ecoflow_telemetry
 WHEN NEW.retained=0 AND (NEW.fields_json<>'{}' OR NEW.online IS NOT NULL)
BEGIN
 INSERT INTO ecoflow_latest (
   device_id,revision,observed_at,received_at,observation_id,source,mqtt_observed_at,rest_observed_at,
   online,online_observed_at,online_received_at,online_observation_id,fields_json
 )
 SELECT NEW.device_id,1,
   CASE WHEN NEW.fields_json<>'{}' THEN NEW.observed_at END,
   CASE WHEN NEW.fields_json<>'{}' THEN NEW.received_at END,
   CASE WHEN NEW.fields_json<>'{}' THEN NEW.id END,
   CASE WHEN NEW.fields_json<>'{}' THEN NEW.source END,
   CASE WHEN NEW.source='mqtt' AND NEW.fields_json<>'{}' THEN NEW.observed_at END,
   CASE WHEN NEW.source='rest' AND NEW.fields_json<>'{}' THEN NEW.observed_at END,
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
