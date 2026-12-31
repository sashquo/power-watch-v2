import { parsePlannedResponse, kyivDate } from './schedule.js';
import {gridPrimary,GRID_ID,GRID_TTL,selectedDevice} from './grid.js';
import {syncGrid} from './grid-sync.js';
import {withEmergencyReferences} from './schedule-reference.js';
import { limited, session } from './security.js';
import { flushPush } from './push.js';
import { viewerRoute, readRoute } from './viewer.js';
import {receiveEvents} from './ingest.js';
import {inserts} from './sql.js';
import {refreshProvider,customReminders,defaultGroup,groupSchedule,matchesScheduleGroup} from './locations.js';
import {restoration,cancelRestoredReminders} from './restoration.js';
import {plannedReminders} from './reminders.js';
import {providerPayload,providerName} from './provider.js';
import {canonicalPlan} from './change-math.js';
import {refreshEnergy} from './energy.js';
import {cancelInvalidPlanned,deliveryAllowed,currentSensorState,confirmedTransitionAt,staleNoticeKey} from './notification-policy.js';
import {ecoFlowRoute, runEcoFlowCron} from './ecoflow-service.js';
import {studioRoute} from './ecoflow-studio.js';

const json = (data, status = 200) => new Response(JSON.stringify(data), {
  status, headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' }
});
const nowIso = () => new Date().toISOString();

function authorized(request, env) {
  const header = request.headers.get('Authorization') ?? '';
  const expected = `Bearer ${env.DEVICE_TOKEN ?? ''}`;
  if (!env.DEVICE_TOKEN || header.length !== expected.length) return false;
  let result = 0;
  for (let i = 0; i < header.length; i++) result |= header.charCodeAt(i) ^ expected.charCodeAt(i);
  return result === 0;
}

function authorizedViewer(request, env) {
  // Read-only credential must be distinct from device write credential.
  const token = env.VIEWER_TOKEN;
  if (!token || token === env.DEVICE_TOKEN) return false;
  const header = request.headers.get('Authorization') ?? '';
  const expected = `Bearer ${token}`;
  if (header.length !== expected.length) return false;
  let diff = 0;
  for (let i = 0; i < header.length; i++) diff |= header.charCodeAt(i) ^ expected.charCodeAt(i);
  return diff === 0;
}

async function scheduleSnapshot(db) {
  const [m,days,slots]=await db.batch([
    db.prepare('SELECT * FROM schedule_meta WHERE singleton=1'),
    db.prepare('SELECT date_local,status,source FROM schedule_days ORDER BY date_local LIMIT 14'),
    db.prepare('SELECT id,date_local,start_utc,end_utc,status,source FROM schedule_slots ORDER BY start_utc LIMIT 336')
  ]);
  return [m.results[0],days,slots];
}

async function getSchedule(env) {
  const group=defaultGroup(env);
  const [meta,days,slots]=await scheduleSnapshot(env.DB);
  if(!matchesScheduleGroup(meta,group))return groupSchedule(env,group);
  if (!meta) return {state:'UNAVAILABLE', timezone:'Europe/Kyiv', days:[], slots:[]};
  const age=Date.now()-Date.parse(meta.fetched_at);
  const fresh=!meta.last_error&&age>=0&&age<30*60_000;
  return {state:fresh?'FRESH':'STALE', timezone:'Europe/Kyiv',group:meta.group_id,provider:providerName(days.results?.[0]?.source), fetched_at:meta.fetched_at,
    source_updated_at:meta.source_updated_at, source_error:meta.last_error??null, days:days.results??[], slots:slots.results??[]};
}

