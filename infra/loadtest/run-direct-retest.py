from pathlib import Path
import subprocess,json,os,time,collections
P=Path(__file__).resolve().parent;ROOT=P.parents[1];R=P/'results';C=['docker','compose','-f',str(P/'compose.direct-retest.yaml')]
def out(args,env):return subprocess.check_output(args,env=env,text=True,encoding='utf-8',cwd=ROOT)
assert out(['git','branch','--show-current'],os.environ).strip()=='test/S15P31C109-427-isolated-load-smoke'
old=json.loads(out(['docker','inspect','peachtalk-427-smoke-api-1'],os.environ))[0]
for n in [50,100]:
 prefix=f'direct-retest{n}-20261123';assert not (R/(prefix+'-summary.json')).exists()
 (R/(prefix+'-started.lock')).open('x').close()
 env=dict(os.environ,DIRECT_CALL_LIMIT=str(n*3))
 subprocess.run(C+['up','-d','db','redis','ai','api'],env=env,check=True,cwd=ROOT)
 def audit():return json.loads(out(C+['exec','-T','ai','python','-c',"import httpx,json; print(json.dumps(httpx.get('http://localhost:8000/loadtest/audit').json()))"],env))
 try:
  code="import httpx; assert httpx.get('http://localhost:8000/health/db').status_code==200; assert httpx.get('http://api:8080/api/characters').status_code in (200,401,403)"
  for i in range(40):
   check=subprocess.run(C+['exec','-T','ai','python','-c',code],env=env,capture_output=True,cwd=ROOT)
   if check.returncode==0:break
   time.sleep(1)
  else:raise RuntimeError('Readiness failed; no paid retry')
  a=audit();assert a['attempted']==0 and a['limit']==n*3
  assert json.loads(out(['docker','network','inspect','peachtalk-427-gms200_default'],env))[0]['Internal']
  for service in ['ai','api']:
   d=json.loads(out(['docker','inspect','peachtalk-427-gms200-'+service+'-1'],env))[0];assert d['Config']['Labels']['com.docker.compose.project']=='peachtalk-427-gms200'
   if service=='ai':assert 'MEMORY_WORKER_ENABLED=false' in d['Config']['Env'] and 'GMS_CHAT_URL=https://gms.ssafy.io/gmsapi/api.openai.com/v1/chat/completions' in d['Config']['Env']
  with (R/(prefix+'-run.log')).open('w',encoding='utf-8') as log:
   proc=subprocess.run(C+['run','--rm','--no-deps','-v',str(P)+':/scripts/journey:ro','k6','run',f'/scripts/journey/direct-retest{n}.js'],env=env,stdout=log,stderr=subprocess.STDOUT,cwd=ROOT)
  stable=0;last=-1
  for i in range(25):
   a=audit();(R/(prefix+'-audit.json')).write_text(json.dumps(a,indent=2),encoding='utf-8')
   stable=stable+1 if a['pending']==0 and a['attempted']==last else 0;last=a['attempted']
   if stable>=2:break
   time.sleep(2)
  assert a['pending']==0,'Pending direct sends; inspect before further work'
  summary=json.loads((R/(prefix+'-summary.json')).read_text());metrics=summary['metrics']
  print('RESULT',n,'EXIT',proc.returncode,'SEND',metrics['send_ms']['values'],'REPLIES',metrics.get('received_replies',{}).get('values'),'CALLS',a['attempted'],'CODES',dict(collections.Counter(str(x['status']) for x in a['calls'])),flush=True)
  current=json.loads(out(['docker','inspect','peachtalk-427-smoke-api-1'],env))[0];assert current['Id']==old['Id'] and current['Config']['Env']==old['Config']['Env']
  (R/(prefix+'-state.json')).write_text(json.dumps({'k6_exit_code':proc.returncode,'original_fake_api_unchanged':True,'direct_connection':True},indent=2),encoding='utf-8')
  failed=proc.returncode!=0 or any(x['status']!=200 for x in a['calls']) or a['budget_rejections']>0
 finally:
  subprocess.run(C+['stop','api','ai'],env=env,check=True,cwd=ROOT)
  subprocess.run(C+['rm','-f','api','ai'],env=env,check=True,cwd=ROOT)
 if failed:
  print('STOP: no larger paid test after failure',flush=True);break
