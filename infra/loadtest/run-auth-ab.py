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
def k6(vus,mode,phase,seconds):
    name=f'peachtalk-427-ab-{vus}-{mode}-{phase}'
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
        '-v',str(ROOT/'infra/loadtest/auth-ab.js')+':/scripts/auth-ab.js:ro',
        '-e','AUTH_MODE='+mode,'-e','TEST_VUS='+str(vus),'-e','TEST_PHASE='+phase,'-e','TEST_SECONDS='+str(seconds),
        'k6','run','/scripts/auth-ab.js']
    print(f'START {vus} VU {mode} {phase} {seconds}s',flush=True)
    try:
        with (OUT/f'ab-{vus}vu-{mode}-{phase}.log').open('w',encoding='utf-8') as log:
            run(args,stdout=log,stderr=subprocess.STDOUT)
    finally:
        stop.set()
        if phase=='measure':
            monitor.join(timeout=15)
            (OUT/f'ab-{vus}vu-{mode}-resources.json').write_text(json.dumps(rows,indent=2),encoding='utf-8')
    print(f'PASS {vus} VU {mode} {phase}',flush=True)
verify()
import hashlib
if list(OUT.glob('ab-*.json')): raise RuntimeError('AB results already exist; preserve them before rerun')
fixtures=json.loads((OUT/'session-fixtures.json').read_text(encoding='utf-8-sig'))
if len(fixtures)!=10 or any(len(f['rooms'])!=3 or any(r['total']!=1000 for r in f['rooms']) for f in fixtures):
    raise RuntimeError('Expected unchanged expanded fixture: 10 accounts, 3 rooms each, 1000 messages per room')
def db_state():
    query="""SELECT json_build_object(
'members',(SELECT count(*) FROM members),
'conversations',(SELECT count(*) FROM conversations),
'messages',(SELECT count(*) FROM messages),
'message_fingerprint',(SELECT md5(string_agg(md5(row(m.*)::text),'' ORDER BY id)) FROM messages m),
'conversation_fingerprint',(SELECT md5(string_agg(md5(row(c.*)::text),'' ORDER BY id)) FROM conversations c));
"""
    return json.loads(run(COMPOSE+['exec','-T','db','psql','-U','peachtalk_ci','-d','peachtalk_ci','-At','-c',query],
        capture_output=True,text=True,encoding='utf-8').stdout)
def redis_size():
    return int(run(COMPOSE+['exec','-T','redis','redis-cli','DBSIZE'],capture_output=True,text=True).stdout.strip())
baseline=db_state()
if (baseline['members'],baseline['conversations'],baseline['messages'])!=(11,31,30013):
    raise RuntimeError('Unexpected database size')
meta={'database_before':baseline,'fixture_sha256':hashlib.sha256((OUT/'session-fixtures.json').read_bytes()).hexdigest(),
      'sequence':[],'api_image':docker_output(['inspect',SERVICES[0],'--format','{{.Image}}']).strip()}
(OUT/'ab-metadata.json').write_text(json.dumps(meta,indent=2),encoding='utf-8')
for vus,modes in ((1,('reuse','repeat')),(5,('repeat','reuse')),(10,('reuse','repeat'))):
    for mode in modes:
        verify()
        if db_state()!=baseline: raise RuntimeError('Fixture changed before trial')
        if docker_output(['inspect',SERVICES[0],'--format','{{.Image}}']).strip()!=meta['api_image']:
            raise RuntimeError('API image changed')
        run(COMPOSE+['restart','api'],stdout=subprocess.DEVNULL)
        run(COMPOSE+['exec','-T','redis','redis-cli','FLUSHDB'],stdout=subprocess.DEVNULL)
        with (OUT/f'ab-{vus}vu-{mode}-health.log').open('w',encoding='utf-8') as log:
            run(COMPOSE+['run','--rm','--no-deps','k6','run','--iterations','1','/results/health.js'],
                stdout=log,stderr=subprocess.STDOUT)
        item={'vus':vus,'mode':mode,'redis_keys_before_warmup':redis_size()}
        k6(vus,mode,'warmup',30)
        item['redis_keys_before_measure']=redis_size()
        k6(vus,mode,'measure',120)
        item['redis_keys_after_measure']=redis_size()
        item['database_unchanged']=db_state()==baseline
        if not item['database_unchanged']: raise RuntimeError('Fixture changed during trial')
        meta['sequence'].append(item)
        (OUT/'ab-metadata.json').write_text(json.dumps(meta,indent=2),encoding='utf-8')
        print('VERIFIED '+str(vus)+' '+mode+' database unchanged',flush=True)
print('ALL SIX AUTH AB TRIALS COMPLETE',flush=True)

