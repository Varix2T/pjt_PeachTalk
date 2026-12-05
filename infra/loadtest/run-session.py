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
    name=f'peachtalk-427-session-{vus}-{phase}'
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
        '-v',str(ROOT/'infra/loadtest/app-session.js')+':/scripts/app-session.js:ro',
        '-e','TEST_VUS='+str(vus),'-e','TEST_PHASE='+phase,'-e','TEST_SECONDS='+str(seconds),
        'k6','run','/scripts/app-session.js']
    print(f'START {vus} VU {phase} {seconds}s',flush=True)
    try:
        with (OUT/f'session-{vus}vu-{phase}.log').open('w',encoding='utf-8') as log:
            run(args,stdout=log,stderr=subprocess.STDOUT)
    finally:
        stop.set()
        if phase=='measure':
            monitor.join(timeout=15)
            (OUT/f'session-{vus}vu-resources.json').write_text(json.dumps(rows,indent=2),encoding='utf-8')
    print(f'PASS {vus} VU {phase}',flush=True)
verify()
if list(OUT.glob('session-*.json')): raise RuntimeError('Session results exist; preserve them before rerun')
old=json.loads((OUT/'comparison-fixtures.json').read_text(encoding='utf-8-sig'))
if len(old)!=10 or len({f['memberId'] for f in old})!=10: raise RuntimeError('Expected ten distinct fixture accounts')
ids=','.join(str(int(f['memberId'])) for f in old)
with (OUT/'session-open-rooms.log').open('w',encoding='utf-8') as log:
    run(COMPOSE+['run','--rm','--no-deps','-v',str(ROOT/'infra/loadtest/open-session-rooms.js')+':/scripts/open-session-rooms.js:ro',
        'k6','run','/scripts/open-session-rooms.js'],stdout=log,stderr=subprocess.STDOUT)
sql=f"""
BEGIN;
CREATE TEMP TABLE fixture_rooms AS SELECT c.id,c.member_id,c.character_id,count(m.id)::integer AS n
FROM conversations c LEFT JOIN messages m ON m.conversation_id=c.id
WHERE c.member_id IN ({ids}) GROUP BY c.id;
DO $$ BEGIN IF (SELECT count(DISTINCT member_id) FROM fixture_rooms)<>10 THEN RAISE EXCEPTION 'Fixture account mismatch'; END IF;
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
(OUT/'session-fixtures.json').write_text(json.dumps(fixtures),encoding='utf-8')
print(f'EXPANDED FIXTURES: 10 accounts, {len(rooms)} rooms, {len(rooms)*1000} messages',flush=True)
for vus in (1,5,10):
    verify()
    run(COMPOSE+['restart','api'],stdout=subprocess.DEVNULL)
    run(COMPOSE+['exec','-T','redis','redis-cli','FLUSHDB'],stdout=subprocess.DEVNULL)
    with (OUT/f'session-{vus}vu-health.log').open('w',encoding='utf-8') as log:
        run(COMPOSE+['run','--rm','--no-deps','k6','run','--iterations','1','/results/health.js'],stdout=log,stderr=subprocess.STDOUT)
    k6(vus,'warmup',30)
    k6(vus,'measure',120)
print('ALL SESSION STAGES COMPLETE',flush=True)

