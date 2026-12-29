import './studio.js';
import {liveMode, clock} from './telemetry.mjs';
import React, { useState, useEffect, useRef } from 'react';
import { createRoot } from 'react-dom/client';
import htm from 'htm';
const html = htm.bind(React.createElement);

/* shared animated state mix: 0 = off, 1 = on */
const mix = { v: 0, target: 0 };
const reduce = matchMedia('(prefers-reduced-motion: reduce)').matches;
function stepMix(dt) { mix.v += (mix.target - mix.v) * Math.min(1, dt * 2.2); }

/* ---------- WebGL atmosphere ---------- */
(function shader() {
  const c = document.getElementById('bg');
  const gl = c.getContext('webgl', { antialias: false, premultipliedAlpha: false });
  if (!gl) return;
  const vs = `attribute vec2 p;void main(){gl_Position=vec4(p,0.,1.);}`;
  const fs = `precision highp float;
  uniform vec2 r;uniform float t;uniform float m;
  float h(vec2 p){return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5453);}
  float n(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);
    return mix(mix(h(i),h(i+vec2(1,0)),f.x),mix(h(i+vec2(0,1)),h(i+vec2(1,1)),f.x),f.y);}
  float fbm(vec2 p){float v=0.,a=.5;for(int i=0;i<5;i++){v+=a*n(p);p=p*2.03+vec2(1.7,9.2);a*=.5;}return v;}
  void main(){
    vec2 uv=gl_FragCoord.xy/r; vec2 p=uv; p.x*=r.x/r.y;
    float sp=mix(.035,.13,m);
    vec2 q=vec2(fbm(p*1.8+vec2(0.,t*sp)),fbm(p*1.8+vec2(5.2,1.3)-t*sp));
    vec2 w=vec2(fbm(p*2.2+q*2.4+vec2(1.7,9.2)+t*sp*.6),fbm(p*2.2+q*2.4+vec2(8.3,2.8)));
    float f=fbm(p*2.+w*2.2);
    vec3 offA=vec3(.016,.02,.035),offB=vec3(.03,.13,.26),offC=vec3(.48,.86,1.);
    vec3 onA=vec3(.03,.018,.01),onB=vec3(.42,.15,.02),onC=vec3(1.,.74,.3);
    vec3 A=mix(offA,onA,m),B=mix(offB,onB,m),C=mix(offC,onC,m);
    float top=smoothstep(.05,1.05,uv.y);
    top*=mix(.75,1.,m);
    vec3 col=mix(A,B,smoothstep(.25,.85,f)*top);
    float hi=pow(smoothstep(.5,.95,f),2.5)*top*mix(.35,.9,m);
    hi*=.85+.15*sin(t*mix(1.,7.,m));
    col=mix(col,C,hi);
    float side=smoothstep(.9,.0,length((uv-vec2(.5,1.05))*vec2(1.,1.6)));
    col+=C*side*mix(.05,.12,m);
    float field=p.y*3.5+p.x*.84+.32*sin(p.x*4.8+t*.15)+.36*sin(p.y*4.2-p.x*2.3-t*.11);
    float strand=abs(fract(field*7.)-.5);
    float ridge=1.-smoothstep(.018,.112,strand);
    float edge=smoothstep(.05,.52,abs(uv.x-.5));
    float signal=pow(.5+.5*cos(field*3.+p.x*7.-t*.62),3.);
    col+=C*ridge*(.045+edge*.24)*(.42+.58*signal);
    col+=(h(gl_FragCoord.xy)-.5)*.018;
    gl_FragColor=vec4(col,1.);
  }`;
  const sh = (type, src) => { const s = gl.createShader(type); gl.shaderSource(s, src); gl.compileShader(s); return s; };
  const pr = gl.createProgram();
  gl.attachShader(pr, sh(gl.VERTEX_SHADER, vs)); gl.attachShader(pr, sh(gl.FRAGMENT_SHADER, fs));
  gl.linkProgram(pr); gl.useProgram(pr);
  const b = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, b);
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1,-1,1,-1,-1,1,1,1]), gl.STATIC_DRAW);
  const loc = gl.getAttribLocation(pr, 'p'); gl.enableVertexAttribArray(loc); gl.vertexAttribPointer(loc, 2, gl.FLOAT, false, 0, 0);
  const ur = gl.getUniformLocation(pr, 'r'), ut = gl.getUniformLocation(pr, 't'), um = gl.getUniformLocation(pr, 'm');
  const scale = 0.5;
  function resize() { c.width = Math.max(1, innerWidth * scale); c.height = Math.max(1, innerHeight * scale); gl.viewport(0, 0, c.width, c.height); }
  resize(); addEventListener('resize', resize);
  let last = performance.now(), T = 0;
  function frame(now) {
    const dt = Math.min(.05, (now - last) / 1000); last = now;
    if(!reduce) T+=dt;
    stepMix(dt);
    gl.uniform2f(ur, c.width, c.height); gl.uniform1f(ut, T + 20); gl.uniform1f(um, mix.v);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    if(!reduce || Math.abs(mix.target-mix.v)>.001) requestAnimationFrame(frame);
  }
  if(reduce) {
    mix.redraw=()=>{mix.v=mix.target;requestAnimationFrame(frame)};
    addEventListener('resize',mix.redraw);
  }
  requestAnimationFrame(frame);
})();

