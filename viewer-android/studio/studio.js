import { useLayoutEffect } from 'react';
import { displayWatts, chartGeometry, minuteSeries, dayNotice, liquidMode, maxPower, loadBudget, restorationMinutes, budgetAction, projectedCharge, energyDuration as duration } from './telemetry.mjs';
window.createStudio=({html,Hero,Upcoming,useRef,useState,reduce})=>{
 function Liquid({soc,mode,palette,state}){
  const ref=useRef(null);
  useLayoutEffect(()=>{
   const el=ref.current,ctx=el?.getContext('2d');
   if(!ctx)return;
   let frame,disposed=false;
   function draw(t){
    // WebView can detach the sphere during a telemetry transition. Stop the
    // old loop before unmount and keep the last frame while styles resolve.
    if(disposed || !el.isConnected)return;
    const col=getComputedStyle(el).color;
    if(!col){frame=requestAnimationFrame(draw);return}
    ctx.clearRect(0,0,400,400);const phase=t*(mode===2?.0004:.0017)*(mode===1?-1:1),level=400-soc*4;
    for(let j=0;j<3;j++){
     ctx.beginPath();for(let x=0;x<=400;x+=2)ctx.lineTo(x,level+Math.sin(x*.017+phase+j*2)*(mode===2?3:12)+6*Math.sin(.03*x-phase+j));
     ctx.strokeStyle=col;ctx.globalAlpha=.84;ctx.lineWidth=2;ctx.stroke();ctx.lineTo(400,400);ctx.lineTo(0,400);ctx.closePath();const fill=ctx.createLinearGradient(0,level,0,400);fill.addColorStop(0,col);fill.addColorStop(.5,'transparent');fill.addColorStop(1,col);ctx.globalAlpha=.39;ctx.fillStyle=fill;ctx.fill();
    }
    if(mode!==2)for(let i=0;i<40;i++){const y=(i*113+t*(mode===1?-.047:.022)%400+400)%400;if(y<level+12)continue;ctx.globalAlpha=.3+.25*Math.sin(i+t*.002);ctx.fillStyle=col;ctx.beginPath();ctx.arc((i*173)%400,y,1+i%3*.6,0,7);ctx.fill()}
    if(!reduce)frame=requestAnimationFrame(draw)
   }draw(0);return()=>{disposed=true;cancelAnimationFrame(frame)}
  },[mode,soc,palette,state]);return html`<canvas class="water" width="400" height="400" ref=${ref} aria-hidden="true"/>`
 }
 function glyph(type){
  const shapes={power:'M14 2 4 14h7l-1 8 10-12h-7z',timer:'M9 2h6 M12 5a8.5 8.5 0 1 0 .01 0 M12 9v4l3 2 M19 7l1.5-1.5',battery:'M4 6h14q2 0 2 2v8q0 2-2 2H4q-2 0-2-2V8q0-2 2-2 M23 10v4 M6 10v4 M10 10v4',plus:'M4 12h16 M12 4v16',minus:'M4 12h16',avg:'M2 14q5-9 10-3t10-2',peak:'M2 17h5l5-12 5 12h5',charge:'M12 21V4m-7 7 7-7 7 7'};
  return html`<svg aria-hidden="true" width="19" height="19" viewBox="0 0 24 24" fill=${type==='power'?'currentColor':'none'} stroke="currentColor" strokeWidth="1.8" strokeLinejoin="round" strokeLinecap="round"><path d=${shapes[type]}/></svg>`
 }
 function Metrics({watts,minutes}){
  return html`<div class="readings runtime"><div><span>${glyph('power')}Вихід</span><strong>${displayWatts(watts)} <small>Вт</small></strong></div><div><span>${glyph('timer')}Вистачить на</span><strong class=${minutes>=6000?'long':minutes>=600?'extended':''}>${minutes==null?'—':duration(minutes).split(' ').map((s,i)=>/^\d+$/.test(s)?s+' ':html`<small key=${i}>${s} </small>`)}</strong></div></div>`
 }
 function History({charging,energy}){
  const [battery,setBattery]=useState(false);
  const rows=minuteSeries(energy.fresh&&energy.current?[...energy.items,energy.current]:energy.items,charging);
  const n=Math.max(0,rows.length-1);
  const temperature=energy.current?.battery_temperature_c;
  const values=rows.map(r=>battery?r.soc:r.watts);
  const {top,bottom,line,area,dots,average,peak}=chartGeometry(values,battery,maxPower,charging?energy.peakInputW:energy.peakOutputW);
  const name=battery?'Заряд':charging?'Вхід':'Споживання';
  const description=battery?name:name+' · Пік ' + displayWatts(peak) + ' Вт';
  const delta=values[n]!=null&&values[0]!=null?+(values[n]-values[0]).toFixed(1):null;
  return html`<section class="historyMini" aria-label="Історія EcoFlow">
   <div class="chartHead">${!n&&html`<span>Ще немає історії</span>`}<span class="temp" aria-label=${`Температура батареї ${temperature??'—'} °C`}><svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" aria-hidden="true"><path d="M9 13V5a3 3 0 0 1 6 0v8a5 5 0 1 1-6 0Z M12 9v8"/><circle cx="12" cy="17" r="1"/></svg>${temperature??'—'}°C</span>
   <div class="tabs" role="group" aria-label="Одиниці графіка">${['Вт','%'].map((s,i)=>html`<button key=${s} disabled=${!n} aria-label=${i?'Заряд, %':charging?'Заряджання, Вт':'Споживання, Вт'} aria-pressed=${battery===!!i} onClick=${()=>setBattery(!!i)}>${s}</button>`)}</div></div>
   ${n>0&&html`<div class="plot" role="img" aria-label=${description+' за '+n+' хв'} style=${{color:battery?'var(--ink)':'var(--power)'}}>
   <div class="valueTicks" aria-hidden="true">${[top,(top+bottom)/2,bottom].map(value=>html`<span key=${value}>${String(value).replace('.',',')}</span>`)}</div>
   <svg key=${battery?'soc':'watts'} aria-hidden="true" viewBox="0 0 300 76" preserveAspectRatio="none"><defs><linearGradient id="shade" x1="0" y1="0" x2="0" y2="1"><stop stopColor="currentColor" stopOpacity=".28"/><stop offset="1" stopColor="currentColor" stopOpacity="0"/></linearGradient></defs><path class="area" d=${area} fill="url(#shade)"/><path class="curve" pathLength="1" d=${line} stroke="currentColor" strokeWidth="2.2" vectorEffect="non-scaling-stroke" strokeLinejoin="round" fill="none"/>${dots.map(([x,y])=>html`<circle key=${x} cx=${x} cy=${y} r="2" fill="currentColor"/>`)}</svg>
   </div>
   <div class="axis"><span>${rows[0].time}</span>${n>2&&html`<span>${rows[Math.round(n/2)].time}</span>`}<span>${rows[n].time}</span></div>
   <div class="averages">${battery?html`<span>${glyph('battery')}Зміна заряду</span><b>${delta>0?'+':''}${delta??'—'} в. п.</b>`:html`<span>${glyph('avg')}Сер. <b>${average??"—"} Вт</b></span><span>${glyph('peak')}Пік <b>${displayWatts(peak)} Вт</b></span>`}</div>`}</section>`
 }
 function Budget({load,soc,minutes,sample,etaClock}){
  // Keep the station's original duration separate from the 1% load target.
  const runtime=sample.discharge_remaining_min;
  const estimate=loadBudget(load,soc,minutes,runtime);
  const {short,deficit,delta,remaining,adjusted,capped}=estimate??{};
  const change=delta!=null && delta!==0;
  return html`<div class="budget" data-short=${short}>
   <${Metrics} watts=${load} minutes=${runtime}/>
   ${sample.input_total_w>0&&html`<div class="charge-time">Вхід · ${displayWatts(sample.input_total_w)} Вт</div>`}
   ${estimate&&html`<div class="forecast" aria-live="polite">
    <div>${glyph('battery')}<span>${short?`До ${etaClock} бракує`:`О ${etaClock} за ${displayWatts(load)} Вт`}</span><b>${short?duration(deficit):projectedCharge(remaining)}</b></div>
    <div>${glyph(change?(delta<0?'minus':'plus'):'battery')}<span>${budgetAction(delta,capped)}</span>${change&&html`<b>${displayWatts(Math.abs(delta))} Вт → ${projectedCharge(adjusted)}</b>`}</div>
   </div>`}
  </div>`
 }
 return function Studio({mode,load,soc,d,telemetry,palette,sample}){
  const off=d.state==='off', charging=mode===1, full=sample?.charge_remaining_min;
  const delay=d.eta;
  const volts=sample?.ac_input_voltage_v!=null?sample.ac_input_voltage_v+' В':d.volts;
  const hz=sample?.ac_input_frequency_hz!=null?sample.ac_input_frequency_hz+' Гц':d.hz;
  const grid=[volts,hz?.replace('.0 ',' ')].filter(v=>v&&!v.includes('—')).join(' · ');
  const showWatts=!!sample&&(sample.cdc_ok||telemetry);
  return html`<section class="studio" data-mode=${liquidMode(mode)}>
   ${!off&&grid&&html`<div class="mains" style=${{textAlign:'center',margin:0}}>${grid}</div>`}
   <h1 class="status">${d.status[0]} <em>${d.status[1]}</em></h1>
   <div class="eta">${delay>0?html`${off?'Буде через':'Вимкнуть через'}<b>${duration(delay)}</b>`:d.awaitingSensor?'Чекаємо на сенсор':d.delay>0?html`Затримка<b>${duration(d.delay)}</b>`:dayNotice(d)}</div>
   <div class="scene"><${Hero} d=${d}><div class="battery sphere">${telemetry&&html`<${Liquid} palette=${palette} state=${d.state} soc=${soc} mode=${liquidMode(mode)}/>`}<span>EcoFlow</span><strong class=${String(soc).length>3?'fractional':''}>${telemetry?html`${soc}<small>%</small>`:'—'}</strong><span>${!telemetry?'Немає даних':mode===-1?'—':['Розряд','Заряджання','Очікування','Повний заряд','Вихід активний'][mode]}</span></div><//></div>
   <${Upcoming} d=${d}/>
   ${showWatts&&html`<div class="instrument">
   ${mode!==0?html`<div class="readings">
      <div><span>${glyph('charge')}Вхід</span><strong>${displayWatts(sample.input_total_w)} <small>Вт</small></strong></div>
      <div><span>${glyph('power')}Вихід</span><strong>${displayWatts(sample.output_total_w)} <small>Вт</small></strong></div></div>
      ${charging&&full!=null&&html`<div class="charge-time">До повного заряду · ${duration(full)}</div>`}`:html`<${Budget} ...${{load,soc,minutes:restorationMinutes(d,sample),sample,etaClock:d.etaClock}}/>`}
   <${History} charging=${charging} energy=${d.energy}/></div>`}</section>`
 }
}
