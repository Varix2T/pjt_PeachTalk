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
    name=f'peachtalk-427-scale-20261120-{vus}-{phase}'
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
        '-v',str(ROOT/'infra/loadtest/scale-session.js')+':/scripts/scale-session.js:ro',
        '-e','TEST_VUS='+str(vus),'-e','TEST_PHASE='+phase,'-e','TEST_SECONDS='+str(seconds),
        'k6','run','/scripts/scale-session.js']
    print(f'START {vus} VU {phase} {seconds}s',flush=True)
    try:
        with (OUT/f'scale-20261120-{vus}vu-{phase}.log').open('w',encoding='utf-8') as log:
            run(args,stdout=log,stderr=subprocess.STDOUT)
    finally:
        stop.set()
        if phase=='measure':
            monitor.join(timeout=15)
            (OUT/f'scale-20261120-{vus}vu-resources.json').write_text(json.dumps(rows,indent=2),encoding='utf-8')
    print(f'PASS {vus} VU {phase}',flush=True)
def fingerprint():
    q="SELECT json_build_object('members',(SELECT count(*) FROM members),'rooms',(SELECT count(*) FROM conversations),'messages',(SELECT count(*) FROM messages),'messages_md5',(SELECT md5(string_agg(md5(row(m.*)::text),'' ORDER BY id)) FROM messages m),'rooms_md5',(SELECT md5(string_agg(md5(row(c.*)::text),'' ORDER BY id)) FROM conversations c));"
    return json.loads(run(COMPOSE+['exec','-T','db','psql','-U','peachtalk_ci','-d','peachtalk_ci','-At','-c',q],capture_output=True,text=True).stdout)
def health(label):
    with (OUT/f'scale-20261120-{label}-health.log').open('w',encoding='utf-8') as log:
        run(COMPOSE+['run','--rm','--no-deps','-v',str(ROOT/'infra/loadtest/health-scale.js')+':/scripts/health-scale.js:ro','k6','run','/scripts/health-scale.js'],stdout=log,stderr=subprocess.STDOUT)
verify()
if list(OUT.glob('scale-20261120-*.json')): raise RuntimeError('Preserve previous scale results before rerun')
health('seed')
if fingerprint()['members']!=0: raise RuntimeError('Scale seed requires an empty isolated database; preserve results before resetting it')
with (OUT/'scale-seed.log').open('w',encoding='utf-8') as log:
    run(COMPOSE+['run','--rm','--no-deps','-v',str(ROOT/'infra/loadtest/seed-scale.js')+':/scripts/seed-scale.js:ro','k6','run','/scripts/seed-scale.js'],stdout=log,stderr=subprocess.STDOUT)
seedlog=(OUT/'scale-seed.log').read_text(encoding='utf-8')
match=re.search(r'SCALE_ACCOUNTS=(.*)\" source=console',seedlog)
if not match: raise RuntimeError('Missing seed account output')
old=json.loads(json.loads('\"'+match.group(1)+'\"'))
(OUT/'scale-accounts.json').write_text(json.dumps(old),encoding='utf-8')
if len(old)!=50 or len({f['memberId'] for f in old})!=50: raise RuntimeError('Expected 50 accounts')
ids=','.join(str(int(f['memberId'])) for f in old)
sql=f"""
BEGIN;
CREATE TEMP TABLE fixture_rooms AS SELECT c.id,c.member_id,c.character_id,count(m.id)::integer AS n
FROM conversations c LEFT JOIN messages m ON m.conversation_id=c.id
WHERE c.member_id IN ({ids}) GROUP BY c.id;
DO $$ BEGIN IF (SELECT count(DISTINCT member_id) FROM fixture_rooms)<>50 THEN RAISE EXCEPTION 'Fixture account mismatch'; END IF;
IF EXISTS(SELECT 1 FROM fixture_rooms WHERE n>1000) THEN RAISE EXCEPTION 'Fixture already too large'; END IF; END $$;
INSERT INTO messages(conversation_id,role,text,status,created_at,client_message_id)
SELECT r.id,CASE WHEN g%2=0 THEN 'USER' ELSE 'ASSISTANT' END,
'Historical fixture room '||r.id||' message '||g||' '||repeat('local load test content ',4),
'NORMAL',now(),CASE WHEN g%2=0 THEN 'session427-'||r.id||'-'||g ELSE NULL END
FROM fixture_rooms r CROSS JOIN LATERAL generate_series(r.n+1,1000) g;
WITH ordered AS (SELECT m.id,row_number() OVER(PARTITION BY m.conversation_id ORDER BY m.id) AS n
FROM messages m JOIN fixture_rooms r ON r.id=m.conversation_id)
UPDATE messages m SET created_at=now()-(1000-o.n)*interval '10 minutes' FROM ordered o WHERE m.id=o.id;
WITH ranked AS (SELECT m.id,m.conversation_id,row_number() OVER(PARTITION BY m.conversation_id ORDER BY m.id) AS n
FROM messages m JOIN fixture_rooms r ON r.id=m.conversation_id)
UPDATE conversations c SET last_read_message_id=r.id FROM ranked r WHERE c.id=r.conversation_id AND r.n=900;
COMMIT;
ANALYZE messages;
ANALYZE conversations;
"""
# Explicit stdin SQL targets only the verified disposable database and these ten fixture member IDs.
run(COMPOSE+['exec','-T','db','psql','-U','peachtalk_ci','-d','peachtalk_ci','-v','ON_ERROR_STOP=1'],
    input=sql,text=True,stdout=subprocess.DEVNULL)