/* ZIP examples, accessible only while the simulation drawer is open. */
const H = (h, m = 0) => h * 60 + m;
const DATA = {
  off: {
    status: ['Світла', 'немає'],
    label: 'До відновлення за графіком',
    h: 1, m: 30,
    meta: ['Вимкнули о', '13:15', 'минуло', '1 год 15 хв'],
    volts: '0 В', hz: '— Гц',
    events: [
      { kind: 'on', label: 'Відновлення', time: '16:00', sub: 'через 1 год 30 хв' },
      { kind: 'off', label: 'Вимкнення', time: '20:00', sub: 'через 5 год 30 хв' },
    ],
    actual: [[0, H(6), 'on'], [H(6), H(8), 'off'], [H(8), H(13, 15), 'on'], [H(13, 15), H(14, 30), 'off']],
    plan: [[H(14, 30), H(16), 'off'], [H(16), H(20), 'on'], [H(20), H(23), 'off'], [H(23), H(24), 'on']],
    history: [
      { from: '13:15', to: 'зараз', dur: '1 год 15 хв', min: 75, s: 'off' },
      { from: '08:00', to: '13:15', dur: '5 год 15 хв', min: 315, s: 'on' },
      { from: '06:00', to: '08:00', dur: '2 год', min: 120, s: 'off' },
      { from: '00:00', to: '06:00', dur: '6 год', min: 360, s: 'on' },
    ],
  },
  on: {
    status: ['Світло', 'є'],
    label: 'До вимкнення за графіком',
    h: 5, m: 30,
    meta: ['Увімкнули о', '13:15', 'минуло', '1 год 15 хв'],
    volts: '228 В', hz: '50.0 Гц',
    events: [
      { kind: 'off', label: 'Вимкнення', time: '20:00', sub: 'через 5 год 30 хв' },
      { kind: 'on', label: 'Відновлення', time: '23:00', sub: 'через 8 год 30 хв' },
    ],
    actual: [[0, H(10), 'on'], [H(10), H(13, 15), 'off'], [H(13, 15), H(14, 30), 'on']],
    plan: [[H(14, 30), H(20), 'on'], [H(20), H(23), 'off'], [H(23), H(24), 'on']],
    history: [
      { from: '13:15', to: 'зараз', dur: '1 год 15 хв', min: 75, s: 'on' },
      { from: '10:00', to: '13:15', dur: '3 год 15 хв', min: 195, s: 'off' },
      { from: '00:00', to: '10:00', dur: '10 год', min: 600, s: 'on' },
    ],
  },
};
let nativePort;
window.addEventListener('message', event => {
  if (event.data==='studio' && event.ports.length===1) nativePort=event.ports[0];
});
const send = action => nativePort?.postMessage(action);
const activate = action => !action ? {} : {
  role:'button', tabIndex:0, onClick:()=>send(action), onKeyDown:e=>{
    if(e.key===' ' || e.key==='Enter'){e.preventDefault(); send(action);}
  }
};
const COLOR = { unknown: 'var(--muted)', on: 'var(--on)', off: 'var(--off)' };

