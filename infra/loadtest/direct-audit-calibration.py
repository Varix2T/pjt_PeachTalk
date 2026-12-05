import asyncio,json,statistics,subprocess,sys,os
from pathlib import Path
import time,httpx,uvicorn
from fastapi import FastAPI
P=Path(__file__).resolve().parent
async def measure(mode,n):
 from direct_gms_audit import install,snapshot
 count=0;app=FastAPI()
 @app.post('/v1/chat/completions')
 async def answer():
  nonlocal count;count+=1;await asyncio.sleep(1)
  return {'ok':True}
 server=uvicorn.Server(uvicorn.Config(app,host='0.0.0.0',port=18081,log_level='critical',access_log=False,ssl_keyfile=str(P/'results/gms-tls/key.pem'),ssl_certfile=str(P/'results/gms-tls/cert.pem')))
 task=asyncio.create_task(server.serve())
 while not server.started:await asyncio.sleep(.01)
 if mode=='counted':install(n,origin='https://gms-budget:18081',path_prefix='/v1/')
 async with httpx.AsyncClient(timeout=30,limits=httpx.Limits(max_connections=300)) as client:
  async def one():
   t=time.perf_counter();resp=await client.post('https://gms-budget:18081/v1/chat/completions',json={'model':'local'});return {'status':resp.status_code,'ms':(time.perf_counter()-t)*1000}
  rows=await asyncio.gather(*(one() for _ in range(n)))
  if mode=='counted':
   rejected=await asyncio.gather(*(one() for _ in range(10)))
   assert all(x['status']==429 for x in rejected)
   a=snapshot();assert a['attempted']==n and a['pending']==0 and a['budget_rejections']==10
 assert count==n and all(x['status']==200 for x in rows)
 server.should_exit=True;await task
 print(json.dumps({'mode':mode,'n':n,'avg_ms':statistics.mean(x['ms'] for x in rows),'max_ms':max(x['ms'] for x in rows),'upstream_calls':count,'rows':rows}))
if len(sys.argv)>1:asyncio.run(measure(sys.argv[1],int(sys.argv[2])))
else:
 target=P/'results/direct-audit-calibration-20261123.json';assert not target.exists();rows=[]
 for n in [50,100]:
  for mode in ['plain','counted','counted','plain']:
   row=json.loads(subprocess.check_output([sys.executable,__file__,mode,str(n)],text=True));rows.append(row);target.write_text(json.dumps(rows,indent=2),encoding='utf-8');print(json.dumps({k:v for k,v in row.items() if k!='rows'}),flush=True)
