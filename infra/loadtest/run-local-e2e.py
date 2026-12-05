from pathlib import Path
import subprocess,json,os,time
P=Path(__file__).resolve().parent;R=P/'results';C=['docker','compose','-f',str(P/'compose.local-e2e.yaml')]
def out(args,env):return subprocess.check_output(args,env=env,text=True,encoding='utf-8')
for mode in ['legacy','fixed']:
 target=R/('local-e2e-'+mode+'-20261123-summary.json');assert not target.exists()
 env=dict(os.environ,PROXY_MODE=mode)
 subprocess.run(C+['up','-d','db','redis','gms-budget','ai','api'],env=env,check=True)
 # Wait for readiness without any model calls.
 code="import httpx; assert httpx.get('http://localhost:8000/health/db').status_code==200; assert httpx.get('http://api:8080/api/characters').status_code in (200,401,403); a=httpx.get('https://gms-budget:8001/audit').json(); assert a['attempted']==0"
 for i in range(30):
  check=subprocess.run(C+['exec','-T','ai','python','-c',code],env=env,capture_output=True)
  if check.returncode==0:break
  time.sleep(1)
 else:raise RuntimeError('Readiness failed')
 network=json.loads(out(['docker','network','inspect','peachtalk-427-gms200_default'],env))[0];assert network['Internal']
 for service in ['ai','api','gms-budget']:
  d=json.loads(out(['docker','inspect','peachtalk-427-gms200-'+service+'-1'],env))[0]
  assert list(d['NetworkSettings']['Networks'])==['peachtalk-427-gms200_default']
 with (R/('local-e2e-'+mode+'-20261123-run.log')).open('w',encoding='utf-8') as log:
  result=subprocess.run(C+['run','--rm','--no-deps','-v',str(P)+':/scripts/journey:ro','k6','run','/scripts/journey/local-e2e-'+mode+'.js'],env=env,stdout=log,stderr=subprocess.STDOUT)
 a=json.loads(out(C+['exec','-T','ai','python','-c',"import httpx,json; print(json.dumps(httpx.get('https://gms-budget:8001/audit').json()))"],env))
 (R/('local-e2e-'+mode+'-20261123-audit.json')).write_text(json.dumps(a,indent=2),encoding='utf-8')
 summary=json.loads(target.read_text());print(mode,'EXIT',result.returncode,'SEND',summary['metrics']['send_ms']['values'],'REPLIES',summary['metrics'].get('received_replies',{}).get('values'),'LOCAL_CALLS',a['attempted'],flush=True)
 subprocess.run(C+['stop','api','ai','gms-budget'],env=env,check=True)
 subprocess.run(C+['rm','-f','api','ai','gms-budget'],env=env,check=True)
