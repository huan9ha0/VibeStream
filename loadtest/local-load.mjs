// Dependency-free local fallback: fixed-rate HTTP load, four worker threads, bounded concurrency.
import http from 'node:http';
import fs from 'node:fs';
import crypto from 'node:crypto';
import {performance} from 'node:perf_hooks';
import {Worker,isMainThread,parentPort,workerData} from 'node:worker_threads';
const quantile=(a,p)=>a.length?a[Math.ceil(p*a.length)-1]:null;
// DIST=zipf 按真实热度长尾采样；DIST=hot 保留旧的“80% 打视频 1”模型用于对比。
const DIST=(process.env.DIST||'zipf').toLowerCase(),ZIPF_S=Number(process.env.ZIPF_S||0.8);
const buildZipf=n=>{const cdf=new Float64Array(n);let sum=0;for(let k=1;k<=n;k++){sum+=1/Math.pow(k,ZIPF_S);cdf[k-1]=sum;}for(let i=0;i<n;i++)cdf[i]/=sum;return Array.from(cdf);};
if(isMainThread){
 const processCpuStart=process.cpuUsage();
 const [mode,rateText,secondsText='60']=process.argv.slice(2),rate=Number(rateText),seconds=Number(secondsText);
 if(!['comments','likes'].includes(mode)||!Number.isInteger(rate)||!(rate>0)||!(seconds>0)||!Number.isInteger(Number(process.env.MAX_VUS||200))||Number(process.env.MAX_VUS||200)<4)throw Error('mode rate seconds required');
 const prefix=crypto.randomUUID().slice(0,24),workers=Number(process.env.WORKERS||4),started=Date.now()/1000,videos=Number(process.env.VIDEOS||100);
 const cdf=DIST==='zipf'?buildZipf(videos):null;
 const results=await Promise.all(Array.from({length:workers},(_,index)=>new Promise((resolve,reject)=>{
  const w=new Worker(new URL(import.meta.url),{workerData:{mode,rate:Math.floor(rate/workers)+(index<rate%workers?1:0),seconds,prefix,index,workers,maxVUs:Number(process.env.MAX_VUS||200),videos,cdf}});
  w.on('message',resolve);w.on('error',reject);w.on('exit',c=>{if(c)reject(Error(`worker ${index} exited ${c}`));});
 })));
 const ended=Date.now()/1000,latencies=results.flatMap(x=>x.latencies).sort((a,b)=>a-b);
 const all=results.flatMap(x=>x.all).sort((a,b)=>a-b);
 const sum=k=>results.reduce((s,x)=>s+x[k],0),ok=latencies.length,total=sum('total'),dropped=sum('dropped');
 const statuses={};for(const r of results)for(const [k,v] of Object.entries(r.statuses))statuses[k]=(statuses[k]||0)+v;
 const scheduling=results.flatMap(x=>x.scheduling).sort((a,b)=>a-b);
 const p99=quantile(latencies,.99),errors=total?(total-ok)/total:1;
 const data={run:{prefix,mode,rate,duration:`${seconds}s`,maxVUs:Number(process.env.MAX_VUS||200),videos,dist:DIST,zipfS:ZIPF_S,hotRatio:.8,generator:'Node.js HTTP, 4 workers, 10ms pacing, same host'},
 metrics:{business_success:{values:{count:ok,rate:ok/(ended-started)}},business_errors:{values:{rate:errors}},success_latency:{values:{'p(99)':p99,'p(95)':quantile(latencies,.95),avg:ok?latencies.reduce((a,b)=>a+b,0)/ok:null,max:latencies.at(-1)}},dropped_iterations:{values:{count:dropped}}},
 details:{statuses,total,errorSamples:results.flatMap(x=>x.errorSamples),scheduledDrop:sum('scheduledDrop'),concurrencyDrop:sum('concurrencyDrop'),schedulingP99Ms:quantile(scheduling,.99),allP99:quantile(all,.99),generatorCpuSeconds:(()=>{const c=process.cpuUsage(processCpuStart);return(c.user+c.system)/1e6;})(),elapsedSeconds:ended-started,maxPacingDelayMs:Math.max(...results.map(x=>x.maxDelay)),successQpsIncludingDrain:ok/(ended-started)}};
 fs.mkdirSync('loadtest/results',{recursive:true});const file=`loadtest/results/${prefix}${mode}.json`;fs.writeFileSync(file,JSON.stringify(data,null,2));
 const meta={start:started,end:ended,mode,targetRps:rate,duration:`${seconds}s`,summary:file,qps:ok/(ended-started),success:ok,p99,errors,dropped,exitCode:errors<.01&&p99<500&&dropped===0?0:1,...data.details};
 fs.writeFileSync(file.replace('.json','.timing.json'),JSON.stringify(meta,null,2));console.log(JSON.stringify(meta));process.exitCode=meta.exitCode;
}else{
 const {mode,rate,seconds,prefix,index,workers,maxVUs,videos,cdf}=workerData;
 const sessions=mode==='likes'?JSON.parse(fs.readFileSync(new URL('./fixtures/sessions.json',import.meta.url))):[];
 const slots=Array.from({length:Math.floor(maxVUs/workers)+(index<maxVUs%workers?1:0)},(_,i)=>({session:sessions[i*workers+index],states:{}}));
 if(mode==='likes'&&slots.some(s=>!s.session))throw Error('insufficient sessions');
 const agent=new http.Agent({keepAlive:true,maxSockets:slots.length,maxFreeSockets:slots.length});
 let sent=0,total=0,dropped=0,scheduledDrop=0,concurrencyDrop=0,active=0,done=false,maxDelay=0,last=performance.now();const latencies=[],all=[],scheduling=[],statuses={},errorSamples=[];
 const start=performance.now(),cpuStart=process.threadCpuUsage?process.threadCpuUsage():process.cpuUsage();
 function pickVideo(){if(!cdf)return Math.random()<.8?1:1+Math.floor(Math.random()*videos);const u=Math.random();let lo=0,hi=cdf.length-1;while(lo<hi){const mid=(lo+hi)>>1;if(cdf[mid]<u)lo=mid+1;else hi=mid;}return lo+1;}
 function finish(){if(done&&active===0){agent.destroy();const cpu=process.threadCpuUsage?process.threadCpuUsage(cpuStart):{user:0,system:0};parentPort.postMessage({total,dropped,scheduledDrop,concurrencyDrop,latencies,all,scheduling,statuses,errorSamples,cpuSeconds:(cpu.user+cpu.system)/1e6,maxDelay});}}
 function send(slot,iteration){
  const video=pickVideo(),headers={};let method='GET',path=`/api/v1/videos/${video}/comments?sort=hot`;
  if(mode==='likes'){const liked=!slot.states[video];slot.states[video]=liked;method=liked?'PUT':'DELETE';path=`/api/v1/videos/${video}/like`;
   Object.assign(headers,{Origin:'http://localhost:8080','X-CSRF-Token':slot.session.csrf,Cookie:`vibestream_session=${slot.session.cookie}`,'X-Operation-Id':prefix+(iteration*workers+index).toString(16).padStart(12,'0')});}
  active++;const begin=performance.now();let ended=false;
  function complete(code,body){if(ended)return;ended=true;const elapsed=performance.now()-begin;total++;all.push(elapsed);statuses[code]=(statuses[code]||0)+1;
   let valid=false;try{const x=JSON.parse(body);valid=mode==='comments'?code===200&&x.code==='OK'&&x.data.items.length>0:code===202&&x.data.status==='ACCEPTED';}catch{}
   if(valid)latencies.push(elapsed);else if(!errorSamples.some(x=>x.status===code))errorSamples.push({status:code,body:body.slice(0,700)});active--;slots.push(slot);finish();}
  const req=http.request({hostname:'127.0.0.1',port:8080,path,method,headers,agent},res=>{let body='';res.setEncoding('utf8');res.on('data',s=>body+=s);res.on('end',()=>complete(res.statusCode,body));res.on('error',()=>complete('response_error',''));});
  req.setTimeout(10000,()=>req.destroy(Error('timeout')));req.on('error',()=>complete('network_error',''));req.end();
 }
 const timer=setInterval(()=>{const now=performance.now();maxDelay=Math.max(maxDelay,now-last-10);last=now;const elapsed=Math.min(seconds,(now-start)/1000),due=Math.floor(elapsed*rate);
  while(sent<due){const i=sent++,delay=performance.now()-start-(i+1)*1000/rate;scheduling.push(delay);if(delay>30){dropped++;scheduledDrop++;}else if(slots.length)send(slots.shift(),i);else{dropped++;concurrencyDrop++;}}
  if(elapsed>=seconds){clearInterval(timer);done=true;finish();}
 },10);
}