async function enqueueNotification(env, key, text, category='power', revision=null,expiresAt=null,context=null) {
  const expires=expiresAt??new Date(Date.now()+5*60_000).toISOString();
  await env.DB.batch([
    env.DB.prepare('INSERT OR IGNORE INTO notification_log (notification_key,text,created_at,category,revision,expires_at,context_json) VALUES (?,?,?,?,?,?,?)').bind(key,text,nowIso(),category,revision,expires,context?JSON.stringify(context):null),
    env.DB.prepare(`INSERT OR IGNORE INTO push_delivery(notification_key,session_hash,next_attempt_at)
      SELECT ?,session_hash,? FROM viewer_sessions WHERE revoked_at IS NULL AND expires_at>? AND push_token IS NOT NULL
      AND (?=0 OR schedule_group IS NULL OR schedule_group=?)`).bind(key,nowIso(),nowIso(),category.startsWith('planned')||category==='schedule'?1:0,env.YASNO_GROUP??'')
  ]);
}
async function sendTelegram(env, key, text) {
  if (!env.TELEGRAM_BOT_TOKEN || !env.TELEGRAM_CHAT_ID) return;
  // Primary channel is FCM. Enable duplicate Telegram only explicitly.
  if (env.TELEGRAM_MODE !== 'always') {
    const viewer = await env.DB.prepare('SELECT session_hash FROM viewer_sessions WHERE push_token IS NOT NULL AND revoked_at IS NULL AND expires_at>? LIMIT 1').bind(nowIso()).first();
    if (viewer) return;
  }
  const response = await fetch(`https://api.telegram.org/bot${env.TELEGRAM_BOT_TOKEN}/sendMessage`, {
    method: 'POST', headers: {'Content-Type':'application/json'},
    body: JSON.stringify({chat_id: env.TELEGRAM_CHAT_ID, text, disable_notification: false})
  });
  if (!response.ok) throw new Error(`Telegram HTTP ${response.status}`);
  const body = await response.json();
  if (body.ok !== true) throw new Error('Telegram returned not-ok');
  await env.DB.prepare('UPDATE notification_log SET sent_at=? WHERE notification_key=?').bind(nowIso(), key).run();
}

async function status(env) {
  const primary=gridPrimary(env), chosen=selectedDevice(env);
  const readings=(await env.DB.prepare(`SELECT d.*,
    (SELECT CASE WHEN kind='transition' THEN observed_at END FROM events WHERE device_id=d.device_id
      AND ${primary?"kind IN ('transition','startup')":"kind='transition'"} ORDER BY observed_at DESC LIMIT 1) AS last_transition_at,
    (SELECT battery_percent FROM events WHERE device_id=d.device_id ORDER BY observed_at DESC LIMIT 1) AS battery_percent
    FROM device_state d WHERE d.device_id${chosen?'=':'<>'}? ORDER BY d.device_id LIMIT 20`).bind(chosen??GRID_ID).all()).results??[];
  const configuredGroup=defaultGroup(env);
  const schedule=env.SCHEDULE_CONTEXT?null:await env.DB.prepare(`SELECT m.*,d.status FROM schedule_meta m
    LEFT JOIN schedule_days d ON d.date_local=? WHERE m.singleton=1`).bind(kyivDate(nowIso())).first();
  const scopedGroup=env.SCHEDULE_CONTEXT?.group??(matchesScheduleGroup(schedule,configuredGroup)?null:configuredGroup);
  const day=scopedGroup?null:schedule;
  const age=Date.now()-Date.parse(schedule?.fetched_at);
  const scheduleFresh=!!schedule&&!schedule.last_error&&age>=0&&age<30*60_000;
  const scheduleState = !schedule ? 'UNAVAILABLE' : !scheduleFresh ? 'STALE' : (
    day?.status === 'ScheduleApplies' ? 'ACTIVE' :
    day?.status === 'WaitingForSchedule' ? 'TENTATIVE' :
    day?.status === 'EmergencyShutdowns' ? 'SUSPENDED' : day?.status==='NoOutages'?'NoOutages':'UNAVAILABLE');
  const result={
    api_version:1,
    ...(chosen?{primary_device_id:chosen}:{}),
    sensor_schedule_group:(primary||readings.length===1)?configuredGroup:null,
    devices: await Promise.all(readings.map(async d => {
      const state=await currentSensorState(env,d);
      const since=state?await confirmedTransitionAt(env,d):null;
      return {device_id:d.device_id,...(primary?{fresh_for_s:GRID_TTL}:{}),last_known_state:d.last_known_state,
        effective_state:state??'UNKNOWN',current_state_since:since,
        last_observed_at:d.last_observed_at,last_received_at:d.last_received_at,last_transition_at:primary?since:d.last_transition_at,
        last_confirmed_restoration_at:state==='POWER_ON'?since:null,battery_percent:d.battery_percent};
    })),
    schedule: schedule ? {state:scheduleState, group:schedule.group_id, last_fetched_at:schedule.fetched_at,
      source_updated_at:schedule.source_updated_at, fresh:!!scheduleFresh} : {state:'UNAVAILABLE'}
  };
  if(scopedGroup) {
    const scoped=await groupSchedule(env,scopedGroup);
    const day=scoped.days.find(x=>x.date_local===kyivDate(nowIso()));
    result.schedule={state:scoped.state==='FRESH'?(day?.status==='ScheduleApplies'?'ACTIVE':day?.status==='WaitingForSchedule'?'TENTATIVE':day?.status==='EmergencyShutdowns'?'SUSPENDED':day?.status==='NoOutages'?'NoOutages':'UNAVAILABLE'):scoped.state,group:scoped.group,last_fetched_at:scoped.fetched_at,source_updated_at:scoped.source_updated_at,fresh:scoped.state==='FRESH'};
  }
  return json(result);
}

