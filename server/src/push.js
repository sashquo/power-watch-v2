import {smartChange} from './smart-message.js';
import {cancelRestoredReminders} from './restoration.js';
import { DEFAULT_PREFERENCES } from './security.js';
import {pushMessage} from './push-message.js';
import {deliveryAllowed,cancelInvalidPlanned} from './notification-policy.js';
import {actualContext} from './actual-context.js';
import {selectedGroup} from './locations.js';
import {gridPrimary,GRID_TTL} from './grid.js';
let cached=null;
const base64url=bytes=>btoa(String.fromCharCode(...new Uint8Array(bytes))).replaceAll('+','-').replaceAll('/','_').replaceAll('=','');
export async function accessToken(env) {
  const account=JSON.parse(env.FCM_SERVICE_ACCOUNT??'{}');
  if(!account.client_email||!account.private_key||!account.project_id) throw new Error('fcm_not_configured');
  if(cached?.email===account.client_email && cached.expires>Date.now()+60000)return {token:cached.token,project:account.project_id};
  const now=Math.floor(Date.now()/1000), enc=new TextEncoder();
  const head=base64url(enc.encode(JSON.stringify({alg:'RS256',typ:'JWT'})));
  const payload=base64url(enc.encode(JSON.stringify({iss:account.client_email,scope:'https://www.googleapis.com/auth/firebase.messaging',aud:'https://oauth2.googleapis.com/token',iat:now,exp:now+3600})));
  const keyBytes=Uint8Array.from(atob(account.private_key.replace(/-----[^-]+-----/g,'').replace(/\s/g,'')),c=>c.charCodeAt(0));
  const key=await crypto.subtle.importKey('pkcs8',keyBytes,{name:'RSASSA-PKCS1-v1_5',hash:'SHA-256'},false,['sign']);
  const sig=await crypto.subtle.sign('RSASSA-PKCS1-v1_5',key,enc.encode(`${head}.${payload}`));
  const res=await fetch('https://oauth2.googleapis.com/token',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:new URLSearchParams({grant_type:'urn:ietf:params:oauth:grant-type:jwt-bearer',assertion:`${head}.${payload}.${base64url(sig)}`}),signal:AbortSignal.timeout(10000)});
  if(!res.ok)throw new Error(`oauth_http_${res.status}`);
  const value=await res.json();
  if(!value.access_token)throw new Error('oauth_invalid_response');
  cached={email:account.client_email,token:value.access_token,expires:Date.now()+value.expires_in*1000};
  return {token:value.access_token,project:account.project_id};
}
export async function queuePush(env,key) {
  await env.DB.prepare(`INSERT OR IGNORE INTO push_delivery(notification_key,session_hash,next_attempt_at)
    SELECT ?,session_hash,? FROM viewer_sessions WHERE revoked_at IS NULL AND expires_at>? AND push_token IS NOT NULL`).bind(key,new Date().toISOString(),new Date().toISOString()).run();
}
export async function flushPush(env) {
  if(!env.FCM_SERVICE_ACCOUNT)return;
  await cancelRestoredReminders(env);
  await cancelInvalidPlanned(env);
  const now=new Date().toISOString();
  const pending=(await env.DB.prepare(`SELECT p.*,n.text,n.category,n.created_at AS notice_created_at,n.revision AS schedule_revision,n.expires_at,n.canceled_at,n.context_json,v.push_token,v.preferences,v.schedule_group
    FROM push_delivery p JOIN notification_log n USING(notification_key) JOIN viewer_sessions v USING(session_hash)
    WHERE p.sent_at IS NULL AND p.next_attempt_at<=? AND (p.lease_until IS NULL OR p.lease_until<?)
    AND (n.category='power' OR NOT EXISTS (
      SELECT 1 FROM push_delivery other JOIN notification_log high USING(notification_key)
      WHERE other.session_hash=p.session_hash AND other.sent_at IS NULL AND high.category='power'
        AND high.canceled_at IS NULL AND other.lease_until>=?))
    AND v.revoked_at IS NULL AND v.expires_at>? ORDER BY CASE n.category WHEN 'power' THEN 0 WHEN 'schedule' THEN CASE WHEN json_extract(n.context_json,'$.urgent')=1 THEN 1 ELSE 3 END WHEN 'planned_start' THEN 2 WHEN 'planned_end' THEN 2 ELSE 4 END,p.next_attempt_at LIMIT 30`).bind(now,now,now,now).all()).results;
  const deferred = new Set();
  for(const p of pending) {
    if (deferred.has(p.session_hash) && p.category!=='power') continue;
    const decision=(reason)=>console.info(JSON.stringify({type:'push_decision',category:p.category,reason,created_at:p.notice_created_at,revision:p.schedule_revision,attempt_at:new Date().toISOString(),attempts:p.attempts}));
    const prefs={...DEFAULT_PREFERENCES,...JSON.parse(p.preferences)};
    const powerId=p.notification_key.startsWith('power:')?p.notification_key.slice(6):null;
    const event=powerId?await env.DB.prepare('SELECT * FROM events WHERE event_id=?').bind(powerId).first():null;
    const powerEnabled=!event||prefs[event.state==='POWER_ON'?'power_on':'power_off'];
    if(p.category==='schedule'&&p.context_json){let c;try{c=JSON.parse(p.context_json)}catch{}
      if(c?.group&&c.group!==selectedGroup(env,p)) {
        await env.DB.prepare("UPDATE push_delivery SET sent_at=?,last_error='location_changed' WHERE notification_key=? AND session_hash=? AND sent_at IS NULL")
          .bind(now,p.notification_key,p.session_hash).run();
        continue;
      }
      if(c?.diff){const smart=smartChange(c.diff,prefs.schedule_threshold_minutes);const text=smart?smart.title:null;if(!text){console.info(JSON.stringify({type:'push_decision',category:'schedule',reason:'below_threshold',at:new Date().toISOString()}));await env.DB.prepare("UPDATE push_delivery SET sent_at=?,last_error='below_threshold' WHERE notification_key=? AND session_hash=?").bind(now,p.notification_key,p.session_hash).run();continue;}p.text=text;}
    }
    if(p.canceled_at || (p.expires_at&&p.expires_at<=now) || !p.push_token || (p.category!=='test'&&!prefs[p.category]) || !powerEnabled || !await deliveryAllowed(env,p,event)) {
      decision(p.canceled_at?'superseded':p.expires_at&&p.expires_at<=now?'event_expired':!powerEnabled||!prefs[p.category]?'user_disabled':'sensor_or_schedule_invalid');
      await env.DB.prepare('UPDATE push_delivery SET sent_at=?,last_error=? WHERE notification_key=? AND session_hash=?').bind(now,'suppressed',p.notification_key,p.session_hash).run(); continue;
    }
    const claimTime=Date.now(),claimAt=new Date(claimTime).toISOString();
    const lease=new Date(claimTime+60000).toISOString();
    const claim=await env.DB.prepare(`UPDATE push_delivery SET lease_until=?,attempts=attempts+1 WHERE notification_key=? AND session_hash=?
      AND sent_at IS NULL AND next_attempt_at<=? AND (lease_until IS NULL OR lease_until<?)
      AND (?='power' OR NOT EXISTS (
        SELECT 1 FROM push_delivery other JOIN notification_log high USING(notification_key)
        WHERE other.session_hash=push_delivery.session_hash AND other.sent_at IS NULL AND high.category='power'
          AND high.canceled_at IS NULL AND other.lease_until>=?)) RETURNING attempts`)
      .bind(lease,p.notification_key,p.session_hash,claimAt,claimAt,p.category,claimAt).first();
    if(!claim){
      // A concurrent dispatcher won this power alert. Leave lower-priority
      // pushes for that dispatcher instead of overtaking it during OAuth.
      if (p.category==='power') deferred.add(p.session_hash);
      decision('duplicate');continue;
    }
    try {
      const auth=await accessToken(env);
      if(event)p.actual_info=await actualContext(env,event,p.schedule_group);
      if(!await deliveryAllowed(env,p,event)) {
        await env.DB.prepare("UPDATE push_delivery SET sent_at=?,lease_until=NULL,last_error='suppressed' WHERE notification_key=? AND session_hash=?").bind(new Date().toISOString(),p.notification_key,p.session_hash).run();continue;
      }
      const current=await env.DB.prepare('SELECT preferences,push_token,revoked_at,expires_at,schedule_group FROM viewer_sessions WHERE session_hash=?').bind(p.session_hash).first();
      const latestPrefs={...DEFAULT_PREFERENCES,...JSON.parse(current?.preferences??'{}')};
      if(!current||current.schedule_group!==p.schedule_group||current.revoked_at||Date.parse(current.expires_at)<=Date.now()||current.push_token!==p.push_token||(p.category!=='test'&&!latestPrefs[p.category])||(event&&!latestPrefs[event.state==='POWER_ON'?'power_on':'power_off'])||(p.category==='schedule'&&JSON.parse(p.context_json??'null')?.diff&&!smartChange(JSON.parse(p.context_json).diff,latestPrefs.schedule_threshold_minutes))){await env.DB.prepare("UPDATE push_delivery SET sent_at=?,lease_until=NULL,last_error='user_disabled' WHERE notification_key=? AND session_hash=?").bind(new Date().toISOString(),p.notification_key,p.session_hash).run();continue;}
      Object.assign(prefs,latestPrefs);
      // Account for time already spent waiting in D1 or OAuth. FCM's own
      // retry queue must not keep an AC change alive past its evidence.
      if(event&&gridPrimary(env)) {
        const cutoff=Date.parse(event.observed_at)+GRID_TTL*1000;
        p.expires_at=new Date(p.expires_at?Math.min(cutoff,Date.parse(p.expires_at)):cutoff).toISOString();
      }
      // A restoration/revision may arrive while OAuth is in flight. Recheck before handing off to FCM.
      if(p.category.startsWith('planned')||p.category==='schedule') {
        const latest=await env.DB.prepare('SELECT canceled_at,expires_at FROM notification_log WHERE notification_key=?').bind(p.notification_key).first();
        if(!latest||latest.canceled_at||(latest.expires_at&&Date.parse(latest.expires_at)<=Date.now())) {
          await env.DB.prepare("UPDATE push_delivery SET sent_at=?,lease_until=NULL,last_error='suppressed' WHERE notification_key=? AND session_hash=?").bind(new Date().toISOString(),p.notification_key,p.session_hash).run();continue;
        }
      }
      const res=await fetch(`https://fcm.googleapis.com/v1/projects/${encodeURIComponent(auth.project)}/messages:send`,{
        method:'POST',headers:{Authorization:`Bearer ${auth.token}`,'Content-Type':'application/json'},signal:AbortSignal.timeout(12000),
        body:JSON.stringify(pushMessage(p,event,prefs))});
      console.info(JSON.stringify({type:'push_decision',category:p.category,decision:res.ok?'sent':'fcm_error',status:res.status,attempt:claim.attempts,at:new Date().toISOString()}));
      if(!res.ok) {
        const body=await res.json().catch(()=>({}));
        const unregistered=body.error?.details?.some(d=>d.errorCode==='UNREGISTERED');
        if(unregistered) {
          // Compare the token to avoid deleting a concurrently refreshed registration.
          await env.DB.prepare('UPDATE viewer_sessions SET push_token=NULL WHERE session_hash=? AND push_token=?').bind(p.session_hash,p.push_token).run();
          await env.DB.prepare('UPDATE push_delivery SET sent_at=?,last_error=? WHERE notification_key=? AND session_hash=?').bind(now,'unregistered',p.notification_key,p.session_hash).run();continue;
        }
        throw new Error(`fcm_http_${res.status}`);
      }
      await env.DB.prepare('UPDATE push_delivery SET sent_at=?,lease_until=NULL,last_error=NULL WHERE notification_key=? AND session_hash=?').bind(now,p.notification_key,p.session_hash).run();
    } catch(e) {
      await env.DB.prepare('UPDATE push_delivery SET lease_until=NULL,last_error=?,next_attempt_at=? WHERE notification_key=? AND session_hash=?').bind(e.message.startsWith('fcm_http_')?e.message:'delivery_failed',new Date(Date.now()+Math.min(3600_000,2**Math.min(claim.attempts,10)*15000)).toISOString(),p.notification_key,p.session_hash).run();
    }
  }
}
