"""Run only the local 427 Compose project; collect raw Docker stats, never credentials."""
import json, pathlib, re, subprocess, threading, time, datetime
ROOT=pathlib.Path(__file__).resolve().parents[2]
OUT=ROOT/'infra/loadtest/results'
COMPOSE=['docker','compose','-f',str(ROOT/'infra/loadtest/compose.smoke.yaml')]
SERVICES=['peachtalk-427-smoke-'+x+'-1' for x in ('api','db','redis')]
def run(args, **kwargs):
    return subprocess.run(args,cwd=ROOT,check=True,**kwargs)
def docker_output(args):
    return run(['docker']+args,capture_output=True,text=True,encoding='utf-8').stdout
def verify():
    branch=run(['git','branch','--show-current'],capture_output=True,text=True).stdout.strip()
    if branch!='test/S15P31C109-427-isolated-load-smoke': raise RuntimeError('Wrong branch')
    for name in SERVICES:
        obj=json.loads(docker_output(['inspect',name]))[0]
        if obj['Config']['Labels'].get('com.docker.compose.project')!='peachtalk-427-smoke':
            raise RuntimeError('Wrong project')
    if not json.loads(docker_output(['network','inspect','peachtalk-427-smoke_default']))[0]['Internal']:
        raise RuntimeError('Network must be internal')
def k6(vus,phase,seconds):
    name=f'peachtalk-427-load-{vus}-{phase}'
    stop=threading.Event()
    rows=[]
    def sample():
        while not stop.is_set():
            t0=time.time()
            p=subprocess.run(['docker','stats','--no-stream','--format','{{json .}}',*SERVICES,name],
                capture_output=True,text=True,encoding='utf-8')
            t1=time.time()
            for line in p.stdout.splitlines():
                try:
                    obj=json.loads(line); obj.update(sample_start_ms=t0*1000,sample_end_ms=t1*1000)
                    rows.append(obj)
                except ValueError: pass
            stop.wait(0.5)
    monitor=threading.Thread(target=sample,daemon=True)
    if phase=='measure': monitor.start()
    args=COMPOSE+['run','--rm','--no-deps','--name',name,
        '-v',str(ROOT/'infra/loadtest/baseline.js')+':/scripts/baseline.js:ro',
        '-e','TEST_VUS='+str(vus),'-e','TEST_PHASE='+phase,'-e','TEST_SECONDS='+str(seconds),
        'k6','run','/scripts/baseline.js']
    print(f'START {vus} VU {phase} {seconds}s',flush=True)
    try:
        with (OUT/f'comparison-{vus}vu-{phase}.log').open('w',encoding='utf-8') as log:
            run(args,stdout=log,stderr=subprocess.STDOUT)
    finally:
        stop.set()
        if phase=='measure':
            monitor.join(timeout=15)
            (OUT/f'comparison-{vus}vu-resources.json').write_text(json.dumps(rows,indent=2),encoding='utf-8')
    print(f'PASS {vus} VU {phase}',flush=True)
verify()
# Abort before writes if any outputs already exist. Preserve previous evidence.
if list(OUT.glob('comparison-*.json')): raise RuntimeError('Comparison outputs exist; archive them before rerun')
seed_args=COMPOSE+['run','--rm','--no-deps',
    '-v',str(ROOT/'infra/loadtest/seed-comparison.js')+':/scripts/seed-comparison.js:ro',
    'k6','run','/scripts/seed-comparison.js']
with (OUT/'comparison-seed.log').open('w',encoding='utf-8') as log:
    run(seed_args,stdout=log,stderr=subprocess.STDOUT)
raw=(OUT/'comparison-seed.log').read_text(encoding='utf-8')
line=next(x for x in raw.splitlines() if 'FIXTURE_JSON=' in x)
# k6 text logger escapes the JSON within its msg string.
encoded=re.search(r'msg=(".*") source=console',line).group(1)
fixtures=json.loads(json.loads(encoded).split('FIXTURE_JSON=',1)[1])
if len(fixtures)!=10 or any(len(f['expected'])!=13 for f in fixtures): raise RuntimeError('Unexpected fixture size')
(OUT/'comparison-fixtures.json').write_text(json.dumps(fixtures),encoding='utf-8')
print('FIXTURES READY: 10 accounts, 10 rooms, 130 messages (plus prior smoke fixture)',flush=True)
for vus in (1,5,10):
    verify()
    run(COMPOSE+['restart','api'],stdout=subprocess.DEVNULL)
    # Only this isolated Redis; reset login refresh-token accumulation for comparable starts.
    run(COMPOSE+['exec','-T','redis','redis-cli','FLUSHDB'],stdout=subprocess.DEVNULL)
    # health check from same isolated network via k6, without publishing host ports
    health="import http from 'k6/http'; import {sleep,fail} from 'k6'; export default function(){for(let i=0;i<45;i++){if(http.get('http://api:8080/api/health').status===200)return;sleep(1);}fail('API not ready');}"
    (OUT/'health.js').write_text(health,encoding='utf-8')
    with (OUT/f'comparison-{vus}vu-health.log').open('w',encoding='utf-8') as log:
        run(COMPOSE+['run','--rm','--no-deps','k6','run','--iterations','1','/results/health.js'],stdout=log,stderr=subprocess.STDOUT)
    k6(vus,'warmup',30)
    k6(vus,'measure',120)
print('ALL THREE STAGES COMPLETE',flush=True)

