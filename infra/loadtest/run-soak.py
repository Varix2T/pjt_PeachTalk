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
    name=f'peachtalk-427-soak-20261120-{vus}-{phase}'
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
            if len(rows)%120==0 and rows:
                (OUT/f'soak-20261120-{vus}vu-resources-live.json').write_text(json.dumps(rows),encoding='utf-8')
            stop.wait(0.5)
    monitor=threading.Thread(target=sample,daemon=True)
    if phase=='measure': monitor.start()
    args=COMPOSE+['run','--rm','--no-deps','--name',name,
        '-v',str(ROOT/'infra/loadtest/soak-session.js')+':/scripts/soak-session.js:ro',
        '-e','RESULT_PREFIX=soak-20261120','-e','TEST_VUS='+str(vus),'-e','TEST_PHASE='+phase,'-e','TEST_SECONDS='+str(seconds),
        'k6','run','/scripts/soak-session.js']
    print(f'START {vus} VU {phase} {seconds}s',flush=True)
    try:
        with (OUT/f'soak-20261120-{vus}vu-{phase}.log').open('w',encoding='utf-8') as log:
            run(args,stdout=log,stderr=subprocess.STDOUT)
    finally:
        stop.set()
        if phase=='measure':
            monitor.join(timeout=15)
            (OUT/f'soak-20261120-{vus}vu-resources.json').write_text(json.dumps(rows,indent=2),encoding='utf-8')
    print(f'PASS {vus} VU {phase}',flush=True)
def fingerprint():
    q="SELECT json_build_object('members',(SELECT count(*) FROM members),'rooms',(SELECT count(*) FROM conversations),'messages',(SELECT count(*) FROM messages),'messages_md5',(SELECT md5(string_agg(md5(row(m.*)::text),'' ORDER BY id)) FROM messages m),'rooms_md5',(SELECT md5(string_agg(md5(row(c.*)::text),'' ORDER BY id)) FROM conversations c));"
    return json.loads(run(COMPOSE+['exec','-T','db','psql','-U','peachtalk_ci','-d','peachtalk_ci','-At','-c',q],capture_output=True,text=True).stdout)
def health(label):
    with (OUT/f'soak-20261120-{label}-health.log').open('w',encoding='utf-8') as log:
        run(COMPOSE+['run','--rm','--no-deps','-v',str(ROOT/'infra/loadtest/health-scale.js')+':/scripts/health-scale.js:ro','k6','run','/scripts/health-scale.js'],stdout=log,stderr=subprocess.STDOUT)
verify()
if list(OUT.glob('soak-20261120-*')): raise RuntimeError('Preserve existing soak results')
before=fingerprint()
old=json.loads((ROOT/'infra/loadtest/shared-2026-11-20.json').read_text(encoding='utf-8'))
if before!=old['metadata']['before']: raise RuntimeError('Dataset differs')
image=json.loads(docker_output(['inspect',SERVICES[0]]))[0]['Image']
if image!=old['metadata']['image']: raise RuntimeError('Image differs')
meta={'before':before,'image':image,'warmup_seconds':60,'measurement_seconds':1800,'vus':100,'refresh_policy':'60 seconds before JWT exp'}
health('smoke')
k6(1,'smoke',10)
run(COMPOSE+['restart','api'],stdout=subprocess.DEVNULL)
run(COMPOSE+['exec','-T','redis','redis-cli','FLUSHDB'],stdout=subprocess.DEVNULL)
health('100')
k6(100,'warmup',60)
k6(100,'measure',1800)
after=fingerprint()
meta.update(after=after,unchanged=before==after)
(OUT/'soak-20261120-metadata.json').write_text(json.dumps(meta,indent=2),encoding='utf-8')
if before!=after: raise RuntimeError('Dataset changed')
print('SOAK COMPLETE',flush=True)
