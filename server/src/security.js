export const hash = async value => [...new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(value)))].map(x=>x.toString(16).padStart(2,'0')).join('');
export function equal(a,b) { if(!a||!b||a.length!==b.length)return false;let d=0;for(let i=0;i<a.length;i++)d|=a.charCodeAt(i)^b.charCodeAt(i);return d===0; }
export function randomToken() { return [...crypto.getRandomValues(new Uint8Array(32))].map(x=>x.toString(16).padStart(2,'0')).join(''); }
export const bearer = request => request.headers.get('Authorization')?.match(/^Bearer ([a-zA-Z0-9._-]+)$/)?.[1]??'';
export const validInstall = s => typeof s==='string' && /^[a-f\d]{8}-[a-f\d]{4}-4[a-f\d]{3}-[89ab][a-f\d]{3}-[a-f\d]{12}$/i.test(s);
export async function limited(request,env,max=30,scope='auth') {
  const minute=Math.floor(Date.now()/60000);
  const bucket=await hash(`${scope}:${request.headers.get('CF-Connecting-IP')??'local'}:${minute}`);
  const row=await env.DB.prepare(`INSERT INTO auth_limits(bucket,count,expires_at) VALUES(?,1,?)
    ON CONFLICT(bucket) DO UPDATE SET count=count+1 RETURNING count`).bind(bucket,new Date((minute+2)*60000).toISOString()).first();
  return row.count>max;
}
export async function session(request,env) {
  const token=bearer(request); if(token.length!==64)return null;
  return env.DB.prepare('SELECT * FROM viewer_sessions WHERE session_hash=? AND revoked_at IS NULL AND expires_at>?').bind(await hash(token),new Date().toISOString()).first();
}
export async function pair(body,env) {
  if(!validInstall(body?.installation_id)||typeof body.code!=='string'||body.code.length!==64)return null;
  const now=new Date().toISOString(), token=randomToken(), sessionHash=await hash(token);
  const expires=new Date(Date.now()+90*86400_000).toISOString();
  // The unique new session is also the receipt for this exact claim. If the
  // code is already spent, every statement in this batch is a no-op.
  const codeHash=await hash(body.code);
  const [inserted]=await env.DB.batch([
    env.DB.prepare(`INSERT INTO viewer_sessions(session_hash,installation_id,created_at,expires_at)
      SELECT ?,?,?,? FROM pairing_codes WHERE code_hash=? AND used_at IS NULL AND expires_at>?`)
      .bind(sessionHash,body.installation_id,now,expires,codeHash,now),
    env.DB.prepare(`UPDATE pairing_codes SET used_at=? WHERE code_hash=? AND used_at IS NULL
      AND EXISTS (SELECT 1 FROM viewer_sessions WHERE session_hash=?)`).bind(now,codeHash,sessionHash),
    env.DB.prepare(`UPDATE viewer_sessions SET revoked_at=?,push_token=NULL
      WHERE installation_id=? AND session_hash<>? AND revoked_at IS NULL
      AND EXISTS (SELECT 1 FROM viewer_sessions WHERE session_hash=?)`)
      .bind(now,body.installation_id,sessionHash,sessionHash)
  ]);
  if(inserted.meta.changes!==1)return null;
  return {token,expires_at:expires,api_version:1};
}
export const DEFAULT_PREFERENCES={power:true,power_on:true,power_off:true,planned_start:true,planned_end:true,schedule:true,sensor:true,schedule_threshold_minutes:10};
export const publicPreferences=stored=>Object.fromEntries(Object.entries(DEFAULT_PREFERENCES).map(([key,value])=>[key,stored[key]??value]));
export function validatePreferences(body) {
  return body && typeof body==='object' && !Array.isArray(body) && Object.keys(body).length>0 && Object.entries(body).every(([k,v])=>Object.hasOwn(DEFAULT_PREFERENCES,k)&&(k==='schedule_threshold_minutes'?Number.isInteger(v)&&v>=0&&v<=180:typeof v==='boolean'));
}