query=f"""
WITH selected AS (
SELECT c.id,c.member_id,c.character_id,
 (SELECT count(*) FROM messages WHERE conversation_id=c.id) AS total,
 (SELECT count(*) FROM messages WHERE conversation_id=c.id AND role='ASSISTANT' AND status='NORMAL' AND id>c.last_read_message_id) AS unread,
 (SELECT max(id)::text FROM messages WHERE conversation_id=c.id) AS newest,
 (SELECT json_object_agg(x.id::text,json_build_object('text',x.text,'sender',CASE WHEN x.role='USER' THEN 'user' ELSE 'ai' END))
 FROM (SELECT id,text,role FROM messages WHERE conversation_id=c.id AND status='NORMAL' ORDER BY id DESC LIMIT 60) x) AS expected
FROM conversations c WHERE c.member_id IN ({ids}))
SELECT json_agg(json_build_object('memberId',member_id,'conversationId',id,'characterId',character_id::text,
'total',total,'unreadCount',unread,'newestId',newest,'expected',expected) ORDER BY member_id,character_id) FROM selected;
"""
raw=run(COMPOSE+['exec','-T','db','psql','-U','peachtalk_ci','-d','peachtalk_ci','-At','-c',query],
    capture_output=True,text=True,encoding='utf-8').stdout
rooms=json.loads(raw)
if any(r['total']!=1000 or len(r['expected'])!=60 for r in rooms): raise RuntimeError('Invalid expanded fixture')
fixtures=[{'memberId':f['memberId'],'email':f['email'],'password':f['password'],
    'rooms':[r for r in rooms if r['memberId']==f['memberId']]} for f in old]
(OUT/'scale-fixtures.json').write_text(json.dumps(fixtures),encoding='utf-8')
print(f'EXPANDED FIXTURES: 50 accounts, {len(rooms)} rooms, {len(rooms)*1000} messages',flush=True)

before=fingerprint()
metadata={'before':before,'stages':[],'host':json.loads(docker_output(['info','--format','{{json .}}']))['NCPU'],'image':json.loads(docker_output(['inspect',SERVICES[0]]))[0]['Image']}
meta=OUT/'scale-20261120-metadata.json'
meta.write_text(json.dumps(metadata,indent=2),encoding='utf-8')
k6(1,'warmup',10)
for vus in (20,30,50):
    verify()
    if fingerprint()!=before: raise RuntimeError('Dataset changed')
    run(COMPOSE+['restart','api'],stdout=subprocess.DEVNULL)
    run(COMPOSE+['exec','-T','redis','redis-cli','FLUSHDB'],stdout=subprocess.DEVNULL)
    health(str(vus))
    k6(vus,'warmup',60)
    k6(vus,'measure',300)
    after=fingerprint()
    metadata['stages'].append({'vus':vus,'after':after,'unchanged':after==before})
    meta.write_text(json.dumps(metadata,indent=2),encoding='utf-8')
    if after!=before: raise RuntimeError('Dataset changed')
print('ALL SCALE STAGES COMPLETE',flush=True)