async function fetchSchedule(env) {
  const { YASNO_REGION_ID: region, YASNO_DSO_ID: dso, YASNO_GROUP: group } = env;
  if (!/^\d+$/.test(region) || !/^\d+$/.test(dso) || !/^\d+\.\d+$/.test(group)) throw new Error('Unverified or malformed YASNO configuration');
  const payload = await providerPayload(env);
  const normalized = parsePlannedResponse(payload, group);
  const today = normalized.days[0];
  if (env.SCHEDULE_PROVIDER==='DTEK' && today.source==='YASNO' &&
      ['EmergencyShutdowns','WaitingForSchedule'].includes(today.status)) {
    // A regional notice can coexist with more specific DTEK timings. Keep
    // today's confirmed timings as STALE in that case, with reminders off.
    // Yesterday's plan and an unpublished placeholder do not block today's
    // notice. Older revisions live independently from the current cache.
    const saved=await env.DB.prepare(`SELECT 1 FROM schedule_days d JOIN schedule_meta m ON m.singleton=1
      WHERE d.date_local=? AND m.group_id IN (?, 'MANUAL')
      AND d.status IN ('ScheduleApplies','NoOutages')`).bind(today.date_local,group).first();
    if(saved) {
      const conflict=new Error('provider_unavailable');
      conflict.reason=today.status==='EmergencyShutdowns'?'yasno_emergency':'yasno_waiting';
      throw conflict;
    }
  }
  const content = JSON.stringify(canonicalPlan(normalized));
  const hashBytes = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(content));
  const hash = Array.from(new Uint8Array(hashBytes), x => x.toString(16).padStart(2,'0')).join('');
  const previous = await env.DB.prepare('SELECT * FROM schedule_meta WHERE singleton=1').first();
  const revision=previous?.group_id===group&&previous.content_hash===hash?previous.revision:crypto.randomUUID();
  const statements = [env.DB.prepare('DELETE FROM schedule_slots'), env.DB.prepare('DELETE FROM schedule_days')];
  statements.push(env.DB.prepare('INSERT OR IGNORE INTO schedule_revisions(id,content_hash,fetched_at,source,days_json,slots_json) VALUES(?,?,?,?,?,?)').bind(revision,hash,nowIso(),normalized.days[0]?.source??'YASNO',JSON.stringify(normalized.days),JSON.stringify(normalized.slots)));
  statements.push(env.DB.prepare("UPDATE notification_log SET canceled_at=? WHERE revision IS NOT NULL AND revision<>? AND notification_key NOT LIKE 'group-%' AND canceled_at IS NULL").bind(nowIso(),revision));
  statements.push(...inserts(env,'schedule_days',['date_local','status','source'],normalized.days.map(d=>[d.date_local,d.status,d.source])));
  statements.push(...inserts(env,'schedule_slots',['id','date_local','start_minute','end_minute','start_utc','end_utc','status','source'],normalized.slots.map(s=>[s.id,s.date_local,s.start_minute,s.end_minute,s.start_utc,s.end_utc,s.status,s.source])));
  statements.push(env.DB.prepare(`INSERT INTO schedule_meta (singleton,content_hash,fetched_at,source_updated_at,group_id,revision)
    VALUES (1,?,?,?,?,?) ON CONFLICT(singleton) DO UPDATE SET
    content_hash=excluded.content_hash,fetched_at=excluded.fetched_at,source_updated_at=excluded.source_updated_at,group_id=excluded.group_id,last_error=NULL,revision=excluded.revision`)
    .bind(hash,nowIso(),normalized.sourceUpdatedAt,group,revision));
  await refreshProvider(env,payload,statements);
  // Group revision ingestion owns one concrete change notification for all affected days.
}

