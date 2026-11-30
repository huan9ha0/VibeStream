#!/usr/bin/env python3
import json,subprocess,time
end=time.time()+1200
while time.time()<end:
 try:
  p=subprocess.run(['docker','stats','--no-stream','--format','{{json .}}'],capture_output=True,text=True,timeout=8)
  rows=[json.loads(x) for x in p.stdout.splitlines() if x.strip()]
  print(json.dumps({'time':time.time(),'containers':rows}),flush=True)
 except Exception as e: print(json.dumps({'time':time.time(),'error':str(e)}),flush=True)
 time.sleep(3)
