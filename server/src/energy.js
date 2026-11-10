import {kyivDate} from './schedule.js';
const NEWS_URL='https://ua.energy/novyny/';
function text(value){return value.replace(/<[^>]*>/g,'').replace(/&(#x[0-9a-f]+|#\d+|amp|quot|apos|lt|gt|nbsp|laquo|raquo|rsquo|lsquo|ndash|mdash);/gi,(_,e)=>{const map={amp:'&',quot:'"',apos:"'",lt:'<',gt:'>',nbsp:' ',laquo:'«',raquo:'»',rsquo:'’',lsquo:'‘',ndash:'–',mdash:'—'};if(e[0]!=='#')return map[e.toLowerCase()]??'';const n=e[1].toLowerCase()==='x'?parseInt(e.slice(2),16):Number(e.slice(1));return n>0&&n<=0x10ffff&&!(n>=0xd800&&n<=0xdfff)?String.fromCodePoint(n):'';}).replace(/\s+/g,' ').trim();}
export function parseOfficialNews(html,now=Date.now()) {
  if(typeof html!=='string'||html.length>1_000_000)throw Error('invalid_news');const news=[];
  for(const match of html.matchAll(/<article\b[^>]*>([\s\S]*?)<\/article>/gi)){
    const article=match[1],heading=/<h3\b[^>]*class=["'][^"']*entry-title[^"']*["'][^>]*>([\s\S]*?)<\/h3>/i.exec(article)?.[1];
    const href=/href=["']([^"']+)["']/i.exec(heading??'')?.[1],date=/<div\b[^>]*class=["']date_post["'][^>]*>\s*(\d{2})\.(\d{2})\.(\d{4})\s*<\/div>/i.exec(article);
    if(!href||!date)continue;let url;try{url=new URL(text(href));}catch{continue;}
    if(url.origin!=='https://ua.energy'||url.username||url.password||url.search||url.hash)continue;
    const published=`${date[3]}-${date[2]}-${date[1]}`,title=text(heading);
    if(title.length<5||title.length>300||!Number.isFinite(Date.parse(published))||new Date(published).toISOString().slice(0,10)!==published||published>kyivDate(new Date(now).toISOString()))continue;
    const topic=/(обмеж|відключ|споживан|енергосистем|атак.*енергет|енергет.*атак|переток|імпорт|експорт)/iu.test(title)?'system_notice':'other';
    if(!news.some(n=>n.url===url.href))news.push({title,url:url.href,published_date:published,source:'Укренерго',date_precision:'day',topic});
    if(news.length>=10)break;
  }
  if(!news.length)throw Error('invalid_news');return news.sort((a,b)=>b.published_date.localeCompare(a.published_date));
}
export async function refreshEnergy(env,now=Date.now()) {
  // Keep the existing schedule fetch ahead of optional news on the shared browser resource.
  if(env.SCHEDULE_BROWSER){const schedule=await env.DB.prepare('SELECT last_attempt_at FROM provider_refresh_lock WHERE singleton=1').first();if(schedule&&now-Date.parse(schedule.last_attempt_at)<30000)return;}
  const at=new Date(now).toISOString(),before=new Date(now-60*60000).toISOString();
  const claim=await env.DB.prepare("INSERT INTO energy_cache(source,last_attempt_at) VALUES('ukrenergo',?) ON CONFLICT(source) DO UPDATE SET last_attempt_at=excluded.last_attempt_at WHERE last_attempt_at<? RETURNING source").bind(at,before).first();if(!claim)return;
  try{let html;
    if(env.SCHEDULE_BROWSER){const r=await env.SCHEDULE_BROWSER.quickAction('content',{url:NEWS_URL,gotoOptions:{waitUntil:'domcontentloaded',timeout:6000},actionTimeout:5000,rejectResourceTypes:['image','font','media']});if(!r.ok)throw Error('browser_http_'+r.status);const value=await r.json();if(value.success!==true||typeof value.result!=='string')throw Error('invalid_news');html=value.result;}
    else {const r=await fetch(NEWS_URL,{headers:{Accept:'text/html'},redirect:'manual',signal:AbortSignal.timeout(10000)});if(!r.ok)throw Error('source_http_'+r.status);html=await r.text();}
    const news=parseOfficialNews(html,now);
    await env.DB.prepare("UPDATE energy_cache SET fetched_at=?,last_error=NULL,payload=? WHERE source='ukrenergo'").bind(at,JSON.stringify({news})).run();
  }catch(e){await env.DB.prepare("UPDATE energy_cache SET last_error=? WHERE source='ukrenergo'").bind(/^(source|browser)_http_\d{3}$/.test(e.message)?e.message:'source_unavailable').run();}
}
export async function energySnapshot(env) {
  const cached=await env.DB.prepare("SELECT * FROM energy_cache WHERE source='ukrenergo'").first();let news=[];try{news=JSON.parse(cached?.payload??'{}').news??[]}catch{}
  const state=!cached?.fetched_at?'UNAVAILABLE':cached.last_error||Date.now()-Date.parse(cached.fetched_at)>90*60000?'STALE':'FRESH';
  const sources=[{id:'ukrenergo',name:'Укренерго',url:NEWS_URL,state,checked_at:cached?.fetched_at??null,last_attempt_at:cached?.last_attempt_at??null,error:cached?.last_error??null},
    {id:'entsoe',name:'ENTSO-E Transparency',url:'https://transparency.entsoe.eu/',state:'NOT_CONFIGURED',checked_at:null},
    {id:'energy_map',name:'Energy Map',url:'https://energy-map.info/',state:'NOT_CONFIGURED',checked_at:null},
    {id:'electricity_maps',name:'Electricity Maps',url:'https://app.electricitymaps.com/docs',state:'NOT_CONFIGURED',checked_at:null}];
  return {scope:'ukraine',timezone:'Europe/Kyiv',sources,news,metrics:['load','generation','imports','exports'].map(key=>({key,state:'UNAVAILABLE',value:null,unit:'MW',series:[],source:'entsoe',published_at:null,reason:'credentials_and_coverage_not_validated'})),status_inference:null};
}