async function performCron(env) {
  // A relay error must not starve independent schedule and stale checks.
  let gridFailure=false;
  try { await syncGrid(env); } catch { gridFailure=true; }
  await ensureScheduleCurrent(env,{retryMs:15*60000});
  await cancelRestoredReminders(env);
  const meta = await env.DB.prepare('SELECT * FROM schedule_meta WHERE singleton=1').first();
  const age=Date.now()-Date.parse(meta?.fetched_at);
  const fresh=!!meta&&matchesScheduleGroup(meta,defaultGroup(env))&&!meta.last_error&&age>=0&&age<30*60_000;
  if (fresh) {
    const slots=await env.DB.prepare("SELECT * FROM schedule_slots WHERE status='ScheduleApplies' ORDER BY start_utc LIMIT 336").all();
    for(const n of plannedReminders(slots.results??[])) {
      if(n.category==='planned_end'&&await restoration(env,env.YASNO_GROUP,n.slot))continue;
      await enqueueNotification(env,`reminder:${n.kind}:${n.date}:${meta.revision}:${n.slot.id}`,n.text,n.category,meta.revision,n.expires_at,{group:env.YASNO_GROUP??null,start_utc:n.slot.start_utc,end_utc:n.slot.end_utc,kind:n.kind});
    }
  }
  // Actual alerts are emitted only by Sensor transitions, never plan deviations.
  const station=gridPrimary(env);
  const staleThreshold = new Date(Date.now()-(station?GRID_TTL:900)*1000).toISOString();
  const stale = await env.DB.prepare(`SELECT * FROM device_state
    WHERE (last_observed_at<?${station?" OR last_known_state='UNKNOWN'":''})
      AND stale_notified=0 AND device_id${selectedDevice(env)?'=':'<>'}?`).bind(staleThreshold,selectedDevice(env)??GRID_ID).all();
  for (const d of stale.results ?? []) {
    const key=await staleNoticeKey(env,d);
    if(!key)continue;
    const missingAC=key.startsWith(`stale:${GRID_ID}:ac:`);
    await enqueueNotification(env,key,missingAC?'Немає даних про мережу':station?'Немає даних EcoFlow':'Немає даних Sensor','sensor');
    await env.DB.prepare('UPDATE device_state SET stale_notified=1 WHERE device_id=? AND last_observed_at=? AND last_known_state=?').bind(d.device_id,d.last_observed_at,d.last_known_state).run();
  }
  // Retry queued Telegram notifications after short outage.
  await env.DB.prepare("UPDATE notification_log SET canceled_at=? WHERE category IN ('planned_start','planned_end') AND notification_key LIKE 'reminder:%' AND canceled_at IS NULL AND (?=0 OR revision<>?)").bind(nowIso(),fresh?1:0,meta?.revision??'').run();
  await cancelInvalidPlanned(env);
  const pending = env.TELEGRAM_BOT_TOKEN && env.TELEGRAM_CHAT_ID ?
    await env.DB.prepare(`SELECT * FROM notification_log WHERE sent_at IS NULL AND canceled_at IS NULL
      AND expires_at>? AND created_at<=? AND category<>'test'
      AND coalesce(json_extract(context_json,'$.due_at'),created_at)<=?
      AND coalesce(json_extract(context_json,'$.group'),?)=? ORDER BY created_at LIMIT 10`)
      .bind(nowIso(),nowIso(),nowIso(),defaultGroup(env)??'',defaultGroup(env)??'').all() : {results:[]};
  for (const n of pending.results ?? []) {
    if(!await deliveryAllowed(env,n,n.notification_key.startsWith('power:')?await env.DB.prepare('SELECT * FROM events WHERE event_id=?').bind(n.notification_key.slice(6)).first():null))continue;
    try { await sendTelegram(env,n.notification_key,n.text); } catch { console.error('telegram_retry_failed'); }
  }
  await customReminders(env);
  if(gridFailure)throw new Error('grid_sync_failed');
}

