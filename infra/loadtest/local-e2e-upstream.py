"""Local-only GMS stand-in: no external network and no real key."""
import asyncio,importlib.util,json,os
from pathlib import Path
import httpx,uvicorn
from fastapi import FastAPI,Request
P=Path(__file__).resolve().parent
mode=os.environ.get('PROXY_MODE','fixed')
spec=importlib.util.spec_from_file_location('proxy',P/('gms_budget_proxy_legacy.py' if mode=='legacy' else 'gms_budget_proxy.py'));proxy=importlib.util.module_from_spec(spec);spec.loader.exec_module(proxy)
RealClient=httpx.AsyncClient
class LocalClient(RealClient):
 async def post(self,url,**kw):
  assert url=='https://gms.ssafy.io/gmsapi/api.openai.com/v1/chat/completions'
  return await super().post('https://gms-budget:18081/v1/chat/completions',**kw)
proxy.httpx.AsyncClient=LocalClient
upstream=FastAPI()
@upstream.post('/v1/chat/completions')
async def answer(request:Request):
 payload=await request.json();guard=payload['model']=='gpt-5.6-luna'
 await asyncio.sleep(.25 if guard else .5)
 content={'blocked':False,'reason':None} if guard else {'text':'로컬 부하 시험용 응원 답변입니다.','emotion':'happy'}
 return {'choices':[{'finish_reason':'stop','message':{'content':json.dumps(content,ensure_ascii=False)}}],'usage':{'prompt_tokens':0,'completion_tokens':0,'total_tokens':0}}
async def main():
 configs=[uvicorn.Config(app,host='0.0.0.0',port=port,log_level='warning',access_log=False,ssl_keyfile=str(P/'results/gms-tls/key.pem'),ssl_certfile=str(P/'results/gms-tls/cert.pem')) for app,port in [(upstream,18081),(proxy.app,8001)]]
 await asyncio.gather(*(uvicorn.Server(c).serve() for c in configs))
if __name__=='__main__':asyncio.run(main())
