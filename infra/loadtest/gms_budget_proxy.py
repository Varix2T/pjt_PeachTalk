"""Test-only bounded forwarding: bounded GMS requests; no prompts/keys in audit."""
import time,os,ssl
import httpx
from fastapi import FastAPI, Request
from fastapi.responses import Response, JSONResponse
app=FastAPI(); audit=[]; rejected=0; LIMIT=int(os.environ.get('GMS_CALL_LIMIT','4'))
assert 1<=LIMIT<=600
# Load trusted CAs once; retain per-request clients and certificate verification.
TLS_CONTEXT=ssl.create_default_context()
@app.get('/audit')
def snapshot():return {'limit':LIMIT,'attempted':len(audit),'budget_rejections':rejected,'calls':audit}
@app.post('/v1/{path:path}')
async def forward(path:str,request:Request):
 global rejected
 if path not in ('chat/completions','responses','embeddings'):return JSONResponse({'error':'path_not_allowed'},status_code=403)
 payload=await request.json()
 if len(audit)>=LIMIT:
  rejected+=1
  return JSONResponse({'error':'test_call_budget_exhausted'},status_code=429)
 row={'call':len(audit)+1,'route':path,'model':payload.get('model'),'status':None}
 audit.append(row); start=time.monotonic()
 try:
  async with httpx.AsyncClient(timeout=25,follow_redirects=False,verify=TLS_CONTEXT) as client:
   result=await client.post('https://gms.ssafy.io/gmsapi/api.openai.com/v1/'+path,json=payload,headers={'Authorization':request.headers.get('authorization',''),'Content-Type':'application/json'})
  row['status']=result.status_code
  try:
   usage=result.json().get('usage',{})
   row['usage']={k:v for k,v in usage.items() if k in ('prompt_tokens','completion_tokens','total_tokens','input_tokens','output_tokens') and isinstance(v,int)}
  except (ValueError,AttributeError):pass
  return Response(content=result.content,status_code=result.status_code,media_type='application/json')
 except httpx.HTTPError as exc:
  row['error_type']=type(exc).__name__
  return JSONResponse({'error':'test_upstream_transport_error'},status_code=502)
 finally:row['duration_ms']=round((time.monotonic()-start)*1000,2)
