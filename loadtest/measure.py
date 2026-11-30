#!/usr/bin/env python3
"""One bounded load run; preserve timing and summary for comparison."""
import json, os, subprocess, sys, time, uuid
from pathlib import Path
root=Path(__file__).resolve().parents[1]
mode, rate = sys.argv[1:3]
duration=sys.argv[3] if len(sys.argv)>3 else '60s'
prefix=str(uuid.uuid4())[:24]
results=root/'loadtest/results'
summary=results/f'{prefix}{mode}.json'
log=results/f'{prefix}{mode}.log'
env=dict(os.environ, COMPOSE_PROGRESS='plain')
cmd=['bash',str(root/'loadtest/compose.sh'),'run','--rm','-T','-e',f'MODE={mode}','-e',f'RATE={rate}','-e',f'DURATION={duration}','-e',f'RUN_PREFIX={prefix}','-e',f'MAX_VUS={env.get("MAX_VUS","200")}','-e',f'HOT_RATIO={env.get("HOT_RATIO","0.8")}','-e',f'DIST={env.get("DIST","zipf")}','-e',f'ZIPF_S={env.get("ZIPF_S","0.8")}','-e',f'VIDEOS={env.get("VIDEOS","1000")}', 'k6','run','/scripts/workload.js']
if env.get('K6_BIN'):
 env.update(MODE=mode,RATE=rate,DURATION=duration,RUN_PREFIX=prefix,BASE_URL='http://localhost:8080',ORIGIN='http://localhost:8080',NO_PROXY='localhost,127.0.0.1',no_proxy='localhost,127.0.0.1')
 cmd=[env['K6_BIN'],'run',str(root/'loadtest/workload.js')]
start=time.time()
with log.open('w') as f: result=subprocess.run(cmd,cwd=root/'loadtest' if env.get('K6_BIN') else root,env=env,stdout=f,stderr=subprocess.STDOUT)
end=time.time()
meta={'start':start,'end':end,'mode':mode,'targetRps':int(rate),'duration':duration,'exitCode':result.returncode,'summary':str(summary.relative_to(root))}
if summary.exists():
 d=json.loads(summary.read_text());m=d['metrics']
 meta.update(qps=m.get('business_success',{}).get('values',{}).get('rate',0),success=m.get('business_success',{}).get('values',{}).get('count',0),p99=m.get('success_latency',{}).get('values',{}).get('p(99)'),errors=m.get('business_errors',{}).get('values',{}).get('rate'),dropped=m.get('dropped_iterations',{}).get('values',{}).get('count',0))
(results/f'{prefix}{mode}.timing.json').write_text(json.dumps(meta,indent=2))
print(json.dumps(meta),flush=True)
if not summary.exists(): print(log.read_text()[-3000:])
