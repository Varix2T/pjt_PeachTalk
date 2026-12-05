"""Zero-egress comparison: fresh client vs shared SSL vs shared client. No GMS keys."""
import asyncio,importlib.util,json,os,ssl,subprocess,sys,time
from pathlib import Path
import httpx,uvicorn
from fastapi import FastAPI
from contextlib import asynccontextmanager
P=Path(__file__).resolve().parent
async def worker(mode,n):
 os.environ['GMS_CALL_LIMIT']='600'
 spec=importlib.util.spec_from_file_location('legacy',P/'gms_budget_proxy_legacy.py');module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
 RealClient=httpx.AsyncClient
 upstream=FastAPI();counts={'calls':0}
 @upstream.post('/v1/chat/completions')
 async def answer():
  counts['calls']+=1;await asyncio.sleep(.05)
  return {'usage':{'total_tokens':1},'choices':[{'message':{'content':'local-only'}}]}
 # Rewrite only the fixed production destination, and only in this isolated diagnostic.
 context=ssl.create_default_context();shared=None
 class LocalClient(RealClient):
  def __init__(self,**kw):
   if mode!='fresh':kw['verify']=context
   super().__init__(**kw)
  async def post(self,url,**kw):
   assert url=='https://gms.ssafy.io/gmsapi/api.openai.com/v1/chat/completions'
   return await super().post('http://127.0.0.1:18081/v1/chat/completions',**kw)
 if mode=='pooled':
  shared=LocalClient(timeout=25,follow_redirects=False,limits=httpx.Limits(max_connections=600,max_keepalive_connections=200))
  class Borrowed:
   def __init__(self,**kw):pass
   async def __aenter__(self):return shared
   async def __aexit__(self,*args):pass
  module.httpx.AsyncClient=Borrowed
 else:module.httpx.AsyncClient=LocalClient
 servers=[uvicorn.Server(uvicorn.Config(app,host='127.0.0.1',port=port,log_level='critical',access_log=False)) for app,port in [(upstream,18081),(module.app,18082)]]
 tasks=[asyncio.create_task(x.serve()) for x in servers]
 while not all(x.started for x in servers):await asyncio.sleep(.01)
 lag=[];running=True
 async def ticker():
  while running:
   t=time.perf_counter();await asyncio.sleep(.01);lag.append(max(0,time.perf_counter()-t-.01)*1000)
 ticker_task=asyncio.create_task(ticker())
 async with RealClient(timeout=60,limits=httpx.Limits(max_connections=600)) as client:
  gate=asyncio.Event()
  async def call():
   await gate.wait();t=time.perf_counter();r=await client.post('http://127.0.0.1:18082/v1/chat/completions',json={'model':'local-diagnostic'},headers={'Authorization':'Bearer not-a-real-key'});return {'status':r.status_code,'ms':(time.perf_counter()-t)*1000}
  pending=[asyncio.create_task(call()) for _ in range(n)];gate.set();results=await asyncio.gather(*pending)
 running=False;await ticker_task
 if shared:await shared.aclose()
 for x in servers:x.should_exit=True
 await asyncio.gather(*tasks)
 print(json.dumps({'mode':mode,'concurrency':n,'delay_ms':50,'results':results,'upstream_calls':counts['calls'],'audit_calls':len(module.audit),'event_loop_lag_max_ms':max(lag),'duration_avg_ms':sum(x['ms'] for x in results)/n,'duration_max_ms':max(x['ms'] for x in results)}))
if __name__=='__main__':
 if len(sys.argv)>1:asyncio.run(worker(sys.argv[1],int(sys.argv[2])))
 else:
  target=P/'results/proxy-local-20261123.json';assert not target.exists()
  rows=[]
  for n in [50,200]:
   for mode in ['fresh','cached_ssl','pooled']:
    row=json.loads(subprocess.check_output([sys.executable,__file__,mode,str(n)],text=True));rows.append(row)
    target.write_text(json.dumps(rows,indent=2),encoding='utf-8');print(json.dumps({k:v for k,v in row.items() if k!='results'}),flush=True)
