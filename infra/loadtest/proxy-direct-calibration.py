"""Direct HTTPS versus fixed proxy, no external network or real key."""
import asyncio,importlib.util,json,os,statistics,subprocess,sys,time
from pathlib import Path
import httpx,uvicorn
from fastapi import FastAPI
P=Path(__file__).resolve().parent
async def measure(mode,n):
 app=FastAPI();count=0
 @app.post('/v1/chat/completions')
 async def answer():
  nonlocal count;count+=1;await asyncio.sleep(1)
  return {'choices':[{'message':{'content':'local'}}]}
 Real=httpx.AsyncClient
 os.environ['GMS_CALL_LIMIT']='600'
 spec=importlib.util.spec_from_file_location('proxy',P/'gms_budget_proxy.py');proxy=importlib.util.module_from_spec(spec);spec.loader.exec_module(proxy)
 class Local(Real):
  async def post(self,url,**kw):
   assert url=='https://gms.ssafy.io/gmsapi/api.openai.com/v1/chat/completions'
   return await super().post('https://gms-budget:18081/v1/chat/completions',**kw)
 proxy.httpx.AsyncClient=Local
 servers=[uvicorn.Server(uvicorn.Config(a,host='0.0.0.0',port=port,log_level='critical',access_log=False,ssl_keyfile=str(P/'results/gms-tls/key.pem'),ssl_certfile=str(P/'results/gms-tls/cert.pem'))) for a,port in [(app,18081),(proxy.app,18082)]]
 tasks=[asyncio.create_task(x.serve()) for x in servers]
 while not all(x.started for x in servers):await asyncio.sleep(.01)
 async with Real(timeout=30,limits=httpx.Limits(max_connections=300)) as client:
  async def one():
   t=time.perf_counter();r=await client.post('https://gms-budget:'+('18081' if mode=='direct' else '18082')+'/v1/chat/completions',json={'model':'local'});return {'status':r.status_code,'ms':(time.perf_counter()-t)*1000}
  rows=await asyncio.gather(*(one() for _ in range(n)))
 for x in servers:x.should_exit=True
 await asyncio.gather(*tasks)
 assert count==n and all(x['status']==200 for x in rows)
 print(json.dumps({'mode':mode,'n':n,'avg_ms':statistics.mean(x['ms'] for x in rows),'max_ms':max(x['ms'] for x in rows),'calls':count,'rows':rows}))
if len(sys.argv)>1:asyncio.run(measure(sys.argv[1],int(sys.argv[2])))
else:
 target=P/'results/proxy-direct-calibration-20261123.json';assert not target.exists();rows=[]
 for n in [50,100]:
  for mode in ['direct','proxy','proxy','direct']:
   row=json.loads(subprocess.check_output([sys.executable,__file__,mode,str(n)],text=True));rows.append(row);target.write_text(json.dumps(rows,indent=2),encoding='utf-8');print(json.dumps({k:v for k,v in row.items() if k!='rows'}),flush=True)
