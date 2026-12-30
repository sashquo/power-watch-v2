const SECOND = 1000;
const HOUR = 3600 * SECOND;
const DAY = 24 * HOUR;
const MAX_JSON_BYTES = 192 * 1024;
const MAX_RAW_BYTES = 1024 * 1024;
const MAX_FUTURE_MS = 2 * 60 * SECOND;
const MAX_LEASE_MS = 7 * DAY;
const MAX_AGGREGATION_BYTES = 8 * 1024 * 1024;
const MAX_PACKET_FIELDS = 3600;
const MAX_LATEST_INTERMEDIATE_BYTES = 1_650_000;
const encoder = new TextEncoder();

export const ECOFLOW_RETENTION = Object.freeze({rawDays:7,historyDays:90,eventDays:365,aggregateDays:730,diagnosticDays:14});

function isoUtc(value) {
  if (typeof value !== 'number' && !(typeof value === 'string' && /^\d{4}-\d{2}-\d{2}T.+(?:Z|[+-]\d{2}:\d{2})$/i.test(value))) {
    throw new Error('invalid_ecoflow_timestamp');
  }
  const time=new Date(value);
  if (!Number.isFinite(time.getTime()) || time.getUTCFullYear()<0 || time.getUTCFullYear()>9999) {
    throw new Error('invalid_ecoflow_timestamp');
  }
  return time.toISOString();
}

function expectSlug(value) {
  if (typeof value !== 'string' || !/^[a-zA-Z0-9_-]{1,64}$/.test(value)) throw new Error('invalid_ecoflow_identifier');
  return value;
}

function boundInt(value,min,max) {
  if (!Number.isInteger(value) || value < min || value > max) throw new Error('invalid_ecoflow_limit');
  return value;
}

function limitJson(value, limit=MAX_JSON_BYTES) {
  const json = JSON.stringify(value);
  if (json === undefined || encoder.encode(json).byteLength > limit) throw new Error('ecoflow_payload_limit');
  return json;
}

function canonicalJson(value) {
  if (Array.isArray(value)) return '['+value.map(canonicalJson).join(',')+']';
  if (value !== null && typeof value === 'object') {
    return '{'+Object.keys(value).sort().map(key=>JSON.stringify(key)+':'+canonicalJson(value[key])).join(',')+'}';
  }
  return JSON.stringify(value);
}

