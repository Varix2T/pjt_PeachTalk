"""HTTPS local-only validation of the actual proxy fix and guardrail queue."""
import asyncio,importlib.util,json,os,statistics,subprocess,sys,time
from pathlib import Path
import httpx,uvicorn
from fastapi import FastAPI
P=Path(__file__).resolve().parent
sys.path.insert(0,os.getcwd())
async def test(kind,n):
 upstream=FastAPI();stats={'calls':0,'active':0,'peak':0}
 @upstream.post('/v1/chat/completions')
 async def answer():
  stats['calls']+=1;stats['active']+=1;stats['peak']=max(stats['peak'],stats['active'])
  await asyncio.sleep(.25 if kind in ('guardrail','counted_guardrail') else .05);stats['active']-=1
  return {'choices':[{'finish_reason':'stop','message':{'content':json.dumps({'blocked':False,'reason':None})}}],'usage':{'total_tokens':1}}
 server=uvicorn.Server(uvicorn.Config(upstream,host='0.0.0.0',port=18081,log_level='critical',access_log=False,ssl_keyfile=str(P/'results/gms-tls/key.pem'),ssl_certfile=str(P/'results/gms-tls/cert.pem')))
 task=asyncio.create_task(server.serve())
 while not server.started:await asyncio.sleep(.01)
 rows=[];lag=[];running=True
 async def ticker():
  while running:
   t=time.perf_counter();await asyncio.sleep(.01);lag.append(max(0,time.perf_counter()-t-.01)*1000)
 tick=asyncio.create_task(ticker())
 if kind in ('guardrail','counted_guardrail'):
  if kind=='counted_guardrail':
   from direct_gms_audit import install,snapshot
   install(n,origin='https://gms-budget:18081',path_prefix='/v1/')
  from app.core.config import Settings
  from app.guardrail.model_client import GmsModelClient,GuardrailSettings
  client=GmsModelClient(Settings(_env_file=None,gms_api_key='local-only'),GuardrailSettings(_env_file=None,model='local',chat_completions_url='https://gms-budget:18081/v1/chat/completions'))
  async def call():
   t=time.perf_counter()
   def sync():
    started=time.perf_counter();v=client.inspect('local','local');return {'thread_queue_ms':(started-t)*1000,'blocked':v.blocked,'ms':(time.perf_counter()-t)*1000}
   return await asyncio.to_thread(sync)
  rows=await asyncio.gather(*(call() for _ in range(n)));client.close()
  if kind=='counted_guardrail':
   a=snapshot();assert a['attempted']==n and a['pending']==0 and all(x['status']==200 for x in a['calls'])
 else:
  os.environ['GMS_CALL_LIMIT']='600'
  source='gms_budget_proxy_legacy.py' if kind=='legacy' else 'gms_budget_proxy.py'
  spec=importlib.util.spec_from_file_location('proxy',P/source);module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
  RealClient=httpx.AsyncClient
  class LocalClient(RealClient):
   async def post(self,url,**kw):
    assert url=='https://gms.ssafy.io/gmsapi/api.openai.com/v1/chat/completions'
    return await super().post('https://gms-budget:18081/v1/chat/completions',**kw)
  module.httpx.AsyncClient=LocalClient
  async with RealClient(transport=httpx.ASGITransport(app=module.app),base_url='http://proxy') as client:
   async def call():
    t=time.perf_counter();resp=await client.post('/v1/chat/completions',json={'model':'local'});return {'status':resp.status_code,'ms':(time.perf_counter()-t)*1000}
   rows=await asyncio.gather(*(call() for _ in range(n)))
   assert all(x['status']==200 for x in rows)
   # No paid requests: the hard cap and route restriction must still hold.
   module.LIMIT=len(module.audit)
   rejects=await asyncio.gather(*(client.post('/v1/chat/completions',json={'model':'local'}) for _ in range(8)))
   assert all(x.status_code==429 for x in rejects) and len(module.audit)==n
   assert (await client.post('/v1/not-allowed',json={})).status_code==403
   assert not any('authorization' in x or 'payload' in x for x in module.audit)
 running=False;await tick;server.should_exit=True;await task
 result={'kind':kind,'n':n,'upstream':stats,'avg_ms':statistics.mean(x['ms'] for x in rows),'max_ms':max(x['ms'] for x in rows),'event_loop_lag_max_ms':max(lag),'rows':rows}
 if kind in ('guardrail','counted_guardrail'):result['thread_queue_avg_ms']=statistics.mean(x['thread_queue_ms'] for x in rows)
 print(json.dumps(result))
if __name__=='__main__':
 if len(sys.argv)>1:asyncio.run(test(sys.argv[1],int(sys.argv[2])))
 else:
  target=P/'results/local-https-validation-20261123.json';assert not target.exists();results=[]
  for kind,n in [('legacy',200),('fixed',200),('fixed',200),('legacy',200),('guardrail',20),('guardrail',200)]:
   row=json.loads(subprocess.check_output([sys.executable,__file__,kind,str(n)],text=True));results.append(row);target.write_text(json.dumps(results,indent=2),encoding='utf-8');print(json.dumps({k:v for k,v in row.items() if k!='rows'}),flush=True)
