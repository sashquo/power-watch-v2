-- Backfill only records that prove their own scope. Never import unscoped
-- manual/empty or mixed revisions, replace current schedules, or enqueue alerts.
WITH legacy AS (
  SELECT s.*,substr(first_id,1,instr(first_id,':')-1) AS grp FROM (
    SELECT r.*,CASE WHEN json_valid(slots_json) THEN json_extract(slots_json,'$[0].id') END AS first_id
    FROM schedule_revisions r
  ) s
)
INSERT OR IGNORE INTO group_revisions(id,group_id,content_hash,fetched_at,source,days_json,slots_json)
SELECT l.id,l.grp,l.content_hash,l.fetched_at,l.source,l.days_json,l.slots_json FROM legacy l
WHERE (l.grp GLOB '[0-9].[0-9]' OR l.grp GLOB '[0-9][0-9].[0-9]')
  AND CASE WHEN NOT json_valid(l.days_json) OR NOT json_valid(l.slots_json) THEN 0 ELSE
    json_type(l.days_json)='array' AND json_type(l.slots_json)='array'
    AND json_array_length(l.days_json)>0
    AND NOT EXISTS (SELECT 1 FROM json_each(l.days_json) d
      WHERE CASE WHEN d.type<>'object' THEN 1 ELSE
        json_extract(d.value,'$.date_local') IS NULL
        OR json_extract(d.value,'$.date_local') NOT BETWEEN '1900-01-01' AND '9998-12-31'
        OR date(json_extract(d.value,'$.date_local'),'+0 days') IS NOT json_extract(d.value,'$.date_local')
        OR coalesce(json_extract(d.value,'$.status'),'') NOT IN ('ScheduleApplies','NoOutages','EmergencyShutdowns','WaitingForSchedule') END)
    AND NOT EXISTS (SELECT 1 FROM json_each(l.slots_json) j
      WHERE CASE WHEN j.type<>'object' THEN 1 ELSE
        coalesce(json_extract(j.value,'$.id'),'') NOT LIKE l.grp||':%'
        OR json_extract(j.value,'$.start_utc') IS NOT strftime('%Y-%m-%dT%H:%M:%fZ', json_extract(j.value,'$.start_utc'),'+0 days')
        OR json_extract(j.value,'$.end_utc') IS NOT strftime('%Y-%m-%dT%H:%M:%fZ', json_extract(j.value,'$.end_utc'),'+0 days')
        OR coalesce(json_extract(j.value,'$.end_utc') > json_extract(j.value,'$.start_utc'),0)=0
        -- Coarse UTC bounds for original DTEK/YASNO exports. Worker uses
        -- Europe/Kyiv at read time for exact midnight and DST boundaries.
        OR date(json_extract(j.value,'$.start_utc'),'+3 hours') < json_extract(j.value,'$.date_local')
        OR date(json_extract(j.value,'$.end_utc'),'+2 hours','-0.001 seconds') > json_extract(j.value,'$.date_local')
        OR NOT EXISTS (SELECT 1 FROM json_each(l.days_json) d
          WHERE CASE WHEN d.type='object' THEN
            json_extract(d.value,'$.date_local')=json_extract(j.value,'$.date_local')
            AND json_extract(d.value,'$.status')=json_extract(j.value,'$.status') ELSE 0 END) END)
  END
  AND NOT EXISTS (SELECT 1 FROM group_revisions g WHERE g.group_id=l.grp AND g.fetched_at<=l.fetched_at)
ORDER BY l.fetched_at,l.id;