/* ---------- icons ---------- */
const Bolt = () => html`<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M13 2 4 14h7l-1 8 9-12h-7l1-8z"/></svg>`;
const BoltOff = () => html`<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M13 2 4 14h7l-1 8 9-12h-7l1-8z" opacity=".55"/><path d="M3 3l18 18"/></svg>`;
const Arrow = () => html`<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 12h15M14 6l6 6-6 6"/></svg>`;
const Icon = ({ s }) => s === 'unknown' ? html`<span class="unknown-glyph">−</span>` : s === 'on' ? html`<${Bolt}/>` : html`<${BoltOff}/>`;

/* ---------- sections ---------- */
function Hero({ d, children }) {
  const NOW = d.now;
  const label = 'Доба від опівночі за годинниковою стрілкою. Суцільні дуги — покази сенсора, штрихи — графік. Зараз ' + clock(NOW) + '.';
  return html`<section class="hero">
    <div class="dial" ...${d.energy?{...activate("plan"), "aria-label":"Графік на сьогодні й завтра"}:{}}><svg viewBox="0 0 352 320" role="img" aria-label=${label}>
      <circle cx="176" cy="160" r="124" fill="var(--bg)" fill-opacity=".72" stroke="var(--line)" stroke-width="1"/>
      ${Array.from({length:144},(_,i)=>html`<line key=${i} x1="176" x2="176" y1="29" y2=${i%6===0?24:27} transform=${`rotate(${i*2.5} 176 160)`} stroke="var(--muted)" opacity=${i%6===0?.8:.4}/>`)}
      ${[...d.actual,...d.plan].map(([a,b,s],i)=>{const gap=Math.min(1,(b-a)/4);const pos=t=>[176+120*Math.sin(t*Math.PI/720),160-120*Math.cos(t*Math.PI/720)].join(' ');return html`<path key=${i} d=${`M ${pos(a+gap)} A 120 120 0 ${b-a-2*gap>720?1:0} 1 ${pos(b-gap)}`} fill="none" stroke=${COLOR[s]} stroke-width="9" stroke-dasharray=${a>=NOW?'2.6 2.3':undefined} opacity=${a>=NOW?.75:1}/>`})}
      ${Array.from({length:24},(_,i)=>html`<line key=${i} x1="176" x2="176" y1="52" y2=${i%6===0?60:55} stroke="var(--muted)" transform=${`rotate(${i*15} 176 160)`}/>`)}
      <g transform=${`rotate(${NOW/4} 176 160)`}><line x1="176" y1="26" x2="176" y2="56" stroke="var(--ink)" stroke-width="2"/><circle cx="176" cy="40" r="5" fill="var(--ink)" stroke="var(--bg)" stroke-width="2"/></g>
      <g text-anchor="middle" dominant-baseline="central" fill="var(--muted)" font-size="14"><text x="176" y="12">00</text><text x="324" y="160">06</text><text x="176" y="308">12</text><text x="28" y="160">18</text></g>
    </svg>${children || html`<div class="dial-core"><p class="countLabel">${d.label}</p><div class="count"><span class="n">${d.h}</span><span class="u">год</span><span class="n">${d.m}</span><span class="u">хв</span></div></div>`}</div>
  </section>`;
}

function Events({ d, state }) {
  const [a, b] = d.events;
  const Ev = ({ e }) => html`<div class="ev" style=${{ '--c': COLOR[e.kind] }}>
    <span class="k"><${Icon} s=${e.kind}/>${e.label}${e.tomorrow?' · завтра':''}</span>
    <span class="t">${e.time}</span>
    <span class="hidden-state">${e.sub}</span>
  </div>`;
  return html`<section class="events reveal swap" key=${'e' + state} style=${{ '--i': 4 }} aria-label="Наступні події">
    <${Ev} e=${a}/><span class="arrow"><${Arrow}/></span><${Ev} e=${b}/>
  </section>`;
}

