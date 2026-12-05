from pathlib import Path
import subprocess,json
ROOT=Path(__file__).resolve().parents[2]; P=ROOT/'infra/loadtest'; R=P/'results'; C=['docker','compose','-f',str(P/'compose.gms-fixed1.yaml')]
def run(args,**kw):return subprocess.run(args,cwd=ROOT,check=True,**kw)
def out(args):return run(args,capture_output=True,text=True,encoding='utf-8').stdout
if out(['git','branch','--show-current']).strip()!='test/S15P31C109-427-isolated-load-smoke':raise RuntimeError('Wrong branch')
if (R/'gms-fixed1-20261123-summary.json').exists() or (R/'gms-fixed1-20261123-audit.json').exists():raise RuntimeError('Preserve GMS evidence; do not repeat paid calls')
old=json.loads(out(['docker','inspect','peachtalk-427-smoke-api-1']))[0]
assert 'AI_CLIENT=fake' in old['Config']['Env']
for s in ('api','ai','db','redis','gms-budget'):
 z=json.loads(out(['docker','inspect','peachtalk-427-gms200-'+s+'-1']))[0]
 assert z['Config']['Labels']['com.docker.compose.project']=='peachtalk-427-gms200'
 if s=='api':assert 'AI_CLIENT=fastapi' in z['Config']['Env']
 if s=='ai':assert 'MEMORY_WORKER_ENABLED=false' in z['Config']['Env']
assert json.loads(out(['docker','network','inspect','peachtalk-427-gms200_default']))[0]['Internal']
def audit():
 return json.loads(out(C+['exec','-T','ai','python','-c',"import httpx,json; print(json.dumps(httpx.get('https://gms-budget:8001/audit').json()))"]))
initial=audit();assert initial['attempted']==0 and initial['limit']==3
try:
 with (R/'gms-fixed1-20261123-run.log').open('w',encoding='utf-8') as log:
  proc=subprocess.run(C+['run','--rm','--no-deps','-v',str(P)+':/scripts/journey:ro','k6','run','/scripts/journey/gms-fixed1-journey.js'],cwd=ROOT,stdout=log,stderr=subprocess.STDOUT)
finally:
 a=audit();(R/'gms-fixed1-20261123-audit.json').write_text(json.dumps(a,indent=2),encoding='utf-8')
 print('AUDIT',a['attempted'],'budget_rejections',a['budget_rejections'],flush=True)
current=json.loads(out(['docker','inspect','peachtalk-427-smoke-api-1']))[0]
assert current['Id']==old['Id'] and current['Config']['Env']==old['Config']['Env']
q="SELECT json_build_object('members',(SELECT count(*) FROM members),'conversations',(SELECT count(*) FROM conversations),'messages',(SELECT count(*) FROM messages),'queued_memory_jobs',(SELECT count(*) FROM ai.memory_jobs WHERE status='queued'));"
state=json.loads(out(C+['exec','-T','db','psql','-U','peachtalk_ci','-d','peachtalk_ci','-At','-c',q]))
(R/'gms-fixed1-20261123-state.json').write_text(json.dumps({'database':state,'original_fake_api_unchanged':True,'k6_exit_code':proc.returncode},indent=2),encoding='utf-8')
print('STATE',state,'K6_EXIT',proc.returncode,flush=True)
if proc.returncode:raise SystemExit(proc.returncode)
