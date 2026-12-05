import pathlib,subprocess,json
ROOT=pathlib.Path(__file__).resolve().parents[2]; P=ROOT/'infra/loadtest'; OUT=P/'results'
C=['docker','compose','-f',str(P/'compose.smoke.yaml')]
def run(args,**kw):return subprocess.run(args,cwd=ROOT,check=True,**kw)
def output(args):return run(args,capture_output=True,text=True,encoding='utf-8').stdout
if output(['git','branch','--show-current']).strip()!='test/S15P31C109-427-isolated-load-smoke':raise RuntimeError('Wrong branch')
if list(OUT.glob('journey-20261122-*')):raise RuntimeError('Preserve existing journey results')
api=json.loads(output(['docker','inspect','peachtalk-427-smoke-api-1']))[0]
for service in ('api','db','redis'):
 obj=json.loads(output(['docker','inspect','peachtalk-427-smoke-'+service+'-1']))[0]
 if obj['Config']['Labels'].get('com.docker.compose.project')!='peachtalk-427-smoke':raise RuntimeError('Wrong project')
env=dict(x.split('=',1) for x in api['Config']['Env'] if '=' in x)
if env.get('AI_CLIENT')!='fake':raise RuntimeError('This bounded smoke requires fake AI')
if not json.loads(output(['docker','network','inspect','peachtalk-427-smoke_default']))[0]['Internal']:raise RuntimeError('Network not isolated')
fixtures=json.loads((OUT/'scale-fixtures.json').read_text(encoding='utf-8'))
ids=','.join(str(int(f['memberId'])) for f in fixtures)
def snapshot():
 q=f"SELECT json_build_object('members',(SELECT count(*) FROM members),'rooms',(SELECT count(*) FROM conversations),'messages',(SELECT count(*) FROM messages),'original_messages_md5',(SELECT md5(string_agg(md5(row(m.*)::text),'' ORDER BY m.id)) FROM messages m WHERE conversation_id IN (SELECT id FROM conversations WHERE member_id IN ({ids}))),'original_rooms_md5',(SELECT md5(string_agg(md5(row(c.*)::text),'' ORDER BY c.id)) FROM conversations c WHERE member_id IN ({ids})));"
 return json.loads(output(C+['exec','-T','db','psql','-U','peachtalk_ci','-d','peachtalk_ci','-At','-c',q]))
before=snapshot(); old=json.loads((P/'shared-2026-11-20.json').read_text(encoding='utf-8'))['metadata']['before']
assert before['original_messages_md5']==old['messages_md5'] and before['original_rooms_md5']==old['rooms_md5']
with (OUT/'journey-20261122-run.log').open('w',encoding='utf-8') as log:
 run(C+['run','--rm','--no-deps','-v',str(P)+':/scripts/journey:ro','k6','run','/scripts/journey/journey-smoke.js'],stdout=log,stderr=subprocess.STDOUT)
after=snapshot()
assert after['original_messages_md5']==before['original_messages_md5'] and after['original_rooms_md5']==before['original_rooms_md5']
assert [after[k]-before[k] for k in ('members','rooms','messages')]==[1,1,11]
(OUT/'journey-20261122-metadata.json').write_text(json.dumps({'before':before,'after':after,'original_fixture_unchanged':True,'ai_mode':'fake','image':api['Image']},indent=2),encoding='utf-8')
print('PASS: 1 VU, five send/reply turns, original fixture preserved, +1 account/+1 room/+11 messages')