async function cleanup(env) {
  await env.DB.batch([
    env.DB.prepare('DELETE FROM provider_group_checks WHERE checked_at<?').bind(new Date(Date.now()-32*86400_000).toISOString()),
    env.DB.prepare('DELETE FROM auth_limits WHERE expires_at<?').bind(nowIso()),
    env.DB.prepare('DELETE FROM pairing_codes WHERE expires_at<?').bind(nowIso()),
    env.DB.prepare('UPDATE viewer_sessions SET push_token=NULL WHERE push_token IS NOT NULL AND (expires_at<=? OR revoked_at IS NOT NULL)').bind(nowIso()),
    env.DB.prepare('DELETE FROM push_delivery WHERE sent_at<?').bind(new Date(Date.now()-7*86400_000).toISOString()),
    env.DB.prepare('DELETE FROM push_delivery WHERE session_hash IN (SELECT session_hash FROM viewer_sessions WHERE expires_at<=? OR revoked_at IS NOT NULL)').bind(nowIso()),
    env.DB.prepare('DELETE FROM notification_log WHERE created_at<?').bind(new Date(Date.now()-30*86400_000).toISOString())
  ]);
}

const manualCooldownMs=5*60000;
function refreshResult({outcome,at,mayBeInFlight},schedule) {
  if(outcome==='disabled')return {outcome,retry_after_s:0};
  // The primary group can succeed while the selected group is missing.
  if(schedule.state!=='FRESH'&&(!mayBeInFlight||schedule.source_error))outcome='failed';
  const remaining=Date.parse(at)+manualCooldownMs-Date.now();
  const wait=Number.isFinite(remaining)?Math.max(0,Math.min(manualCooldownMs,remaining)):manualCooldownMs;
  return {outcome,retry_after_s:Math.ceil(wait/1000)};
}

async function ensureScheduleCurrent(env,{retryMs=60000,manual=false}={}) {
  if(env.YASNO_MAPPING_VERIFIED!=='true'||!env.YASNO_REGION_ID||!env.YASNO_DSO_ID||!env.YASNO_GROUP)
    return {outcome:'disabled'};
  const meta=await env.DB.prepare('SELECT fetched_at,last_error FROM schedule_meta WHERE singleton=1').first();
  const interval=env.SCHEDULE_PROVIDER==='DTEK'?20*60000:15*60000;
  const at=nowIso(),age=Date.parse(at)-Date.parse(meta?.fetched_at);
  const sameDay=Number.isFinite(age)&&kyivDate(meta.fetched_at)===kyivDate(at);
  if(!manual&&sameDay&&!meta.last_error&&age>=0&&age<interval)return;
  // A tap bypasses the successful-check TTL, but shares the same atomic
  // lease with automatic reads, Kyiv midnight retries and cron.
  let retry=retryMs;
  if(manual)retry=manualCooldownMs;
  else if(env.SCHEDULE_PROVIDER==='DTEK')retry=!sameDay||meta.last_error?manualCooldownMs:interval;
  const before=new Date(Date.parse(at)-retry).toISOString();
  const claim=await env.DB.prepare('INSERT INTO provider_refresh_lock(singleton,last_attempt_at) VALUES(1,?) ON CONFLICT(singleton) DO UPDATE SET last_attempt_at=excluded.last_attempt_at WHERE last_attempt_at<=? RETURNING singleton').bind(at,before).first();
  if(!claim) {
    if(!manual)return;
    const lock=await env.DB.prepare('SELECT last_attempt_at FROM provider_refresh_lock WHERE singleton=1').first();
    // Until the first success there is no metadata to distinguish a failed
    // cold start from a pending request. 'recent' only reports the attempt.
    return {outcome:meta?.last_error?'failed':'recent',at:lock?.last_attempt_at,
      mayBeInFlight:!meta||meta.fetched_at<lock?.last_attempt_at};
  }
  try {
    await fetchSchedule(env);
    return {outcome:'checked',at};
  } catch(e) {
    console.warn('schedule_refresh_failed',e.reason??'provider_unavailable');
    const reason=['yasno_emergency','yasno_waiting'].includes(e.reason)?e.reason:'provider_unavailable';
    await env.DB.prepare("UPDATE schedule_meta SET last_error=? WHERE singleton=1").bind(reason).run();
    await env.DB.prepare("UPDATE provider_cache SET last_error='provider_unavailable' WHERE singleton=1").run();
    return {outcome:'failed',at};
  }
}