function History({ d, state }) {
  const max = Math.max(1,...d.history.map(r => r.min));
  return html`<section class="sec reveal" style=${{ '--i': 6 }}>

    <ol class="rows swap" key=${'h' + state}>
      ${d.history.map((r, i) => html`<li ...${activate(r.start && `sensor/${r.start}`)} key=${i} class=${'row' + ((r.active ?? (i === 0)) ? ' active' : '')} style=${{ '--c': COLOR[r.s], listStyle: 'none' }}>
        <span class="ic"><${Icon} s=${r.s}/></span>
        <span class="iv">${r.from} — ${r.to}<span class="bar" style=${{ width: (r.min / max) * 100 + '%' }}></span></span>
        <span class="du">${r.dur}<small class="hidden-state">${r.s === 'unknown' ? 'Без даних' : r.s === 'on' ? 'Зі світлом' : 'Без світла'}</small></span>
      </li>`)}
    </ol>
  </section>`;
}

function demoStats(d) {
  const NOW=d.now;
  const outages = d.state==='off' ? [[H(6),H(7,30)],[H(13,15),H(16)],[H(20),H(23)]] : [[H(10),H(13)],[H(20),H(23)]];
  const elapsed=([a,b])=>Math.max(0,Math.min(b,NOW)-Math.max(0,a));
  const plannedOff=outages.reduce((sum,interval)=>sum+elapsed(interval),0);
  const stats={};
  for(const s of ['on','off']){
    const planned=s==='on'?NOW-plannedOff:plannedOff;
    const actual=d.actual.reduce((sum,i)=>sum+(i[2]===s?elapsed(i):0),0);
    stats[s]={actual,planned,diff:actual-planned};
  }
  return stats;
}

function Stats({d}) {
  const duration=n=>n==null?"—":[Math.floor(n/60)?`${Math.floor(n/60)} год`:'',n%60||!n?`${n%60} хв`:''].filter(Boolean).join(' ');
  return html`<section class="sec reveal" style=${{'--i':7}}><div class="sh"><h2>Підсумок дня</h2></div><div class="stats">${['on','off'].map(s=>{
    const {planned,actual,diff}=d.stats[s];
    return html`<div class="summary" key=${s} style=${{'--c':COLOR[s]}}><h3>${s==='on'?'Зі світлом':'Без світла'}</h3><strong>${duration(actual)}</strong><p>За графіком: ${duration(planned)}</p>${diff!=null&&html`<p style=${{marginTop:'8px',color:'var(--c)'}}>${diff?'На '+duration(Math.abs(diff))+(diff>0?' більше':' менше'):'За графіком без відхилень'}</p>`}</div>`;
  })}</div></section>`;
}

const demoChanges = [
    { was: '13:00–16:00', now: '13:15–16:00', diff: '−15 хв', kind: 'good' },
    { was: '19:00–22:00', now: '20:00–23:00', diff: 'зсув +1 год', kind: 'shift' },
  ];

function Changes({ items }) {
  if(!items?.length) return null;
  return html`<section class="sec reveal" style=${{ '--i': 8 }}>
    <div class="sh"><h2>Зміни графіка</h2></div>
    <div class="chg">
      ${items.map((it, i) => html`<div class="ch" key=${i} ...${activate(it.id && `change/${it.id}`)}>
        <s aria-label=${'Було ' + it.was}>${it.was}</s><${Arrow}/><span class="nw">${it.now}</span>
        <span class=${'diff ' + (it.kind==='bad'?'shift':it.kind)}>${it.tomorrow?'Завтра · ':''}${it.diff}</span>
      </div>`)}
    </div>
  </section>`;
}