function isRecord(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

async function observationId(deviceId,source,observedAt,wireId,online,retained,payloadJson,fieldsJson) {
  const identity=[
    deviceId,source,wireId ?? (retained ? null : observedAt),online,retained,
    canonicalJson(JSON.parse(payloadJson)),canonicalJson(JSON.parse(fieldsJson))
  ];
  const digest=await crypto.subtle.digest('SHA-256',encoder.encode(JSON.stringify(identity)));
  return Array.from(new Uint8Array(digest),n=>n.toString(16).padStart(2,'0')).join('');
}

export async function ingestEcoFlow(db,{
  deviceId,model='DELTA 3 Max',source,observedAt,receivedAt=Date.now(),payload,fields,online=null,timestampBasis='received',
  retained=false,eventId=null,requireProjection=false
}) {
  expectSlug(deviceId);
  if (typeof model !== 'string' || !/^[A-Za-z0-9][A-Za-z0-9 ._+-]{0,79}$/.test(model) || model.trim() !== model ||
      !['rest','mqtt','relay'].includes(source) || !['vendor','received','relay'].includes(timestampBasis) ||
      (source === 'relay') !== (timestampBasis === 'relay') ||
      (typeof online !== 'boolean' && online !== null) || typeof retained !== 'boolean' ||
      (eventId !== null && (typeof eventId !== 'string' || !/^[a-zA-Z0-9_.:-]{1,160}$/.test(eventId))) ||
      !isRecord(fields) || !isRecord(payload)) throw new Error('invalid_ecoflow_observation');
  const observed=isoUtc(observedAt),received=isoUtc(receivedAt);
  if (!retained && Date.parse(observed)-Date.parse(received)>MAX_FUTURE_MS) throw new Error('future_ecoflow_observation');
  const payloadText=limitJson(payload,MAX_RAW_BYTES);
  const projected=retained ? '{}' : JSON.stringify(fields);
  // Metadata expands every leaf in the per-device projection. Bound its
  // intermediate row before the D1 trigger clips the durable latest fields.
  const fieldCount=retained?0:Object.keys(fields).length;
  const fieldBytes=encoder.encode(projected).byteLength;
  const projectionOmitted=fieldBytes>MAX_JSON_BYTES || fieldCount>MAX_PACKET_FIELDS ||
    fieldBytes+fieldCount*350+262144>MAX_LATEST_INTERMEDIATE_BYTES;
  const fieldsText=projectionOmitted ? '{}' : projected;
  const effectiveOnline=retained || projectionOmitted || online === null ? null : Number(online);
  const id=await observationId(deviceId,source,observed,eventId,effectiveOnline,retained,payloadText,fieldsText);
  // Hold the next patch until the previous revision has a corresponding
  // state. The check and insert must be in the same D1 transaction.
  const guard = 'NOT EXISTS(SELECT 1 FROM ecoflow_latest l LEFT JOIN ecoflow_state s ON s.device_id=l.device_id '+
    'WHERE l.device_id=? AND l.revision>COALESCE(s.revision,0))';
  const [,snapshot]=await db.batch([
    db.prepare(
      'INSERT INTO ecoflow_devices(device_id,model,created_at) VALUES(?,?,?) '+
      'ON CONFLICT(device_id) DO UPDATE SET model=excluded.model WHERE ecoflow_devices.model<>excluded.model'
    ).bind(deviceId,model,received),
    db.prepare('INSERT INTO ecoflow_telemetry(id,device_id,source,observed_at,received_at,timestamp_basis,online,retained,fields_json) '+
      'SELECT ?,?,?,?,?,?,?,?,? WHERE '+(requireProjection ? guard : 'TRUE')+' ON CONFLICT DO NOTHING')
      .bind(id,deviceId,source,observed,received,timestampBasis,effectiveOnline,Number(retained),fieldsText,
        ...(requireProjection?[deviceId]:[])),
    db.prepare('INSERT INTO ecoflow_raw_payloads(id,received_at,payload_json) SELECT id,received_at,? FROM ecoflow_telemetry WHERE id=? AND received_at=? ON CONFLICT DO NOTHING')
      .bind(payloadText,id,received)
  ]);
  if (requireProjection && !snapshot.meta.changes &&
      !await db.prepare('SELECT 1 FROM ecoflow_telemetry WHERE id=?').bind(id).first()) {
    return {id,inserted:false,blocked:true};
  }
  return {id,inserted:snapshot.meta.changes>0,...(projectionOmitted ? {projectionOmitted:true} : {})};
}

const boolOrNull=value=>value === null || value === undefined ? null : value===1;

export async function getEcoFlowLatest(db,id) {
  expectSlug(id);
  const row=await db.prepare('SELECT * FROM ecoflow_latest WHERE device_id=?').bind(id).first();
  if (!row) return null;
  const {fields_json,...latest}=row;
  return {...latest,online:boolOrNull(row.online),fields_truncated:latest.fields_truncated===1,fields:JSON.parse(fields_json)};
}

export async function listEcoFlowDevices(db) {
  return (await db.prepare('SELECT device_id,model,created_at FROM ecoflow_devices ORDER BY device_id LIMIT 100').all()).results;
}

function readCursor(value,id,kind) {
  if (value === null || value === undefined) return null;
  try {
    if (typeof value !== 'string' || value.length > 512 || !/^[a-zA-Z0-9_-]+$/.test(value)) throw new Error();
    const context=JSON.parse(atob(value.replaceAll('-','+').replaceAll('_','/')));
    if (!Array.isArray(context) || (context.length!==5 && !(kind==='events' && context.length===4)) ||
        context[0] !== kind || context[1] !== id ||
        typeof context[3] !== 'string' || !/^[a-zA-Z0-9:_-]{1,192}$/.test(context[3])) throw new Error();
    return {at:isoUtc(context[2]),id:context[3],receivedAt:kind==='history'?isoUtc(context[4]):null,
      revision:kind==='events' ? boundInt(context[4] ?? Number(context[3].split(':')[2]),1,Number.MAX_SAFE_INTEGER) : null};
  } catch {throw new Error('invalid_ecoflow_cursor');}
}

function range(from,to,maxRangeMs) {
  const start=isoUtc(from),end=isoUtc(to);
  const duration=Date.parse(end)-Date.parse(start);
  if (duration<=0 || duration>maxRangeMs) throw new Error('invalid_ecoflow_range');
  return {start,end};
}

function observation(row) {
  const {fields_json,payload_json,...item}=row;
  return {
    ...item, online:boolOrNull(row.online), retained:row.retained === 1, fields:JSON.parse(fields_json),
    ...(Object.hasOwn(row,'payload_json') ? {payload:payload_json===null ? null : JSON.parse(payload_json)} : {})
  };
}

function pageResult(rows,limit,id,kind,clock,map) {
  const items=rows.slice(0,limit);
  const last=items.at(-1);
  const next_cursor = rows.length > limit && last
    ? btoa(JSON.stringify([kind,id,last[clock],last.id,kind==='history'?last.received_at:last.revision]))
      .replaceAll('+','-').replaceAll('/','_').replace(/=+$/,'')
    : null;
  return {items:items.map(map),next_cursor};
}

export async function readEcoFlowHistory(db,id,{from,to,limit=50,cursor=null,withPayload=true}={}) {
  expectSlug(id);
  boundInt(limit,1,100);
  const {start,end}=range(from,to,92*DAY);
  const after=readCursor(cursor,id,'history');
  const {results}=await db.prepare(
    'SELECT t.*'+(withPayload?',r.payload_json FROM ecoflow_telemetry t LEFT JOIN ecoflow_raw_payloads r ON t.id=r.id ':' FROM ecoflow_telemetry t ')+
    'WHERE t.device_id=? AND t.observed_at>=? AND t.observed_at<? '+
    (after ? 'AND (t.observed_at,t.received_at,t.id)<(?,?,?) ' : '')+
    'ORDER BY t.observed_at DESC,t.received_at DESC,t.id DESC LIMIT ?'
  ).bind(id,start,end,...(after?[after.at,after.receivedAt,after.id]:[]),limit+1).all();
  return pageResult(results,limit,id,'history','observed_at',observation);
}

export async function readEcoFlowEvents(db,id,{from,to,limit=50,cursor=null}={}) {
  expectSlug(id);
  boundInt(limit,1,100);
  const {start,end}=range(from,to,366*DAY);
  const after=readCursor(cursor,id,'events');
  const {results}=await db.prepare('SELECT * FROM ecoflow_events WHERE device_id=? AND at>=? AND at<? '+
    (after?'AND (at,revision,id)<(?,?,?) ':'')+'ORDER BY at DESC,revision DESC,id DESC LIMIT ?')
    .bind(id,start,end,...(after?[after.at,after.revision,after.id]:[]),limit+1).all();
  return pageResult(results,limit,id,'events','at',row=>row);
}

const stateKinds = Object.freeze({
  grid:['GRID_UNKNOWN','GRID_ON','GRID_OFF'],
  battery:['BATTERY_UNKNOWN','BATTERY_CHARGING','BATTERY_DISCHARGING','BATTERY_IDLE'],
  availability:['DEVICE_UNKNOWN','DEVICE_ONLINE','DEVICE_OFFLINE']
});

export async function recordEcoFlowState(db,id,normalized,{revision,now=Date.now()}={}) {
  expectSlug(id);
  boundInt(revision,1,Number.MAX_SAFE_INTEGER);
  const at=isoUtc(now);
  if (!isRecord(normalized) || Object.entries(stateKinds).some(([kind,values])=>!values.includes(normalized[kind]))) {
    throw new Error('invalid_ecoflow_state');
  }
  const observed=normalized.observed_at===null || normalized.observed_at===undefined ? null : isoUtc(normalized.observed_at);
  const json=limitJson(normalized);
  const condition='EXISTS(SELECT 1 FROM ecoflow_latest WHERE device_id=? AND revision=?) AND '+
    'NOT EXISTS(SELECT 1 FROM ecoflow_state WHERE device_id=? AND (projected_at>? OR (projected_at=? AND revision>=?)))';
  const args=[id,revision,id,at,at,revision];
  const transitionStatements=Object.entries(stateKinds).map(([kind,[unknown]])=>{
    const path='$.'+kind,newState=normalized[kind];
    return db.prepare(
      'INSERT INTO ecoflow_events(id,device_id,at,observed_at,kind,before_state,after_state,revision) '+
      'SELECT ?,?,?,?,?,COALESCE(json_extract(s.normalized_json,?),?),?,? '+
      'FROM ecoflow_devices d LEFT JOIN ecoflow_state s ON d.device_id=s.device_id '+
      'WHERE d.device_id=? AND COALESCE(json_extract(s.normalized_json,?),?)<>? AND '+condition+' ON CONFLICT DO NOTHING'
    ).bind([id,kind,revision,newState].join(':'),id,at,observed,kind,path,unknown,newState,revision,id,path,unknown,newState,...args);
  });
  const results=await db.batch([...transitionStatements,db.prepare(
    'INSERT INTO ecoflow_state(device_id,revision,projected_at,normalized_json) SELECT ?,?,?,? WHERE '+condition+
    ' ON CONFLICT(device_id) DO UPDATE SET revision=excluded.revision,projected_at=excluded.projected_at,normalized_json=excluded.normalized_json'
  ).bind(id,revision,at,json,...args)]);
  return {recorded:results.at(-1).meta.changes>0,events:results.slice(0,-1).reduce((count,entry)=>count+entry.meta.changes,0)};
}

export async function getEcoFlowState(db,id) {
  expectSlug(id);
  const row=await db.prepare('SELECT device_id,revision,projected_at,normalized_json FROM ecoflow_state WHERE device_id=?').bind(id).first();
  if (!row) return null;
  const {normalized_json,...meta}=row;
  return {...meta,state:JSON.parse(normalized_json)};
}

export async function recordEcoFlowDiagnostic(db,{kind,code,source,deviceId=null,httpStatus=null,at=Date.now()}) {
  if(deviceId!==null) expectSlug(deviceId);
  if(![kind,code,source].every(value=>typeof value==='string' && /^[a-z][a-z0-9_]{0,47}$/.test(value))) {
    throw new Error('invalid_ecoflow_diagnostic');
  }
  if (httpStatus!==null) boundInt(httpStatus,100,599);
  const instant=isoUtc(at),bucket=isoUtc(Math.floor(Date.parse(instant)/HOUR)*HOUR);
  await db.prepare(
    'INSERT INTO ecoflow_diagnostics(device_id,source,kind,code,http_status,bucket_at,first_at,last_at) '+
    'VALUES (?,?,?,?,?,?,?,?) ON CONFLICT DO UPDATE SET first_at=MIN(first_at,excluded.first_at), '+
    'last_at=MAX(last_at,excluded.last_at),occurrences=occurrences+1'
  ).bind(deviceId,source,kind,code,httpStatus??0,bucket,instant,instant).run();
}

export async function readEcoFlowDiagnostics(db,id,{limit=12}={}) {
  if(id!==null) expectSlug(id);
  boundInt(limit,1,100);
  return (await db.prepare(
    'SELECT source,kind,code,NULLIF(http_status,0) AS http_status,bucket_at,first_at,last_at,occurrences '+
    'FROM ecoflow_diagnostics WHERE device_id IS ? ORDER BY last_at DESC,id DESC LIMIT ?'
  ).bind(id,limit).all()).results;
}

export async function claimEcoFlowJob(db,name,{now=Date.now(),intervalMs}={}) {
  expectSlug(name);
  boundInt(intervalMs,1000,MAX_LEASE_MS);
  const time=Date.parse(isoUtc(now));
  const result=await db.prepare(
    'INSERT INTO ecoflow_jobs(name,next_run_ms) VALUES(?,?) '+
    'ON CONFLICT(name) DO UPDATE SET next_run_ms=excluded.next_run_ms WHERE ecoflow_jobs.next_run_ms<=?'
  ).bind(name,time+intervalMs,time).run();
  return result.meta.changes>0;
}

export async function deferEcoFlowJob(db,name,{until}={}) {
  expectSlug(name);
  await db.prepare(
    'INSERT INTO ecoflow_jobs(name,next_run_ms) VALUES(?,?) '+
    'ON CONFLICT(name) DO UPDATE SET next_run_ms=MAX(ecoflow_jobs.next_run_ms,excluded.next_run_ms)'
  ).bind(name,Date.parse(isoUtc(until))).run();
}

export async function loadEcoFlowAggregationWindow(db,id,{from,to,lookbackMs=15*60*SECOND,lookaheadMs=0,limit=4500}={}) {
  expectSlug(id);
  boundInt(limit,1,4500);
  boundInt(lookbackMs,0,HOUR);
  boundInt(lookaheadMs,0,HOUR);
  const {start,end}=range(from,to,DAY+HOUR);
  const {results}=await db.prepare(
    "WITH window_rows AS (SELECT * FROM ecoflow_telemetry "+
    "WHERE device_id=? AND observed_at>=? AND observed_at<=? AND retained=0 AND (fields_json<>'{}' OR online IS NOT NULL) "+
    "ORDER BY observed_at,received_at,id LIMIT ?), sized AS (SELECT *,COUNT(*) OVER() AS window_rows_count, "+
    "SUM(length(CAST(fields_json AS BLOB))+512) OVER(ORDER BY observed_at,received_at,id) AS total_bytes FROM window_rows) "+
    "SELECT * FROM sized WHERE total_bytes<=? ORDER BY observed_at,received_at,id"
  ).bind(id,isoUtc(Date.parse(start)-lookbackMs),isoUtc(Date.parse(end)+lookaheadMs),limit+1,MAX_AGGREGATION_BYTES).all();
  return {
    items:results.slice(0,limit).map(({window_rows_count,total_bytes,...row})=>observation(row)),
    truncated:(results[0]?.window_rows_count??0)>Math.min(limit,results.length)
  };
}

export async function listEcoFlowDirtyHours(db,id,{before,limit=4}={}) {
  expectSlug(id);
  boundInt(limit,1,25);
  return (await db.prepare(
    "SELECT bucket_start AS 'from',strftime('%Y-%m-%dT%H:00:00.000Z',bucket_start,'+1 hour') AS 'to',revision "+
    "FROM ecoflow_dirty_hours WHERE device_id=? AND bucket_start<? ORDER BY bucket_start LIMIT ?"
  ).bind(id,isoUtc(before),limit).all()).results;
}

export async function putEcoFlowAggregate(db,id,{from,to,statistics,dirtyRevision=null,now=Date.now()}) {
  expectSlug(id);
  const {start,end}=range(from,to,HOUR);
  if (Date.parse(start)%HOUR!==0 || Date.parse(end)-Date.parse(start)!==HOUR) throw new Error('invalid_ecoflow_hour');
  if (dirtyRevision!==null && !/^[a-f0-9]{64}$/.test(dirtyRevision)) throw new Error('invalid_ecoflow_revision');
  const sql='INSERT INTO ecoflow_aggregates(device_id,bucket_start,bucket_end,statistics_json,updated_at) SELECT ?,?,?,?,? WHERE ';
  const where=dirtyRevision===null?'TRUE':'EXISTS(SELECT 1 FROM ecoflow_dirty_hours WHERE device_id=? AND bucket_start=? AND revision=?)';
  const update=' ON CONFLICT(device_id,bucket_start) DO UPDATE SET bucket_end=excluded.bucket_end,statistics_json=excluded.statistics_json,updated_at=excluded.updated_at';
  const statement=db.prepare(sql+where+update).bind(id,start,end,limitJson(statistics),isoUtc(now),
    ...(dirtyRevision===null?[]:[id,start,dirtyRevision]));
  if (dirtyRevision===null) return (await statement.run()).meta.changes>0;
  const [proc]=await db.batch([statement,db.prepare('DELETE FROM ecoflow_dirty_hours WHERE device_id=? AND bucket_start=? AND revision=?')
    .bind(id,start,dirtyRevision)]);
  return proc.meta.changes>0;
}

export async function readEcoFlowAggregates(db,id,{from,to,limit=744}={}) {
  expectSlug(id);
  boundInt(limit,1,744);
  const {start,end}=range(from,to,731*DAY);
  const {results}=await db.prepare(
    'SELECT bucket_start AS "from",bucket_end AS "to",statistics_json,updated_at FROM ecoflow_aggregates '+
    'WHERE device_id=? AND bucket_start>=? AND bucket_start<? ORDER BY bucket_start LIMIT ?'
  ).bind(id,start,end,limit).all();
  return results.map(({statistics_json,...row})=>({...row,statistics:JSON.parse(statistics_json)}));
}

export async function pruneEcoFlow(db,{now=Date.now(),limit=1000,...override}={}) {
  const options={...ECOFLOW_RETENTION,...override};
  boundInt(limit,1,1000);
  const time=Date.parse(isoUtc(now));
  const tables=[
    ['ecoflow_raw_payloads','received_at',options.rawDays],
    ['ecoflow_telemetry','observed_at',options.historyDays],
    ['ecoflow_events','at',options.eventDays],
    ['ecoflow_diagnostics','last_at',options.diagnosticDays],
    ['ecoflow_aggregates','bucket_start',options.aggregateDays],
    ['ecoflow_dirty_hours','bucket_start',options.historyDays]
  ];
  const deletes=tables.map(([table,column,days])=>db.prepare(
    'DELETE FROM '+table+' WHERE rowid IN (SELECT rowid FROM '+table+' WHERE '+column+'<? ORDER BY '+column+' LIMIT ?)'
  ).bind(isoUtc(time-boundInt(days,1,3650)*DAY),limit));
  // Filter the current row atomically. Never replace a concurrent field update
  // with an older copy read by the cron job.
  const cutoff=isoUtc(time-options.historyDays*DAY);
  deletes.push(db.prepare(`UPDATE ecoflow_latest SET fields_json=(
    SELECT json_group_object(key,json(value)) FROM json_each(ecoflow_latest.fields_json)
    WHERE json_extract(value,'$.observed_at')>=?)
    WHERE EXISTS (SELECT 1 FROM json_each(ecoflow_latest.fields_json)
      WHERE json_extract(value,'$.observed_at')<?)`).bind(cutoff,cutoff));
  const results=await db.batch(deletes);
  return Object.fromEntries(tables.map(([table],index)=>[table,results[index].meta.changes]));
}
