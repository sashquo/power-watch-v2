import test from 'node:test';import assert from 'node:assert/strict';import {TestDB} from './database.js';
import {parseOfficialNews,refreshEnergy,energySnapshot} from '../src/energy.js';
const now=Date.parse('2026-10-18T12:00:00Z');
const article=(url='https://ua.energy/test-news/',date='18.10.2026')=>`<article><h3 class="ultimate-layouts-title entry-title"><a href="${url}">TEST повідомлення &amp; дані</a></h3><div class="date_post">${date}</div></article>`;
test('Official metadata is attributed, day precision is preserved, unsafe links/future dates rejected',()=>{
  const n=parseOfficialNews(article(),now)[0];assert.equal(n.published_date,'2026-10-18');assert.equal(n.date_precision,'day');assert.equal(n.title,'TEST повідомлення & дані');assert.ok(!Object.hasOwn(n,'published_at'));
  for(const html of [article('https://attacker.test/'),article('javascript:alert(1)'),article('https://ua.energy/test','19.10.2026'),'<html>challenge</html>'])assert.throws(()=>parseOfficialNews(html,now),/invalid_news/);
});
test('Failed source never replaces last good metadata or invents a live energy metric',async()=>{
  const e={DB:new TestDB()},prior=globalThis.fetch;let calls=0;globalThis.fetch=async()=>{calls++;return new Response(article());};
  try{await refreshEnergy(e,now);await refreshEnergy(e,now+1000);assert.equal(calls,1);const state=await energySnapshot(e);assert.equal(state.news.length,1);assert.ok(state.metrics.every(m=>m.value===null&&m.series.length===0&&m.state==='UNAVAILABLE'));assert.equal(state.status_inference,null);assert.ok(state.sources.filter(s=>s.id!=='ukrenergo').every(s=>s.state==='NOT_CONFIGURED'));
    globalThis.fetch=async()=>new Response('blocked',{status:403});await refreshEnergy(e,now+61*60000);const stale=await energySnapshot(e);assert.equal(stale.sources[0].state,'STALE');assert.equal(stale.news.length,1);assert.equal(stale.sources[0].error,'source_http_403');
  }finally{globalThis.fetch=prior;}
});
test('Missing news and keys are unavailable, not zero or a synthesized crisis score',async()=>{
  const s=await energySnapshot({DB:new TestDB()});assert.equal(s.sources[0].state,'UNAVAILABLE');assert.equal(s.news.length,0);assert.equal(s.metrics[0].value,null);
});
test('Ordinary browser binding uses the fixed official page; challenge/rate failure is not accepted as news',async()=>{
  const e={DB:new TestDB(),SCHEDULE_BROWSER:{quickAction:async(action,options)=>{assert.equal(action,'content');assert.equal(options.url,'https://ua.energy/novyny/');assert.equal(options.cookies,undefined);return Response.json({success:true,result:article().replace('TEST повідомлення','TEST обмеження')});}}};
  await refreshEnergy(e,now);const state=await energySnapshot(e);assert.equal(state.news[0].topic,'system_notice');
  e.SCHEDULE_BROWSER.quickAction=async()=>new Response('rate limited',{status:429});await refreshEnergy(e,now+61*60000);const stale=await energySnapshot(e);assert.equal(stale.news.length,1);assert.equal(stale.sources[0].error,'browser_http_429');
});