const palettes=[['Бурштин і лід','#ffb23e','#6fd3ff'],['Мʼята й корал','#70e2ba','#ff937f'],['Лимон і лаванда','#ebdb73','#bdabf5'],['Персик і нефрит','#ffb89b','#68d8c0'],['Троянда й сапфір','#ff9ec2','#88acff']];
const Studio=window.createStudio({html,Hero,useEffect,useRef,useState,reduce});
function App({live}) {
  const palette=live.palette;
  const [demo, simulate]=useState(false);
  const [mode,setMode]=useState(0), [load,setLoad]=useState(420), [soc,setSoc]=useState(68);
  const [reserve,setReserve]=useState(5);
  const state=demo ? (mode===0?'off':'on') : live.state;
  useEffect(() => { mix.target = state === 'on' ? 1 : state==='off'?0:.5; mix.redraw?.(); }, [state]);
  const [telemetry,setTelemetry]=useState(true),[schedule,setSchedule]=useState(true);
  const d = demo ? {
    ...DATA[state],state,now:H(14,30),sensorTime:'14:30',scheduleTime:schedule?'14:25':null,
    ...(schedule?{}:{plan:[],events:[]})
  } : live;
  if(demo){d.stats=demoStats(d);d.changes=demoChanges;}
  const settings=demo ? {mode,load,soc,reserve,telemetry} : liveMode(live.energy);
  return html`<div style=${{'--on':palettes[palette][1],'--off':palettes[palette][2]}}>
    <aside class="simulator studio" data-mode=${settings.mode} aria-label="Симуляція"><details onToggle=${e=>simulate(e.currentTarget.open)}><summary>Симуляція</summary>
      <div class="modes" role="group" aria-label="Режим EcoFlow">${['Розряд','Заряд','Очікування','100%'].map((name,i)=>html`<button key=${name} aria-pressed=${mode===i} onClick=${()=>{if(mode!==i){setMode(i);setSoc([68,69,95,100][i])}}}>${name}</button>`)}</div>
      <div class="sliders">${mode===0&&html`<label>Споживання <b>${load} Вт</b><input id="load" type="range" min="0" max="3000" step="1" value=${load} onInput=${e=>setLoad(+e.target.value)}/></label>`}<label>Заряд <b>${soc}%</b><input id="capacity" type="range" min="0" max="100" value=${soc} onInput=${e=>{const n=+e.target.value;setSoc(n);if(mode&&n===100)setMode(3);else if(mode===3)setMode(1)}}/></label>${mode===0&&html`<label>Резерв <b>${reserve}%</b><input id="reserve" type="range" min="0" max="50" value=${reserve} onInput=${e=>setReserve(+e.target.value)}/></label>`}</div>
      <div class="availability"><label><input type="checkbox" checked=${telemetry} onChange=${e=>setTelemetry(e.target.checked)}/>Телеметрія</label><label><input type="checkbox" checked=${schedule} onChange=${e=>setSchedule(e.target.checked)}/>Графік</label></div>
    </details></aside>
    <main class="app" data-state=${state}>
    <${Studio} key=${demo?"simulation":"viewer"} ...${{...settings,d,now:d.now,palette}}/>
    ${d.events.length===2&&html`<${Events} d=${d} state=${state}/>`}
    ${d.history.length>0&&html`<${History} d=${d} state=${state}/>`}
    ${(demo?schedule:d.schedule)&&html`<${Stats} d=${d}/>`}
    ${(demo?schedule:true)&&html`<${Changes} items=${d.changes}/>`}
    <div class="palettes" role="group" aria-label="Акцентні кольори">${palettes.map(([name,a,b],i)=>html`<button key=${name} aria-label=${name} title=${name} aria-pressed=${i===palette} onClick=${()=>send(`palette/${i}`)} style=${{'--a':a,'--b':b}}><i aria-hidden="true"></i></button>`)}</div>
    <footer class="reveal" style=${{ '--i': 9 }} ...${activate('radius')} aria-label="Сенсор і графік. Налаштування Garmin Radius">Сенсор ${d.sensorTime??'—'} ${(demo?schedule:true)&&html`<i></i> Графік ${d.scheduleTime??'—'}`}</footer>
  </main></div>`;
}

const root = createRoot(document.getElementById('root'));
window.renderStudio = live => root.render(html`<${App} live=${live}/>`);
