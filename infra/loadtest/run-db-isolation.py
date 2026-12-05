from pathlib import Path
import subprocess,json,os,time
P=Path(__file__).resolve().parent;R=P/'results';ROOT=P.parents[1];C=['docker','compose','-f',str(P/'compose.db-isolation.yaml')]
def out(args,env):return subprocess.check_output(args,env=env,text=True,encoding='utf-8',cwd=ROOT)
assert out(['git','branch','--show-current'],os.environ).strip()=='test/S15P31C109-427-isolated-load-smoke'
for name,n,enabled in [('shared100',100,'1'),('dedicated100',100,'1')]:
 prefix='db-isolation-'+name+'-20261123';assert not (R/(prefix+'-summary.json')).exists();env=dict(os.environ,STAGE_ENABLED=enabled,DB_EXECUTOR_MODE='shared' if name.startswith('shared') else 'dedicated')
 subprocess.run(C+['up','-d','db','redis','gms-budget','ai','api'],env=env,check=True,cwd=ROOT)
 try:
  code="import httpx; assert httpx.get('http://localhost:8000/health/db').status_code==200; assert httpx.get('http://api:8080/api/characters').status_code in (200,401,403); assert httpx.get('https://gms-budget:8001/audit').json()['attempted']==0"
  for i in range(40):
   check=subprocess.run(C+['exec','-T','ai','python','-c',code],env=env,capture_output=True,cwd=ROOT)
   if check.returncode==0:break
   time.sleep(1)
  else:raise RuntimeError('Readiness failed')
  assert json.loads(out(['docker','network','inspect','peachtalk-427-gms200_default'],env))[0]['Internal']
  for svc in ['ai','api','gms-budget']:
   d=json.loads(out(['docker','inspect','peachtalk-427-gms200-'+svc+'-1'],env))[0];assert list(d['NetworkSettings']['Networks'])==['peachtalk-427-gms200_default']
  with (R/(prefix+'-run.log')).open('w',encoding='utf-8') as log:
   proc=subprocess.run(C+['run','--rm','--no-deps','-v',str(P)+':/scripts/journey:ro','k6','run',f'/scripts/journey/db-isolation-{name}.js'],env=env,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT)
  for suffix,url in [('stages','http://localhost:8000/loadtest/stages'),('upstream','https://gms-budget:8001/audit')]:
   value=json.loads(out(C+['exec','-T','ai','python','-c',f"import httpx,json; print(json.dumps(httpx.get('{url}').json()))"],env));(R/(prefix+'-'+suffix+'.json')).write_text(json.dumps(value,indent=2),encoding='utf-8')
  s=json.loads((R/(prefix+'-summary.json')).read_text());print(name,'EXIT',proc.returncode,'SEND',s['metrics']['send_ms']['values'],'REPLIES',s['metrics'].get('received_replies',{}).get('values'),flush=True)
 finally:
  subprocess.run(C+['stop','api','ai','gms-budget'],env=env,check=True,cwd=ROOT);subprocess.run(C+['rm','-f','api','ai','gms-budget'],env=env,check=True,cwd=ROOT)
 if proc.returncode:raise RuntimeError('Scenario failed; inspect result')
