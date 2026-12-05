"""Create a disposable, internally networked integration fixture.

Run only from an approved verification workspace, as root. Never reads
production application settings, credentials, or rows. Reuses sealed CI images.
"""
import base64
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time

import deploy_backend as b
import deploy_services as common


def prepare(root, manifest):
    # This fixture must never start another host nginx alongside production.
    # Separate ports do not isolate nginx's compiled-in temporary directories.
    if Path('/etc/nginx/sites-enabled/peachtalk').exists():
        raise ValueError('Verification fixture is forbidden on the production nginx host')
    root = Path(root).resolve()
    if not str(root).startswith('/srv/peachtalk/agent/work/verification/slots-v2-'):
        raise ValueError('Only the isolated verification root is permitted')
    if (root / 'fixture.json').exists():
        raise ValueError('Existing fixture must be inspected, not overwritten')
    root.mkdir(parents=True, mode=0o700, exist_ok=True)
    project = 'peachtalk-slots-check'
    password = secrets.token_hex(24)
    private = subprocess.check_output(['openssl','genpkey','-algorithm','RSA','-pkeyopt','rsa_keygen_bits:2048'], stderr=subprocess.DEVNULL)
    public = subprocess.check_output(['openssl','pkey','-pubout'], input=private, stderr=subprocess.DEVNULL)
    env = dict(SPRING_PROFILES_ACTIVE='local', DB_HOST='db', DB_NAME='peachtalk', DB_USERNAME='peachtalk_admin', DB_PASSWORD=password,
               REDIS_HOST='redis', SPRING_DATA_REDIS_PASSWORD=password,
               SPRING_CONFIG_IMPORT='optional:file:/not-present',
               JWT_PRIVATE_KEY=private.decode(), JWT_PUBLIC_KEY=public.decode(),
               AI_CLIENT='fastapi', AI_BASE_URL='http://ai:8000', AI_GUARDRAIL_CLIENT='fake',
               STORAGE_TYPE='fake', PAYMENT_GATEWAY='fake', MAIL_CLIENT='fake',
               RENEWAL_ENABLED='false', FIRST_PAYMENT_RECOVERY_ENABLED='false',
               SPRING_JPA_SHOW_SQL='false')
    ai_env = dict(APP_ENV='local', APP_TIMEZONE='Asia/Seoul',
                  DATABASE_URL=f'postgresql+psycopg://peachtalk_admin:{password}@db:5432/peachtalk',
                  MEMORY_WORKER_ENABLED='false', PYTHONPATH='/app:/verification', GMS_KEY='')
    (root / 'ai_fixture.py').write_text('''from contextlib import asynccontextmanager
from types import SimpleNamespace
from zoneinfo import ZoneInfo
import uvicorn
from main import app
from app.guardrail.service import get_guardrail_service
from app.guardrail.schemas import GuardrailResult
from app.persona import chat_service
from app.persona.gms import ModelResult
class Guard:
    def check_input(self, request): return GuardrailResult(blocked=False, reason=None, message=None)
    def check_output(self, request): return GuardrailResult(blocked=False, reason=None, message=None)
class Model:
    settings = SimpleNamespace(tz=ZoneInfo('Asia/Seoul'))
    @asynccontextmanager
    async def connection(self): yield self
    async def generate_result(self, messages):
        return ModelResult(text='{"text":"Isolated delivery verification.","emotion":"neutral"}', model='isolated-fixture')
app.dependency_overrides[get_guardrail_service] = lambda: Guard()
app.dependency_overrides[chat_service.get_chat_generator] = lambda: Model()
uvicorn.run(app, host='0.0.0.0', port=8000)
''')
    mount = {'type':'bind','source':str(root),'target':'/verification','read_only':True,'bind':{'create_host_path':False}}
    def service(image, **kwargs):
        return dict(image=image, pull_policy='never', restart='no', networks=['data'], **kwargs)
    services = {
        'db':service('pgvector/pgvector:0.8.7-pg17',environment=dict(POSTGRES_DB='peachtalk', POSTGRES_USER='peachtalk_admin',POSTGRES_PASSWORD=password),tmpfs=['/var/lib/postgresql/data']),
        'redis':service('redis:7.4',command=['redis-server','--requirepass',password,'--save','','--appendonly','no'],tmpfs=['/data']),
        'backend':service(manifest['images']['backend'],environment=env,ports=['127.0.0.1:28180:8080']),
        'ai':service(manifest['images']['ai'],environment=ai_env,command=['python','/verification/ai_fixture.py'],volumes=[mount]),
        'ai-worker':service(manifest['images']['ai'],environment=ai_env,command=['python','-m','app.memory.jobs'],volumes=[mount]),
        'batch':service(manifest['images']['batch'],environment=dict(env,AI_CLIENT='fake', PUSH_CLIENT='fake',SPRING_MAIN_KEEP_ALIVE='true',PEACHTALK_PROACTIVE_SCANCRON='-',PEACHTALK_PROACTIVE_SENDCRON='-')),
    }
    compose = root/'fixture.json'
    common.save(compose, {'services':services,'networks':{'data':{'name':project+'_data','internal':True}}})
    common.compose(compose,project,'config','--quiet')
    common.compose(compose,project,'up','-d','--no-build','--pull','never','db','redis')
    db = project+'-db-1'
    common.wait_until(lambda: b.docker('exec',db,'pg_isready','-U','peachtalk_admin','-d','peachtalk'))
    b.docker('exec',db,'psql','-X','-v','ON_ERROR_STOP=1','-U','peachtalk_admin','-d','peachtalk','-c','CREATE SCHEMA ai; CREATE SCHEMA batch; CREATE EXTENSION IF NOT EXISTS vector;')
    common.compose(compose,project,'run','--rm','--no-deps','-T','ai','python','-m','alembic','upgrade','head')
    common.compose(compose,project,'up','-d','--no-build','--pull','never','ai','backend')
    # Docker 29 does not publish ports on an internal-only bridge. Forward
    # inbound loopback requests into this bridge without giving apps egress.
    relay = root/'loopback_bridge.py'
    relay.write_text('''import json,socket,socketserver,subprocess,select,threading
class Handler(socketserver.BaseRequestHandler):
    def handle(self):
        try:
            c=json.loads(subprocess.check_output(['docker','inspect',self.server.target],stderr=subprocess.DEVNULL))[0]
            ip=next(iter(c['NetworkSettings']['Networks'].values()))['IPAddress']
            with socket.create_connection((ip,8080),timeout=5) as upstream:
                sockets=[self.request,upstream]
                while True:
                    ready,_,_=select.select(sockets,[],[],65)
                    if not ready: return
                    for incoming in ready:
                        data=incoming.recv(65536)
                        if not data: return
                        (upstream if incoming is self.request else self.request).sendall(data)
        except Exception: return
class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address=True
    daemon_threads=True
servers=[]
for port,name in [(28180,'peachtalk-slots-check-backend-1'),(28184,'peachtalk-slots-check-slots-blue-api-blue-1'),(28185,'peachtalk-slots-check-slots-green-api-green-1')]:
    s=Server(('127.0.0.1',port),Handler);s.target=name;servers.append(s)
    threading.Thread(target=s.serve_forever,daemon=True).start()
threading.Event().wait()
''')
    with (root/'relay.log').open('ab') as output:
        process=subprocess.Popen([sys.executable,str(relay)],stdin=subprocess.DEVNULL,stdout=output,stderr=output,start_new_session=True)
    (root/'relay.pid').write_text(str(process.pid))
    common.wait_until(lambda:b.healthy('http://127.0.0.1:28180/api/health'),180)
    common.compose(compose,project,'up','-d','--no-build','--pull','never','batch','ai-worker')
    common.wait_until(lambda: 'Started ' in b.docker('logs',project+'-batch-1'),180)
    upstream=root/'upstream.conf'
    upstream.write_text('server 127.0.0.1:28180;\n')
    nginx=root/'nginx.conf'
    nginx.write_text(f'''pid {root}/nginx.pid;
error_log {root}/nginx-error.log;
events {{worker_connections 256;}}
http {{
    access_log off;
    upstream isolated_api {{include {upstream};}}
    server {{ listen 127.0.0.1:28188;
      location / {{proxy_pass http://isolated_api; proxy_set_header Host $host; proxy_read_timeout 60s;}}
    }}
}}
''')
    b.run('nginx','-p',str(root)+'/', '-c',str(nginx),'-t')
    b.run('nginx','-p',str(root)+'/', '-c',str(nginx))
    state=root/'state';state.mkdir(mode=0o700)
    config=dict(root=str(state),db=db,names={n:project+'-'+n+'-1' for n in ['backend','ai','ai-worker','batch']},
                protected=[db,project+'-redis-1'],initial_port=28180,ports={'blue':28184,'green':28185},workers=1,
                project_prefix=project+'-slots',upstream=str(upstream),public_health='http://127.0.0.1:28188/api/health',
                nginx=['nginx','-p',str(root)+'/', '-c',str(nginx)],lock=str(root/'deploy.lock'))
    common.save(root/'runtime.json',config)
    common.save(root/'service-manifest.json',manifest)
    common.wait_until(lambda: b.healthy(config['public_health']))
    print('ISOLATED_FIXTURE_READY', flush=True)


if __name__=='__main__':
    os.umask(0o077)
    prepare(sys.argv[1],json.loads(Path(sys.argv[2]).read_text()))
