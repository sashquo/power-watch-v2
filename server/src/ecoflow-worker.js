import {ecoFlowRoute, runEcoFlowCron} from './ecoflow-service.js';
import {viewerRoute} from './viewer.js';

const json = (body, status = 200) => new Response(JSON.stringify(body), {
  status, headers: {'Content-Type':'application/json; charset=utf-8', 'Cache-Control':'no-store'}
});

// Isolate relay deployments from the Sensor, push delivery and schedule refresh.
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === '/health' && request.method === 'GET') return json({ok:true});
    if (url.protocol !== 'https:' && env.ALLOW_LOCAL_HTTP !== 'true') return json({error:'https_required'},400);
    try {
      if (['/v1/admin/pairing-code', '/v1/viewer/pair', '/v1/viewer/session'].includes(url.pathname)) {
        return await viewerRoute(request, env);
      }
      const response = await ecoFlowRoute(request, env, json, url.pathname);
      return response ?? json({error:'not_found'},404);
    } catch {
      console.error('ecoflow_request_failed');
      return json({error:'internal_error'},500);
    }
  },
  async scheduled(_controller, env) {
    await runEcoFlowCron(env);
    const now = new Date().toISOString();
    await env.DB.batch([
      env.DB.prepare('DELETE FROM auth_limits WHERE expires_at<?').bind(now),
      env.DB.prepare('DELETE FROM pairing_codes WHERE expires_at<?').bind(now)
    ]);
  }
};