export default {
  async fetch(request, env) {
    const path = new URL(request.url).pathname;
    if (path === '/health' && request.method === 'GET') return json({ok:true});
    try {
      if(new URL(request.url).protocol!=='https:' && env.ALLOW_LOCAL_HTTP!=='true') return json({error:'https_required'},400);
      if (['/v1/ecoflow/studio','/v1/ecoflow/studio/live','/v1/ecoflow/studio/ac'].includes(path)) {
        return await studioRoute(request, env, json, path);
      }
      if (path.startsWith('/v1/ecoflow/') || path.startsWith('/internal/ecoflow/')) {
        return await ecoFlowRoute(request,env,json,path) ?? json({error:'not_found'},404);
      }
      if (env.ENABLE_LEGACY_VIEWER==='true' && env.VIEWER_TOKEN && env.VIEWER_TOKEN===env.DEVICE_TOKEN && authorized(request,env)) {
        return json({error:'credential_role_conflict'},503);
      }
      const deviceAuth=authorized(request,env);
      const managed=path.startsWith('/v1/viewer/')||path.startsWith('/v1/admin/');
      if(managed) return await viewerRoute(request,env);
      const viewerAllowed=request.method==='GET' && (['/v1/status','/v1/events','/v1/schedule','/v1/summary','/v1/timeline','/v1/analytics','/v1/schedule/revisions','/v1/schedule/archive','/v1/schedule/stability','/v1/energy'].includes(path)||path==='/v1/changes'||/^\/v1\/changes\/[a-zA-Z0-9-]{1,80}$/.test(path));
      let viewerAuth=viewerAllowed && (env.ENABLE_LEGACY_VIEWER==='true' && authorizedViewer(request,env));
      let viewerSession=null;
      if(!deviceAuth&&!viewerAuth&&viewerAllowed){viewerSession=await session(request,env);viewerAuth=!!viewerSession;}
      if(!deviceAuth&&!viewerAuth) {
        if(await limited(request,env))return json({error:'rate_limited'},429);
        return json({error:'unauthorized'},401);
      }
      const readEnv=viewerSession?.schedule_group&&viewerSession.schedule_group!==defaultGroup(env)?{...env,SCHEDULE_CONTEXT:{group:viewerSession.schedule_group}}:env;
      if(path==='/v1/schedule'&&request.method==='GET') {
        const cached=new URL(request.url).searchParams.get('cached')==='1';
        const manual=!cached&&request.headers.get('X-Power-Watch-Refresh')==='manual';
        if(manual&&!viewerSession)return json({error:'forbidden'},403);
        const refresh=cached?null:await ensureScheduleCurrent(env,{manual});
        const schedule=readEnv.SCHEDULE_CONTEXT?await groupSchedule(env,readEnv.SCHEDULE_CONTEXT.group):await getSchedule(env);
        if(manual)schedule.refresh=refreshResult(refresh,schedule);
        return json(await withEmergencyReferences(env,schedule));
      }
      const read=await readRoute(request,readEnv,json); if(read)return read;
      if (path === '/v1/events' && request.method === 'POST') return await receiveEvents(request,env);
      if (path === '/v1/status' && request.method === 'GET') return await status(readEnv);
      return json({error:'not_found'},404);
    } catch (e) { console.error('request_failed',e?.name??'Error'); return json({error:'internal_error'},500); }
  },
  async scheduled(_controller, env) {
    // A failed stage must surface to the scheduler without starving the
    // independent EcoFlow job or leaving already queued power alerts unsent.
    const failures=[];
    async function stage(name,work) {
      try { await work(env); }
      catch { failures.push(name);console.error(name+'_failed'); }
    }
    await Promise.all([
      stage('ecoflow_cron',runEcoFlowCron),
      (async()=>{
        await stage('cron',performCron);
        await stage('push',flushPush);
        if(env.ENERGY_NEWS_ENABLED==='true')await stage('energy',refreshEnergy);
        await stage('cleanup',cleanup);
      })()
    ]);
    if(failures.length)throw new Error('scheduled_failure:'+failures.join(','));
  }
};
