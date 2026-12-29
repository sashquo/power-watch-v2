import { chartGeometry, minuteSeries } from './telemetry.mjs';
window.createStudio=({html,Hero,useEffect,useRef,useState,reduce})=>{
 const duration=n=>n==null?'—':n<1?'менше 1 хв':[n>=60?`${Math.floor(n/60)} год`:'',n%60?`${n%60} хв`:''].filter(Boolean).join(' ');
 const clock=m=>[Math.floor(m/60)%24,m%60].map(n=>String(n).padStart(2,'0')).join(':');
 function Liquid({soc,mode,palette,state}){
  const ref=useRef(null);
  useEffect(()=>{
   const el=ref.current,ctx=el.getContext('2d');let frame;
   function draw(t){const col=getComputedStyle(el).color;ctx.clearRect(0,0,400,400);const phase=t*(mode===2?.0004:.0017)*(mode===1?-1:1),level=400-soc*4;
    for(let j=0;j<3;j++){
     ctx.beginPath();for(let x=0;x<=400;x+=2)ctx.lineTo(x,level+Math.sin(x*.017+phase+j*2)*(mode===2?3:12)+6*Math.sin(.03*x-phase+j));
     ctx.strokeStyle=col;ctx.globalAlpha=.84;ctx.lineWidth=2;ctx.stroke();ctx.lineTo(400,400);ctx.lineTo(0,400);ctx.closePath();const fill=ctx.createLinearGradient(0,level,0,400);fill.addColorStop(0,col);fill.addColorStop(.5,'transparent');fill.addColorStop(1,col);ctx.globalAlpha=.39;ctx.fillStyle=fill;ctx.fill();
    }
    if(mode!==2)for(let i=0;i<40;i++){const y=(i*113+t*(mode===1?-.047:.022)%400+400)%400;if(y<level+12)continue;ctx.globalAlpha=.3+.25*Math.sin(i+t*.002);ctx.fillStyle=col;ctx.beginPath();ctx.arc((i*173)%400,y,1+i%3*.6,0,7);ctx.fill()}
    if(!reduce)frame=requestAnimationFrame(draw)
   }draw(0);return()=>cancelAnimationFrame(frame)
  },[mode,soc,palette,state]);return html`<canvas class="water" width="400" height="400" ref=${ref} aria-hidden="true"/>`
 }
 const capacity=2048,efficiency=.9,idle=12,input=1800,maxPower=3000;
 function series(charging,soc,load,now){
  let charge=soc;const rows=[];
  for(let i=0;i<=60&&charge<=100&&charge>=0;i++){
   const watts=!i?(charging?input:load):Math.min(maxPower,Math.round(charging?input*(1+.025*Math.sin(i*.6)-.12*Math.exp(-((i-20)**2)/9)):load*(1+.13*Math.sin(i*.68)-.09*Math.sin(i*.25))+450*Math.exp(-((i-21)**2)/4)+280*Math.exp(-((i-48)**2)/8)));
   rows.unshift({time:clock(now-i),watts,soc:+charge.toFixed(1)});
   charge+=(charging?-watts*efficiency:(watts+idle)/efficiency)*100/(capacity*60);
  }return rows
 }
 function glyph(type){
  const shapes={power:'M14 2 4 14h7l-1 8 10-12h-7z',timer:'M9 2h6 M12 5a8.5 8.5 0 1 0 .01 0 M12 9v4l3 2 M19 7l1.5-1.5',battery:'M4 6h14q2 0 2 2v8q0 2-2 2H4q-2 0-2-2V8q0-2 2-2 M23 10v4 M6 10v4 M10 10v4',plus:'M4 12h16 M12 4v16',minus:'M4 12h16',avg:'M2 14q5-9 10-3t10-2',peak:'M2 17h5l5-12 5 12h5',charge:'M12 21V4m-7 7 7-7 7 7'};
  return html`<svg aria-hidden="true" width="19" height="19" viewBox="0 0 24 24" fill=${type==='power'?'currentColor':'none'} stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" strokeLinecap="round"><path d=${shapes[type]}/></svg>`
 }
 function Metrics({watts,minutes,charging=false,live=false}){
  return html`<div class="readings"><div><span>${glyph('power')}${charging?(live?'Вхід':'Заряджання'):'Споживання'}</span><strong>${watts??'—'} <small>Вт</small></strong></div><div><span>${glyph('timer')}${charging?'Зарядиться за':'Вистачить на'}</span><strong class=${minutes>=600||minutes<1?'extended':''}>${duration(minutes).split(' ').map((s,i)=>/^\d+$/.test(s)?s+' ':html`<small key=${i}>${s} </small>`)}</strong></div></div>`
 }
 function History({charging,soc,load,now,energy}){
  const [battery,setBattery]=useState(false),[cursor,select]=useState(null);
  const rows=energy?minuteSeries(energy.items,charging):series(charging,soc,load,now);
  const n=Math.max(0,rows.length-1);
  const temperature=energy?energy.current?.battery_temperature_c:(charging?36:32);
  const values=rows.map(r=>battery?r.soc:r.watts);
  const {points,top,bottom,line,area,dots,average,peak}=chartGeometry(values,battery,maxPower);
  const index=cursor===null?null:Math.min(n,cursor);
  const unit=battery?'%':' Вт',name=battery?'Заряд':charging?(energy?'Вхід':'Заряджання'):'Споживання';
  const read=i=>rows[i]?`${rows[i].time} · ${values[i]??'—'}${unit}`:'—';
  const delta=values[n]!=null&&values[0]!=null?+(values[n]-values[0]).toFixed(1):null;
  return html`<section class="historyMini" aria-label="Історія EcoFlow">
   <div class="chartHead">${index===null?(!n&&html`<span>Ще немає історії</span>`):html`<output>${read(index)}</output>`}<span class="temp" aria-label=${`Температура батареї ${temperature??'—'} °C`}><svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" aria-hidden="true"><path d="M9 13V5a3 3 0 0 1 6 0v8a5 5 0 1 1-6 0Z M12 9v8"/><circle cx="12" cy="17" r="1"/></svg>${temperature??'—'}°C</span>
   <div class="tabs" role="group" aria-label="Одиниці графіка">${['Вт','%'].map((s,i)=>html`<button key=${s} disabled=${!n} aria-label=${i?'Заряд, %':charging?'Заряджання, Вт':'Споживання, Вт'} aria-pressed=${battery===!!i} onClick=${()=>setBattery(!!i)}>${s}</button>`)}</div></div>
   ${n>0&&html`<div class="plot" style=${{color:battery?'var(--ink)':'var(--power)'}}>
   <div class="valueTicks" aria-hidden="true">${[top,(top+bottom)/2,bottom].map(value=>html`<span key=${value}>${String(value).replace('.',',')}</span>`)}</div>
   <svg key=${name} aria-hidden="true" viewBox="0 0 300 76" preserveAspectRatio="none"><defs><linearGradient id="shade" x1="0" y1="0" x2="0" y2="1"><stop stopColor="currentColor" stopOpacity=".28"/><stop offset="1" stopColor="currentColor" stopOpacity="0"/></linearGradient></defs><path class="area" d=${area} fill="url(#shade)"/><path class="curve" pathLength="1" d=${line} stroke="currentColor" strokeWidth="2.2" vectorEffect="non-scaling-stroke" strokeLinejoin="round" fill="none"/>${dots.map(([x,y])=>html`<circle key=${x} cx=${x} cy=${y} r="2" fill="currentColor"/>`)}${points[index]&&html`<g><line x1=${points[index][0]} x2=${points[index][0]} y1="0" y2="76" stroke="currentColor" opacity=".65"/></g>`}</svg>${points[index]&&html`<i aria-hidden="true" class="point" style=${{left:points[index][0]/3+'%',top:points[index][1]/76*100+'%'}}/>`}
   <input type="range" aria-label=${name+' за '+n+' хв'} min="0" max=${n} value=${index??n} aria-valuetext=${read(index??n)} onFocus=${()=>select(prev=>prev??n)} onInput=${e=>select(+e.target.value)} onPointerDown=${e=>{const box=e.currentTarget.getBoundingClientRect();select(Math.max(0,Math.min(n,Math.round(n*(e.clientX-box.left)/box.width))))}} onKeyDown=${e=>{if(e.key==='Escape')e.currentTarget.blur()}} onBlur=${e=>{if(!e.relatedTarget?.closest('.tabs'))select(null)}}/>
   </div>
   <div class="axis"><span>${rows[0].time}</span>${n>2&&html`<span>${rows[Math.round(n/2)].time}</span>`}<span>${rows[n].time}</span></div>
   <div class="averages">${battery?html`<span>${glyph('battery')}Зміна заряду</span><b>${delta>0?'+':''}${delta??'—'} в. п.</b>`:html`<span>${glyph('avg')}Сер. <b>${average??"—"} Вт</b></span><span>${glyph('peak')}Пік <b>${peak??"—"} Вт</b></span>`}</div>`}</section>`
 }
 function Budget({load,soc,reserve,minutes,now,live,sample,etaClock}){
  // Use the device's own time estimate to infer the usable budget at this load.
  // The mock's 5% cutoff is a simulation setting only.
  const report=sample?.discharge_remaining_min;
  const wh=live ? (report!=null && load!=null ? report*(load+idle)/60 : null) : (soc-reserve)*capacity*efficiency/100;
  const runtime=live?report:wh*60/(load+idle),known=minutes>0 && wh!=null && runtime>0;
  const limit=known?Math.min(maxPower,Math.floor(wh*60/minutes-idle)):null;
  const short=known && (live ? minutes>runtime : limit<load);
  const delta=known ? (short?Math.floor(limit-load):Math.max(0,Math.floor(limit-load))) : null;
  const remaining=!known ? null : live ? Math.max(0,Math.min(soc,soc*(1-minutes/runtime)))
    : soc-(load+idle)*minutes*100/(60*capacity*efficiency);
  return html`<div class="budget" data-short=${short}>
   <${Metrics} watts=${load} minutes=${runtime==null?null:Math.floor(runtime)}/>
   ${known&&html`<div class="forecast" aria-live="polite"><div>${glyph('battery')}${short?`До ${etaClock??clock(now+minutes)} бракує`:`О ${etaClock??clock(now+minutes)} залишиться`}<b>${short?duration(Math.ceil(minutes-runtime)):Math.round(remaining)+'%'}</b></div><div>${glyph(short?'minus':'plus')}${limit<0?'Навіть без навантаження не вистачить':delta===0?'Без запасу':short?'Зменшити на':'Можна додати'}${limit>=0&&delta!==0&&html`<b>${Math.abs(delta)} Вт</b>`}</div></div>`}
  </div>`
 }
 return function Studio({mode,load,soc,d,reserve,telemetry,now,palette,live=false,sample}){
  const off=live?d.state==='off':mode===0,charging=mode===1,stopped=!live&&off&&soc<=reserve,full=live?sample?.charge_remaining_min:Math.ceil((100-soc)*capacity*.6/(input*efficiency));
  const time=d.events.find(e=>e.kind===(off?'on':'off'))?.time;
  const delay=live?d.eta:time?Number(time.slice(0,2))*60+Number(time.slice(3))-now:null;
  const volts=live&&sample?.ac_input_voltage_v!=null?sample.ac_input_voltage_v+' В':d.volts;
  const hz=live&&sample?.ac_input_frequency_hz!=null?sample.ac_input_frequency_hz+' Гц':d.hz;
  const grid=[volts,hz?.replace('.0 ',' ')].filter(v=>v&&!v.includes('—')).join(' · ');
  return html`<section class="studio" data-mode=${mode===3?2:mode}>
   ${!off&&grid&&html`<div class="mains" style=${{textAlign:'center',margin:0}}>${grid}</div>`}
   <h1 class="status">${d.status[0]} <em>${d.status[1]}</em></h1>
   <div class="eta">${delay>0?html`${off?'Буде через':'Вимкнуть через'}<b>${duration(delay)}</b>`:d.awaitingSensor?'Чекаємо на сенсор':d.delay>0?html`Затримка<b>${duration(d.delay)}</b>`:d.schedule?(d.state==='unknown'?'Немає даних сенсора':'Без змін за графіком'):'Графік недоступний'}</div>
   <div class="scene" key=${mode}><${Hero} d=${d}><div class="battery sphere">${telemetry&&html`<${Liquid} palette=${palette} state=${d.state} soc=${soc} mode=${stopped||mode===3?2:mode}/>`}<span>EcoFlow</span><strong>${telemetry?html`${soc}<small>%</small>`:'—'}</strong><span>${!telemetry?'Немає даних':stopped?'Резерв':mode===-1?'—':['Розряд','Заряджання','Очікування','Повний заряд'][mode]}</span></div><//></div>
   ${telemetry&&(mode===0||charging)&&html`<div class="instrument">${stopped?html`<div class="warning">Живлення зупинено · Резерв ${reserve}%</div>`:html`${mode===0?html`<${Budget} ...${{load,soc,reserve,minutes:off?delay:null,now,live,sample,etaClock:d.etaClock}}/>`:html`<${Metrics} charging live=${live} watts=${live?sample?.input_total_w:input} minutes=${full}/>`}<${History} key=${mode} ...${{charging,soc,load,now,energy:live?d.energy:null}}/>`}</div>`}</section>`
 }
}
