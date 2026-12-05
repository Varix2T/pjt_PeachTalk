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
    name=f'peachtalk-427-scale-shared-20261120-{vus}-{phase}'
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
        '-v',str(ROOT/'infra/loadtest/shared-session.js')+':/scripts/shared-session.js:ro',
        '-e','RESULT_PREFIX=scale-shared-20261120','-e','TEST_VUS='+str(vus),'-e','TEST_PHASE='+phase,'-e','TEST_SECONDS='+str(seconds),
        'k6','run','/scripts/shared-session.js']
    print(f'START {vus} VU {phase} {seconds}s',flush=True)
    try:
        with (OUT/f'scale-shared-20261120-{vus}vu-{phase}.log').open('w',encoding='utf-8') as log:
            run(args,stdout=log,stderr=subprocess.STDOUT)
    finally:
        stop.set()
        if phase=='measure':
            monitor.join(timeout=15)
            (OUT/f'scale-shared-20261120-{vus}vu-resources.json').write_text(json.dumps(rows,indent=2),encoding='utf-8')
    print(f'PASS {vus} VU {phase}',flush=True)
def fingerprint():
    q="SELECT json_build_object('members',(SELECT count(*) FROM members),'rooms',(SELECT count(*) FROM conversations),'messages',(SELECT count(*) FROM messages),'messages_md5',(SELECT md5(string_agg(md5(row(m.*)::text),'' ORDER BY id)) FROM messages m),'rooms_md5',(SELECT md5(string_agg(md5(row(c.*)::text),'' ORDER BY id)) FROM conversations c));"
    return json.loads(run(COMPOSE+['exec','-T','db','psql','-U','peachtalk_ci','-d','peachtalk_ci','-At','-c',q],capture_output=True,text=True).stdout)
def health(label):
    with (OUT/f'scale-shared-20261120-{label}-health.log').open('w',encoding='utf-8') as log:
        run(COMPOSE+['run','--rm','--no-deps','-v',str(ROOT/'infra/loadtest/health-scale.js')+':/scripts/health-scale.js:ro','k6','run','/scripts/health-scale.js'],stdout=log,stderr=subprocess.STDOUT)
verify()
if list(OUT.glob('scale-shared-20261120-*')): raise RuntimeError('High-load results already exist')
before=fingerprint()
original=json.loads((OUT/'scale-20261120-metadata.json').read_text())['before']
if before!=original: raise RuntimeError('Dataset differs')
meta={'before':before,'stages':[],'account_mapping':'VU index modulo 50; separate login per VU','image':json.loads(docker_output(['inspect',SERVICES[0]]))[0]['Image']}
for vus in (50,75,100):
    verify()
    if fingerprint()!=before: raise RuntimeError('Dataset differs')
    run(COMPOSE+['restart','api'],stdout=subprocess.DEVNULL)
    run(COMPOSE+['exec','-T','redis','redis-cli','FLUSHDB'],stdout=subprocess.DEVNULL)
    health(str(vus))
    k6(vus,'warmup',60)
    k6(vus,'measure',300)
    after=fingerprint()
    meta['stages'].append({'vus':vus,'after':after,'unchanged':before==after})
    (OUT/'scale-shared-20261120-metadata.json').write_text(json.dumps(meta,indent=2),encoding='utf-8')
    if before!=after: raise RuntimeError('Dataset changed')
print('HIGH LOAD COMPLETE',flush=True)
