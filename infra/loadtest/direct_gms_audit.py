"""Test-only direct GMS audit. No proxy, payload copies, headers or per-call logs."""
import threading,time
import httpx
GMS_ORIGIN='https://gms.ssafy.io'
PREFIX='/gmsapi/api.openai.com/v1/'
_lock=threading.Lock();_rows=[];_rejected=0;_limit=0;_installed=False

def snapshot():
 with _lock:return {'limit':_limit,'attempted':len(_rows),'budget_rejections':_rejected,'pending':sum(not r['finished'] for r in _rows),'calls':[dict(r) for r in _rows]}

def install(limit,*,origin=GMS_ORIGIN,path_prefix=PREFIX):
 global _limit,_installed
 assert not _installed and 1<=limit<=600
 _limit=limit;_installed=True
 sync=httpx.Client.send;asend=httpx.AsyncClient.send
 def reserve(request,kind):
  global _rejected
  if str(request.url).startswith(origin+'/'):
   assert request.url.path in [path_prefix+'chat/completions',path_prefix+'embeddings',path_prefix+'responses'],'Unexpected external path'
   with _lock:
    if len(_rows)>=_limit:
     _rejected+=1;return False
    row={'call':len(_rows)+1,'client_kind':kind,'route':request.url.path,'status':None,'finished':False};_rows.append(row);return row
  return None
 def complete(row,response=None,error=None):
  with _lock:
   row['status']=response.status_code if response is not None else None
   if error is not None:row['error_type']=type(error).__name__
   row['finished']=True
 def wrapped(self,request,*args,**kw):
  row=reserve(request,'sync')
  if row is False:return httpx.Response(429,json={'error':'test_call_budget_exhausted'},request=request)
  if row is None:return sync(self,request,*args,**kw)
  try:
   result=sync(self,request,*args,**kw);complete(row,response=result);return result
  except BaseException as error:complete(row,error=error);raise
 async def awrapped(self,request,*args,**kw):
  row=reserve(request,'async')
  if row is False:return httpx.Response(429,json={'error':'test_call_budget_exhausted'},request=request)
  if row is None:return await asend(self,request,*args,**kw)
  try:
   result=await asend(self,request,*args,**kw);complete(row,response=result);return result
  except BaseException as error:complete(row,error=error);raise
 httpx.Client.send=wrapped;httpx.AsyncClient.send=awrapped
