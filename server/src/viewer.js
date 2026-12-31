import { hash, equal, bearer, randomToken, limited, session, pair, validatePreferences, DEFAULT_PREFERENCES,publicPreferences } from './security.js';
import { loadTimeline, loadRange, validDate, nextDate } from './analytics.js';
import { kyivDate } from './schedule.js';
import {manualImport} from './import.js';
import {metrics} from './analytics.js';
import {boundedText} from './body.js';
import {addressLookup,setLocation,selectedGroup,defaultGroup} from './locations.js';
import {activeDevices,currentSensorState} from './notification-policy.js';
import {gridPrimary, GRID_ID, GRID_TTL, selectedDevice} from './grid.js';
import {flushPush} from './push.js';
import {readChanges,readScheduleArchive,stability} from './changes.js';
import {refreshEnergy,energySnapshot} from './energy.js';
const json=(data,status=200)=>new Response(JSON.stringify(data),{status,headers:{'Content-Type':'application/json','Cache-Control':'no-store'}});
function matchesIfNoneMatch(value,etag) {
  if(!value)return false;
  // GET requires weak comparison; Cloudflare compression can add W/ to the tag.
  return value.trim()==='*'||value.split(',').some(tag=>tag.trim().replace(/^W\//,'')===etag);
}
const bodyError=e=>e.message==='payload_too_large'?json({error:'payload_too_large'},413):json({error:'invalid_json'},400);
async function body(request) {
  const raw=await boundedText(request,8192);
  return JSON.parse(raw);
}
export async function viewerRoute(request,env) {
  const path=new URL(request.url).pathname,method=request.method,now=new Date().toISOString();
  const pairing=path==='/v1/viewer/pair';
  if(await limited(request,env,pairing?10:60,pairing?'pair':'management'))return json({error:'rate_limited'},429);
  if(path==='/v1/admin/pairing-code'&&method==='POST') {
    if(!env.ADMIN_TOKEN||env.ADMIN_TOKEN===env.DEVICE_TOKEN||!equal(bearer(request),env.ADMIN_TOKEN))return json({error:'unauthorized'},401);
    const code=randomToken(),expires=new Date(Date.now()+10*60_000).toISOString();
    await env.DB.prepare('INSERT INTO pairing_codes(code_hash,expires_at) VALUES(?,?)').bind(await hash(code),expires).run();
    return json({code,expires_at:expires},201);
  }
  if(path==='/v1/admin/schedule'&&method==='POST') {
    if(!env.ADMIN_TOKEN||env.ADMIN_TOKEN===env.DEVICE_TOKEN||!equal(bearer(request),env.ADMIN_TOKEN))return json({error:'unauthorized'},401);
    try{return json(await manualImport(env,JSON.parse(await boundedText(request,65536))),201);}
    catch(e){
      if(e.message==='payload_too_large')return json({error:'payload_too_large'},413);
      if(e instanceof SyntaxError||e.message==='invalid_schedule')return json({error:'invalid_schedule'},422);
      throw e;
    }
  }
  if(path==='/v1/viewer/pair'&&method==='POST') {
    let data;try{data=await body(request);}catch(e){return bodyError(e);}
    const paired=await pair(data,env);return paired?json(paired,201):json({error:'invalid_or_expired_code'},401);
  }
  const viewer=await session(request,env);if(!viewer)return json({error:'unauthorized'},401);
  if(path==='/v1/viewer/test-push'&&method==='POST') {
    let data;try{data=await body(request);}catch(e){return bodyError(e);}
    if(!data||Array.isArray(data)||typeof data!=='object'||Object.keys(data).length)return json({error:'invalid_request'},422);
    if(!env.FCM_SERVICE_ACCOUNT)return json({error:'fcm_not_configured'},503);
    if(!viewer.push_token)return json({error:'push_not_registered'},409);
    const recent=await env.DB.prepare("SELECT n.created_at FROM notification_log n JOIN push_delivery p USING(notification_key) WHERE p.session_hash=? AND n.category='test' ORDER BY n.created_at DESC LIMIT 1").bind(viewer.session_hash).first();
    if(recent&&Date.now()-Date.parse(recent.created_at)<60000)return json({error:'rate_limited'},429);
    const key=`test:${viewer.session_hash}:${crypto.randomUUID()}`;
    await env.DB.batch([
      env.DB.prepare('INSERT INTO notification_log(notification_key,text,created_at,category,expires_at) VALUES(?,?,?,?,?)').bind(key,'Тестове сповіщення',now,'test',new Date(Date.now()+300000).toISOString()),
      env.DB.prepare('INSERT INTO push_delivery(notification_key,session_hash,next_attempt_at) VALUES(?,?,?)').bind(key,viewer.session_hash,now)
    ]);
    await flushPush(env);
    const delivered=await env.DB.prepare('SELECT sent_at,last_error FROM push_delivery WHERE notification_key=? AND session_hash=?').bind(key,viewer.session_hash).first();
    return json({queued:true,event_id:key,accepted_by_fcm:!!delivered?.sent_at&&!delivered.last_error},202);
  }
  if(path==='/v1/viewer/location'&&method==='GET')return json({group:selectedGroup(env,viewer),provider:env.SCHEDULE_PROVIDER==='DTEK'?'ДТЕК Київські електромережі · індивідуальний план':'ДТЕК Київські електромережі · YASNO',region_id:'25',dso_id:'902'});
  if(path==='/v1/viewer/location'&&method==='PATCH') {
    try{return json(await setLocation(env,viewer,(await body(request)).group));}
    catch(e){if(e instanceof SyntaxError||e.message==='payload_too_large')return bodyError(e);return json({error:e.message==='provider_unavailable'?'provider_unavailable':'invalid_group'},e.message==='provider_unavailable'?503:422);}
  }
  if(path==='/v1/viewer/address-lookup'&&method==='POST') {
    try{return json(await addressLookup(await body(request)));}
    catch(e){if(e instanceof SyntaxError||e.message==='payload_too_large')return bodyError(e);return json({error:e.message==='invalid_address'?'invalid_address':'provider_unavailable',upstream_status:e.upstream_status??null,reason:e.reason??null},e.message==='invalid_address'?422:503);}
  }
  if(path==='/v1/viewer/preferences'&&method==='GET')return json({preferences:publicPreferences(JSON.parse(viewer.preferences)),expires_at:viewer.expires_at,push_registered:!!viewer.push_token,fcm_configured:!!env.FCM_SERVICE_ACCOUNT});
  if(path==='/v1/viewer/preferences'&&method==='PATCH') {
    let data;try{data=await body(request);}catch(e){return bodyError(e);}
    if(!validatePreferences(data))return json({error:'invalid_preferences'},422);
    const updated=await env.DB.prepare(`UPDATE viewer_sessions SET preferences=json_patch(preferences,?)
      WHERE session_hash=? AND revoked_at IS NULL AND expires_at>? RETURNING preferences`)
      .bind(JSON.stringify(data),viewer.session_hash,now).first();
    return updated?json({preferences:publicPreferences(JSON.parse(updated.preferences))}):json({error:'unauthorized'},401);
  }
  if(path==='/v1/viewer/push-token'&&method==='POST') {
    let data;try{data=await body(request);}catch(e){return bodyError(e);}
    if(!data||typeof data!=='object'||Array.isArray(data))return json({error:'invalid_push_token'},422);
    if(data.local_reminders!==undefined&&typeof data.local_reminders!=='boolean')return json({error:'invalid_push_capability'},422);
    if(typeof data.token!=='string'||!/^[a-zA-Z0-9_:\-]{20,4096}$/.test(data.token))return json({error:'invalid_push_token'},422);
    await env.DB.batch([
      env.DB.prepare('UPDATE viewer_sessions SET push_token=NULL WHERE push_token=? AND session_hash<>?').bind(data.token,viewer.session_hash),
      env.DB.prepare("UPDATE viewer_sessions SET push_token=?,preferences=json_set(preferences,'$._local_scheduler',json(?)) WHERE session_hash=?").bind(data.token,JSON.stringify(data.local_reminders===true),viewer.session_hash)
    ]);return json({registered:true});
  }
  if(path==='/v1/viewer/push-token'&&method==='DELETE') {
    await env.DB.prepare('UPDATE viewer_sessions SET push_token=NULL WHERE session_hash=?').bind(viewer.session_hash).run();return json({registered:false});
  }
  if(path==='/v1/viewer/session'&&method==='DELETE') {
    await env.DB.prepare('UPDATE viewer_sessions SET revoked_at=?,push_token=NULL WHERE session_hash=?').bind(now,viewer.session_hash).run();return json({revoked:true});
  }
  return json({error:'not_found'},404);
}
export async function readRoute(request,env,respond=json) {
  if(request.method!=='GET')return null;
  const url=new URL(request.url),path=url.pathname;
  if(path==='/v1/energy'){if(env.ENERGY_NEWS_ENABLED==='true')await refreshEnergy(env);return respond(await energySnapshot(env));}
  if(path==='/v1/changes'||path.startsWith('/v1/changes/')){try{const result=await readChanges(env,url,path.startsWith('/v1/changes/')?path.slice('/v1/changes/'.length):null);return result?respond(result):respond({error:'not_found'},404);}catch(e){if(e.message.startsWith('invalid_'))return respond({error:e.message},422);throw e;}}
  if(path==='/v1/schedule/stability'){try{const v=await session(request,env),preferences={...DEFAULT_PREFERENCES,...JSON.parse(v?.preferences??'{}')};return respond(await stability(env,url,preferences.schedule_threshold_minutes));}catch(e){if(e.message.startsWith('invalid_'))return respond({error:e.message},422);throw e;}}
  if(path==='/v1/schedule/archive'){
    try {
      const archive=await readScheduleArchive(env,url);
      return archive?respond(archive):respond({error:'not_found'},404);
    } catch(e) {
      if(e.message.startsWith('invalid_'))return respond({error:e.message},422);
      throw e;
    }
  }
  if(path==='/v1/events'||path==='/v1/schedule/revisions') {
    const count=Number(url.searchParams.get('limit')??50);if(!Number.isInteger(count)||count<1||count>100)return respond({error:'invalid_limit'},422);
    let cursor=null;try{if(url.searchParams.has('cursor'))cursor=JSON.parse(atob(url.searchParams.get('cursor')));}catch{return respond({error:'invalid_cursor'},422);}
    const events=path==='/v1/events',table=events?'events':'schedule_revisions',time=events?'observed_at':'fetched_at',id=events?'event_id':'id';
    if(url.searchParams.has('cursor')&&(!Array.isArray(cursor)||cursor.length!==2||cursor.some(x=>typeof x!=='string')))return respond({error:'invalid_cursor'},422);
    const group=events?null:env.SCHEDULE_CONTEXT?.group??defaultGroup(env);
    const select=events?'*':'id,content_hash,fetched_at,source,days_json';
    const device=events?(url.searchParams.get('device_id')??selectedDevice(env)):null;
    if(device!=null&&!/^[a-zA-Z0-9_-]{1,64}$/.test(device))return respond({error:'invalid_device'},422);
    const filters=[...(group?['group_id=?']:[]),
      ...(events?[device?'device_id=?':'device_id<>?',
        'NOT EXISTS(SELECT 1 FROM grid_conflicts c WHERE c.event_id=events.event_id)']:[]),
      ...(cursor?[`(${time}<? OR (${time}=? AND ${id}<?))`]:[])];
    const sql=`SELECT ${select} FROM ${group?'group_revisions':table} ${filters.length?'WHERE '+filters.join(' AND '):''} ORDER BY ${time} DESC,${id} DESC LIMIT ?`;
    const rows=(await env.DB.prepare(sql).bind(...(group?[group]:[]),...(events?[device??GRID_ID]:[]),...(cursor?[cursor[0],cursor[0],cursor[1]]:[]),count+1).all()).results;
    const hasNext=rows.length>count; rows.splice(count);const last=rows.at(-1);
    return respond({api_version:1,[events?'events':'revisions']:rows.map(r=>events?r:{...r,days:JSON.parse(r.days_json),days_json:undefined}),next_cursor:hasNext?btoa(JSON.stringify([last[time],last[id]])):null});
  }
  if(!['/v1/timeline','/v1/analytics','/v1/summary'].includes(path))return null;
  let device=url.searchParams.get('device_id');
  if(device&&!/^[a-zA-Z0-9_-]{1,64}$/.test(device))return respond({error:'invalid_device'},422);
  if(!device)device=gridPrimary(env)?GRID_ID:((await activeDevices(env,1))[0]?.device_id??'');
  if(path==='/v1/analytics') {
    const from=url.searchParams.get('from'),to=url.searchParams.get('to');
    if(!validDate(from)||!validDate(to)||to<from||Date.parse(to)-Date.parse(from)>30*86400_000)return respond({error:'invalid_range',max_days:31},422);
    const snapshot=await loadRange(env,from,to,device),now=Date.now();
    const days=[];for(let date=from;date<=to;date=nextDate(date))days.push(await loadTimeline(env,date,device,now,snapshot));
    const segments=[];
    for(const d of days)for(const s of d.segments) {
      const p=segments.at(-1);if(p&&p.end===s.start&&p.state===s.state&&p.confidence===s.confidence)p.end=s.end;else segments.push({...s});
    }
    const total=metrics(segments);
    const comparable=days.filter(d=>d.planned_overlap_minutes!==null);
    total.planned_overlap_minutes=comparable.length?comparable.reduce((n,d)=>n+d.planned_overlap_minutes,0):null;
    total.unplanned_observed_minutes=comparable.length?comparable.reduce((n,d)=>n+d.unplanned_observed_minutes,0):null;
    return respond({api_version:1,timezone:'Europe/Kyiv',device_id:device,from,to,days,totals:total});
  }
  const date=url.searchParams.get('date')??kyivDate(new Date().toISOString());
  if(!validDate(date))return respond({error:'invalid_date'},422);
  const timeline=await loadTimeline(env,date,device);
  if(path==='/v1/summary') {
    const devices=await activeDevices(env,20);
    timeline.schedule_fresh=timeline.schedule_verified;
    timeline.devices=await Promise.all(devices.map(async d=>({device_id:d.device_id,effective_state:await currentSensorState(env,d)??'UNKNOWN',last_observed_at:d.last_observed_at,
      ...(gridPrimary(env)?{fresh_for_s:GRID_TTL}:{})})));
  }
  const serialized=JSON.stringify(timeline),etag=`"${await hash(serialized)}"`;
  if(matchesIfNoneMatch(request.headers.get('If-None-Match'),etag))return new Response(null,{status:304,headers:{ETag:etag,'Cache-Control':'private, max-age=0, must-revalidate'}});
  return new Response(serialized,{headers:{'Content-Type':'application/json',ETag:etag,'Cache-Control':'private, max-age=0, must-revalidate'}});
}
