"""Test-only stage timers; original application source is not edited."""
import asyncio,contextvars,inspect,os,sys,time,ssl
from contextlib import asynccontextmanager
sys.path.insert(0,'/app')
from app.persona import chat_service as cs
if os.environ.get('DB_EXECUTOR_MODE','dedicated')=='shared':
 cs.run_chat_memory=asyncio.to_thread
trace=contextvars.ContextVar('stage_trace',default=None);records=[]
def now():return time.perf_counter()
async def stage_thread(name,func,*args,**kw):
 row=trace.get();entry={'stage':name};row['stages'].append(entry);queued=now()
 def work():
  entry['queue_ms']=(now()-queued)*1000;start=now()
  try:return func(*args,**kw)
  finally:entry['worker_ms']=(now()-start)*1000;entry['_finished']=now()
 try:return await (cs.run_chat_memory(work) if name=='memory' else asyncio.to_thread(work))
 finally:
  entry['total_ms']=(now()-queued)*1000
  end=entry.pop('_finished',None)
  if end is not None:entry['resume_ms']=(now()-end)*1000
@asynccontextmanager
async def stage_connection(generator):
 row=trace.get();start=now()
 async with generator.connection() as value:
  row['generation_connection_ms']=(now()-start)*1000
  try:yield value
  finally:close=now()
 row['generation_close_ms']=(now()-close)*1000
async def stage_generate(generator,messages):
 row=trace.get();start=now()
 try:return await generator.generate_result(messages)
 finally:row['generation_http_ms']=(now()-start)*1000
if os.environ.get('STAGE_ENABLED','1')=='1':
 source=inspect.getsource(cs._generate_chat)
 replacements={
 'await asyncio.to_thread(_inspect, guardrail.check_input, body.message.text)':"await _stage_thread('input', _inspect, guardrail.check_input, body.message.text)",
 'await run_chat_memory(_register_and_lookup_owned, body, embedder, now)':"await _stage_thread('memory', _register_and_lookup_owned, body, embedder, now)",
 'async with generator.connection():':'async with _stage_connection(generator):',
 'await generator.generate_result(messages)':'await _stage_generate(generator, messages)',
 'await asyncio.to_thread(_inspect, guardrail.check_output, answer.text, output=True)':"await _stage_thread('output', _inspect, guardrail.check_output, answer.text, output=True)"}
 for before,after in replacements.items():
  assert source.count(before)==1,before;source=source.replace(before,after)
 cs.__dict__.update(_stage_thread=stage_thread,_stage_connection=stage_connection,_stage_generate=stage_generate)
 exec(compile(source,'<loadtest-stage-instrumentation>','exec'),cs.__dict__)
 original=cs.generate_chat;original_ssl=ssl.create_default_context
 def ssl_context(*args,**kw):
  start=now()
  try:return original_ssl(*args,**kw)
  finally:
   row=trace.get()
   if row is not None:row['ssl_setup_ms']=row.get('ssl_setup_ms',0)+(now()-start)*1000
 ssl.create_default_context=ssl_context
 async def wrapped(*args,**kw):
  row={'id':len(records)+1,'stages':[]};records.append(row);token=trace.set(row);start=now()
  try:
   result=await original(*args,**kw);row['ok']=True;return result
  except BaseException as exc:row['ok']=False;row['error_type']=type(exc).__name__;raise
  finally:row['ai_total_ms']=(now()-start)*1000;trace.reset(token)
 cs.generate_chat=wrapped
from main import app
@app.get('/loadtest/stages')
def snapshot():return {'enabled':os.environ.get('STAGE_ENABLED','1'),'records':records}
if __name__=='__main__':
 import uvicorn
 uvicorn.run(app,host='0.0.0.0',port=8000,access_log=False)
