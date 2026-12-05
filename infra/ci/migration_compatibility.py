"""Fail-closed compatibility rehearsal for additive PostgreSQL migrations.

No production rows, secrets, host ports or outbound network enter the fixture.
Other DDL and Alembic changes still require explicit reviewed evidence.
"""
import hashlib
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid
import zipfile

import deploy_backend as b

# Cached approvals must be invalidated when fixtures or verifier code change.
POLICY = 'schema-data-rehearsal-v3-' + hashlib.sha256(b''.join(
    Path(__file__).with_name(name).read_bytes() for name in
    ('migration_compatibility.py', 'migration_sql.py')
)).hexdigest()[:16]


class AdditiveSQL:
    """Complete token consumption; no SQL execution or expression/function escape.

    This is an allowlist, not a general SQL parser. PostgreSQL validates the
    accepted DDL in the disposable schema before an approval can be produced.
    """
    token = re.compile(r"\s+|--[^\r\n]*|'(?:[^'\\]|'')*'|[a-z_][a-z0-9_]*|[0-9]+(?:\.[0-9]+)?|<>|!=|<=|>=|[(),;.=<>+-]", re.I)
    identifier = re.compile(r'[a-z_][a-z0-9_]*\Z')

    def __init__(self, sql):
        self.tokens = []
        offset = 0
        while offset < len(sql):
            match = self.token.match(sql, offset)
            if not match:
                self.reject('unsupported token')
            value = match.group()
            offset = match.end()
            if not value.isspace() and not value.startswith('--'):
                self.tokens.append(value if value.startswith("'") else value.lower())
        self.pos = 0

    @staticmethod
    def reject(reason):
        raise ValueError('MANUAL_MIGRATION_REVIEW_REQUIRED: ' + reason)

    def peek(self):
        return self.tokens[self.pos] if self.pos < len(self.tokens) else None

    def take(self, token):
        if self.peek() == token:
            self.pos += 1
            return True
        return False

    def need(self, token):
        if not self.take(token): self.reject('expected ' + token)

    def name(self):
        value = self.peek()
        if value is None or not self.identifier.fullmatch(value): self.reject('unquoted identifier required')
        self.pos += 1
        return value

    def relation(self):
        value = self.name()
        if self.take('.'):
            if value != 'public': self.reject('only public schema additions are automatic')
            value = self.name()
        return value

    def names(self):
        self.need('(')
        result = [self.name()]
        while self.take(','): result.append(self.name())
        self.need(')')
        return result

    def literal(self):
        value = self.peek()
        if value is not None and (value.startswith("'") or re.fullmatch(r'[0-9]+(?:\.[0-9]+)?', value) or value in ('null','true','false')):
            self.pos += 1
        else:
            self.reject('literal default or check operand required')

    def check_operand(self):
        if self.peek() and self.identifier.fullmatch(self.peek()) and self.peek() not in ('null','true','false'):
            self.name()
        else: self.literal()

    def check_expression(self):
        # No function calls, subqueries, casts or user-defined operators.
        if self.take('('):
            self.check_expression()
            self.need(')')
        else:
            self.check_operand()
        if self.peek() in ('=','<>','!=','<','>','<=','>=','like'):
            self.pos += 1
            if self.take('('):
                self.check_expression(); self.need(')')
            else: self.check_operand()
        elif self.take('is'):
            self.take('not'); self.need('null')
        elif self.take('in'):
            self.need('('); self.literal()
            while self.take(','): self.literal()
            self.need(')')
        while self.peek() in ('and','or'):
            self.pos += 1
            self.check_expression()

    def reference(self):
        target = self.relation()
        self.names()
        # Referential actions are deliberately restricted to PostgreSQL defaults.
        return target

    def datatype(self):
        kind = self.name()
        if kind not in ('smallint','integer','int','bigint','text','boolean','uuid','json','jsonb','date','timestamp','timestamptz','varchar','numeric','decimal','real','double','bytea'):
            self.reject('unsupported column type ' + kind)
        if kind == 'double': self.need('precision')
        if kind == 'timestamp' and self.peek() in ('with','without'):
            self.pos += 1; self.need('time'); self.need('zone')
        if kind in ('varchar','numeric','decimal') and self.take('('):
            if not re.fullmatch(r'[1-9][0-9]{0,4}', self.peek() or ''): self.reject('invalid type size')
            self.pos += 1
            if kind != 'varchar' and self.take(','):
                if not re.fullmatch(r'[0-9]{1,5}', self.peek() or ''): self.reject('invalid numeric scale')
                self.pos += 1
            self.need(')')

    def column(self, existing):
        name = self.name()
        self.datatype()
        while self.peek() not in (',',')',';',None):
            if self.take('null'): pass
            elif self.take('references'): self.reference()
            elif not existing and self.take('not'): self.need('null')
            elif not existing and self.take('primary'): self.need('key')
            elif not existing and self.take('unique'): pass
            elif not existing and self.take('default'):
                if self.take('now'): self.need('('); self.need(')')
                elif self.take('current_timestamp'): pass
                else:
                    self.take('-'); self.literal()
            elif not existing and self.take('generated'):
                if not self.take('always'): self.need('by'); self.need('default')
                self.need('as'); self.need('identity')
            else: self.reject('existing columns must be nullable without a default; unsupported column constraint')
        return name

    def statements(self):
        changes = []
        while self.peek() is not None:
            if self.take('create'):
                if self.take('table'):
                    table = self.relation(); self.need('(')
                    columns = []
                    while True:
                        self.take('constraint') and self.name()
                        if self.take('check'):
                            self.need('('); self.check_expression(); self.need(')')
                        elif self.take('unique'): self.names()
                        elif self.take('primary'): self.need('key'); self.names()
                        elif self.take('foreign'): self.need('key'); self.names(); self.need('references'); self.reference()
                        else: columns.append(self.column(existing=False))
                        if not self.take(','): break
                    self.need(')')
                    if not columns: self.reject('table must contain columns')
                    changes.append({'kind':'table','table':table,'columns':columns})
                else:
                    unique = self.take('unique')
                    self.need('index'); name = self.name(); self.need('on'); table = self.relation()
                    columns = self.names()
                    changes.append({'kind':'index','table':table,'name':name,'columns':columns,'unique':unique})
            elif self.take('alter'):
                self.need('table'); table = self.relation()
                while True:
                    self.need('add'); self.need('column')
                    name = self.column(existing=True)
                    changes.append({'kind':'column','table':table,'name':name})
                    if not self.take(','): break
            else: self.reject('only CREATE TABLE/INDEX and ALTER TABLE ADD COLUMN are automatic')
            self.need(';')
        return changes


def classify(sql):
    # Parse PostgreSQL syntax before policy classification. SQL syntax errors,
    # unsupported safety guarantees, and missing data fixtures are distinct.
    from migration_sql import trees, data_change
    statements = trees(sql)
    from pglast import split
    pieces = split(sql)
    if len(statements) != len(pieces):
        raise ValueError("SQL_PARSER_MISMATCH: statement boundaries differ")
    changes = []
    for tree, piece in zip(statements, pieces):
        if next(iter(tree)) in ('UpdateStmt', 'InsertStmt'):
            changes.append(data_change(tree))
        else:
            try:
                changes.extend(AdditiveSQL(piece.rstrip(';') + ';').statements())
            except ValueError as error:
                raise ValueError('STRUCTURAL_REHEARSAL_REQUIRED: valid PostgreSQL syntax, but compatibility not proven: ' + str(error)) from error
    return changes


def validate_additions(changes, existing_tables):
    tables = set(existing_tables)
    added = set()
    for change in changes:
        table = change['table']
        if change['kind'] == 'table':
            if table in tables: raise ValueError('Addition must not replace an existing table')
            tables.add(table); added.add(table)
        elif table not in tables:
            raise ValueError('Addition targets an unknown table')
        elif change['kind'] == 'index' and change['unique'] and table not in added:
            raise ValueError('MANUAL_MIGRATION_REVIEW_REQUIRED: unique index on existing data')


CATALOG_SQL = """
SELECT COALESCE(json_object_agg(kind || ':' || name, definition), '{}') FROM (
 SELECT 'column' AS kind, c.relname || '.' || a.attname AS name,
 json_build_array(format_type(a.atttypid,a.atttypmod),a.attnotnull,a.attidentity,a.attgenerated,
 pg_get_expr(d.adbin,d.adrelid))::text AS definition
 FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid
 JOIN pg_namespace n ON n.oid=c.relnamespace
 LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
 WHERE n.nspname='public' AND c.relkind='r' AND a.attnum>0 AND NOT a.attisdropped
 UNION ALL
 SELECT 'constraint', c.relname || '.' || k.conname, pg_get_constraintdef(k.oid)
 FROM pg_constraint k JOIN pg_class c ON c.oid=k.conrelid JOIN pg_namespace n ON n.oid=c.relnamespace
 WHERE n.nspname='public'
 UNION ALL
 SELECT 'index', indexname, indexdef FROM pg_indexes WHERE schemaname='public'
) definitions
"""


def verify_catalog(before, after):
    if any(after.get(key) != value for key,value in before.items()):
        raise RuntimeError('Migration changed or removed an existing column, constraint or index')


def candidate_sql(image, versions):
    container = b.docker('create', '--network', 'none', '--entrypoint', '/bin/true', image).strip()
    try:
        with tempfile.TemporaryDirectory() as directory:
            jar = Path(directory) / 'app.jar'
            b.docker('cp', container + ':/app/app.jar', str(jar))
            rows = b.migrations(jar)
            with zipfile.ZipFile(jar) as archive:
                result = []
                for row in rows:
                    if row['version'] not in versions: continue
                    sql = archive.read('BOOT-INF/classes/db/migration/' + row['script']).decode('utf-8-sig')
                    digest = hashlib.sha256(sql.encode('utf-8')).hexdigest()
                    name = 'BOOT-INF/classes/db/migration-contracts/' + digest + '.json'
                    contract = json.loads(archive.read(name)) if name in archive.namelist() else None
                    result.append((dict(row, data_contract=contract), sql))
                return result
    finally:
        b.docker('rm', container)


def rehearse(root, manifest, before, ai_before, pending, heads, old_images, db_image, redis_image):
    if heads != sorted(ai_before.splitlines()):
        raise ValueError('MANUAL_MIGRATION_REVIEW_REQUIRED: AI schema changes are not automatically approved')
    sqls = candidate_sql(manifest['images']['backend'], pending)
    if len(sqls) != len(pending):
        raise ValueError('Pending migration SQL missing')
    changes = [change for _, statement in sqls for change in classify(statement)]
    from migration_sql import contract_for, assertions, snapshot, verify_rows
    data_cases = []
    for row, statement in sqls:
        if any(c['kind'].startswith('data_') for c in classify(statement)):
            contract = contract_for(statement, row.get('data_contract'))
            data_cases.append(contract['scenarios'][0])
    # Independent fixture contracts must not silently overwrite each other's
    # preconditions when several undeployed migrations touch the same row.
    seen_rows = set()
    for case in data_cases:
        for rule in case['rules']:
            identity = (rule['table'], json.dumps(rule['key'], sort_keys=True))
            if identity in seen_rows:
                raise ValueError('DATA_BATCH_REHEARSAL_REQUIRED: overlapping pending DML needs a composed fixture; no deployment started')
            seen_rows.add(identity)
    root = Path(root)
    directory = Path(tempfile.mkdtemp(prefix='compat-', dir=root))
    directory.chmod(0o700)
    tag = 'ptcompat-' + uuid.uuid4().hex[:12]
    containers = []
    report = {'policy': POLICY, 'source_sha': manifest['source_sha'], 'images': manifest['images'],
              'old_images': old_images, 'flyway_before': before, 'alembic_before': ai_before,
              'target_alembic': heads, 'changes': changes, 'checks': [],
              'scope': 'Production public schema and Flyway history; synthetic users/characters; fake external adapters. No production user rows.'}
    def record(name):
        report['checks'].append(name)
        print(name, flush=True, file=sys.stderr)
    def sql(query):
        return b.docker('exec', db, 'psql', '-XAt', '-v', 'ON_ERROR_STOP=1', '-U', 'peachtalk_admin', '-d', 'peachtalk', '-c', query).strip()
    def wait(check, seconds=180):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            if check(): return
            time.sleep(2)
        raise RuntimeError('Isolated readiness timed out')
    def run(name, image, *args):
        ident = tag + '-' + name
        b.docker('run', '-d', '--name', ident, '--label', 'io.peachtalk.compat=' + tag,
                 '--network', tag, '--memory', '1400m', '--cpus', '1', *args, image)
        containers.append(ident)
        return ident
    def address(container):
        return 'http://' + b.inspect(container)['NetworkSettings']['Networks'][tag]['IPAddress'] + ':8080/api'
    def request(container, path, body=None, token=None, expected=(200,), method=None):
        headers = {'Content-Type': 'application/json'}
        if token: headers['Authorization'] = 'Bearer ' + token
        if isinstance(body, bytes): headers['Content-Type'] = 'multipart/form-data; boundary=compatboundary'
        data = body if isinstance(body, bytes) else json.dumps(body).encode() if body is not None else None
        try:
            with urllib.request.urlopen(urllib.request.Request(address(container) + path, data=data, headers=headers, method=method), timeout=20) as response:
                status, raw = response.status, response.read()
        except urllib.error.HTTPError as error:
            status, raw = error.code, error.read()
        payload = json.loads(raw) if raw else {}
        if status not in expected:
            raise RuntimeError(f'Isolated request {path} returned {status}: {payload.get("code", "")}')
        return payload
    login = {'email': 'compat@example.invalid', 'password': 'CompatOnly1234!'}
    def token(container):
        return request(container, '/auth/login', login)['tokens']['accessToken']
    def probe(container, char_id):
        auth = token(container)
        request(container, '/characters', token=auth)
        request(container, f'/characters/{char_id}', token=auth)
        request(container, f'/chats/{char_id}', {}, auth, (200,201))
        request(container, f'/chats/{char_id}/messages', {'text': 'Compatibility rehearsal', 'clientMessageId': str(uuid.uuid4())}, auth, (200,201))
    network_created = False
    try:
        b.docker('network', 'create', '--internal', '--label', 'io.peachtalk.compat=' + tag, tag)
        network_created = True
        password = secrets.token_hex(24)
        db = run('db', db_image, '--network-alias', 'db', '--tmpfs', '/var/lib/postgresql/data',
                 '-e', 'POSTGRES_USER=peachtalk_admin', '-e', 'POSTGRES_DB=peachtalk', '-e', 'POSTGRES_PASSWORD=' + password)
        def db_ready():
            try: return 'accepting connections' in b.docker('exec', db, 'pg_isready', '-U', 'peachtalk_admin', '-d', 'peachtalk')
            except RuntimeError: return False
        wait(db_ready, 60)
        redis = run('redis', redis_image, '--network-alias', 'redis')
        sql('DROP SCHEMA public CASCADE')  # Only the newly-created disposable DB.
        # Copy schema and migration metadata only, never production business rows.
        for args in [('--schema-only', '--schema=public'), ('--data-only', '--table=public.flyway_schema_history')]:
            dump = b.docker('exec', '-e', 'PGOPTIONS=-c default_transaction_read_only=on -c lock_timeout=5000 -c statement_timeout=30000',
                            b.DB, 'pg_dump', '-U', 'peachtalk_admin', '-d', 'peachtalk', '--no-owner', '--no-acl', *args)
            result = subprocess.run(['sudo','-n','docker','exec','-i',db,'psql','-X','-v','ON_ERROR_STOP=1','-U','peachtalk_admin','-d','peachtalk'],
                                    input=dump.encode(), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            if result.returncode:
                (directory/'restore-error.log').write_bytes(result.stderr)
                raise RuntimeError('Isolated schema restore failed: ' + result.stderr.decode()[-800:])
        record('production_schema_and_history_restored_without_user_data')
        existing_tables = json.loads(sql("SELECT COALESCE(json_agg(tablename),'[]') FROM pg_tables WHERE schemaname='public'"))
        validate_additions(changes, existing_tables)
        catalog_before = json.loads(sql(CATALOG_SQL))
        # Catalog seed only; the rest of the fixture is created through real APIs.
        sql("INSERT INTO plans(code,name,monthly_price) VALUES ('FREE','Free',0),('PRO','Pro',4900),('MAX','Max',9900); INSERT INTO plan_limits(plan_code,limit_type,limit_value) VALUES ('FREE','CHAT_DAILY',1000),('PRO','CHAT_DAILY',1000),('MAX','CHAT_DAILY',1000)")
        private = subprocess.check_output(['openssl','genpkey','-algorithm','RSA','-pkeyopt','rsa_keygen_bits:2048'], stderr=subprocess.DEVNULL).decode()
        public = subprocess.run(['openssl','pkey','-pubout'], input=private.encode(), stdout=subprocess.PIPE, stderr=subprocess.PIPE,check=True).stdout.decode()
        env = dict(SPRING_PROFILES_ACTIVE='local', SPRING_CONFIG_IMPORT='optional:file:/not-present',
                   DB_HOST='db', DB_NAME='peachtalk', DB_USERNAME='peachtalk_admin', DB_PASSWORD=password,
                   REDIS_HOST='redis', JWT_PRIVATE_KEY=private, JWT_PUBLIC_KEY=public, JAVA_TOOL_OPTIONS='-Xmx512m',
                   AI_CLIENT='fake', AI_GUARDRAIL_CLIENT='fake', AI_TTS_CLIENT='fake', STORAGE_TYPE='fake',
                   PAYMENT_GATEWAY='fake', MAIL_CLIENT='fake', RENEWAL_ENABLED='false',
                   FIRST_PAYMENT_RECOVERY_ENABLED='false', REFUND_RECOVERY_ENABLED='false', SPRING_JPA_SHOW_SQL='false')
        envfile = directory / 'env.json'
        envfile.write_text(json.dumps(env))
        envfile.chmod(0o600)
        def api(name, image):
            args = []
            for key, value in env.items(): args.extend(['-e', key + '=' + value])
            container = run(name, image, *args)
            wait(lambda: b.healthy(address(container) + '/health'))
            return container
        old = api('old', old_images['backend'])
        body = dict(login, nickname='compat', birthday='2000-01-01', agreements=[dict(termsType=t, version='compat', agreed=True) for t in ('TERMS_OF_SERVICE','PRIVACY_POLICY')])
        multipart = ('--compatboundary\r\nContent-Disposition: form-data; name="request"\r\nContent-Type: application/json\r\n\r\n' + json.dumps(body) + '\r\n--compatboundary--\r\n').encode()
        request(old, '/auth/signup', multipart, expected=(200,201))
        sql("UPDATE members SET role='ADMIN' WHERE email='compat@example.invalid'")
        auth = token(old)
        group = request(old, '/admin/character-groups', {'code':'compat-group','name':'Compatibility fixture','context':'Synthetic rehearsal'}, auth, (200,201))
        char = request(old, '/admin/characters', dict(groupId=group['id'],code='compat-character',name='Fixture',nameEn='Fixture',shortBio='Synthetic',bio='Synthetic',initialMessage='Hello',themeColor='#123456',avatarBgColor='#123456',personaProfile='Synthetic test character'), auth, (200,201))
        char_id = char['id']
        control = request(old, '/admin/characters', dict(groupId=group['id'],code='compat-control',name='Control',nameEn='Control',shortBio='Synthetic',bio='Synthetic',initialMessage='Hello',themeColor='#123456',avatarBgColor='#123456',personaProfile='Synthetic control character'), auth, (200,201))
        control_id = control['id']
        probe(old,char_id)
        record('old_requests_before_migration_passed')
        # Compare every pre-existing synthetic row using the original columns;
        # new nullable fields must not disguise a destructive data rewrite.
        for case in data_cases:
            if case.get('fixture_sql'): sql(case['fixture_sql'])
            assertions(sql, case['before'])
        data_before = snapshot(sql) if data_cases else None
        projections = {}
        for table in existing_tables:
            if table == 'flyway_schema_history': continue
            columns = json.loads(sql("SELECT json_agg(column_name ORDER BY ordinal_position) FROM information_schema.columns WHERE table_schema='public' AND table_name='" + table.replace("'","''") + "'"))
            quote = lambda value: '"' + value.replace('"','""') + '"'
            query = 'SELECT COALESCE(json_agg(row_data ORDER BY row_data),\'[]\') FROM (SELECT row_to_json(t)::text AS row_data FROM (SELECT ' + ','.join(map(quote,columns)) + ' FROM public.' + quote(table) + ') t) rows'
            projections[table] = (query, sql(query))
        new = api('new',manifest['images']['backend'])
        verify_catalog(catalog_before, json.loads(sql(CATALOG_SQL)))
        if data_cases:
            verify_rows(data_before, snapshot(sql), [r for case in data_cases for r in case['rules']], changes)
            for case in data_cases: assertions(sql, case['after'])
            record('reviewed_data_changes_and_unrelated_rows_verified')
        elif any(sql(query) != rows for query,rows in projections.values()):
            raise RuntimeError('Migration or candidate startup changed existing fixture rows')
        record('existing_schema_definitions_and_fixture_rows_preserved')
        history_sql = "SELECT COALESCE(json_agg(row_to_json(h)),'[]') FROM (SELECT version,script,checksum,type,success FROM flyway_schema_history ORDER BY installed_rank) h"
        actual = json.loads(sql(history_sql))
        if actual[:len(before)] != before:
            raise RuntimeError('Existing Flyway history changed')
        if [r['version'] for r in actual] != [r['version'] for r in before] + pending:
            raise RuntimeError('Unexpected resulting Flyway history')
        for row,_ in sqls:
            if not any(a['version']==row['version'] and a['checksum']==row['checksum'] and a['success'] for a in actual):
                raise RuntimeError('Applied migration checksum mismatch')
        probe(old,char_id)
        probe(new,char_id)
        record('old_and_new_requests_on_expanded_schema_passed')
        if sql("SELECT count(*) FROM information_schema.columns WHERE table_schema='public' AND table_name='characters' AND column_name='hidden_at'") == '1':
            auth = token(new)
            events = []
            if sql("SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='character_events'") == '1':
                probe(new,control_id)
                for character in (char_id,control_id):
                    event=request(new,f'/admin/characters/{character}/events',
                        {'title':'Compatibility fixture','body':'Hello {닉네임}',
                         'sendAt':(datetime.now(timezone.utc)+timedelta(days=1)).isoformat()},auth,(201,))
                    events.append(event['id'])
            request(new,f'/admin/characters/{char_id}/hide',{},auth)
            request(new,f'/characters/{char_id}',token=auth,expected=(404,))
            listing=request(new,'/characters',token=auth)
            if any(row['id']==char_id for row in listing): raise RuntimeError('Hidden character remained visible')
            # Record the semantic limitation rather than claiming old code hides it.
            old_result=request(old,f'/characters/{char_id}',token=token(old),expected=(200,404))
            report['rollback_capability_preserved']='id' not in old_result
            if not report['rollback_capability_preserved']:
                report['rollback_semantics']='Previous API ignores hidden_at. Legacy rollback must be blocked; fail closed instead.'
            report['candidate_visibility_preserved']=True
            record('candidate_hide_and_list_exclusion_passed')
            # Execute the actual send job against a due plan for a hidden fixture.
            sql('CREATE SCHEMA IF NOT EXISTS batch')
            def batch_probe(name, image):
                count=sql('SELECT count(*) FROM messages')
                plan=sql(f"INSERT INTO proactive_plans(conversation_id,send_at) SELECT id,now()-interval '1 minute' FROM conversations WHERE character_id={int(char_id)} RETURNING id").splitlines()[0]
                batch_env=dict(env,PUSH_CLIENT='fake',SPRING_MAIN_KEEP_ALIVE='true',
                    SPRING_APPLICATION_JSON=json.dumps({'peachtalk.proactive.scan-cron':'-', 'peachtalk.proactive.send-cron':'*/2 * * * * *', 'peachtalk.event.send-cron':'-'}))
                args=[]
                for key,value in batch_env.items(): args.extend(['-e',key+'='+value])
                consumer=run(name,image,*args)
                wait(lambda:sql(f'SELECT status FROM proactive_plans WHERE id={int(plan)}')!='PLANNED',120)
                if sql(f'SELECT status FROM proactive_plans WHERE id={int(plan)}')!='CANCELED' or sql('SELECT count(*) FROM messages')!=count:
                    raise RuntimeError('Hidden character generated a proactive message')
                logs=b.docker('logs',consumer)
                if 'isCharacterHidden' not in logs and '숨긴 캐릭터' not in logs:
                    raise RuntimeError('Batch cancellation reason was not hidden character')
                b.docker('stop','--time','30',consumer)
            batch_probe('batch-new',manifest['images']['batch'])
            report['candidate_batch_visibility_preserved']=True
            record('candidate_batch_cancels_hidden_plan_without_message')
            if report['rollback_capability_preserved']:
                batch_probe('batch-old',old_images['batch'])
                record('previous_batch_cancels_hidden_plan_without_message')
            if events:
                sql('UPDATE character_events SET send_at=now()-interval \'1 minute\' WHERE id IN ('+','.join(str(int(e)) for e in events)+')')
                batch_env=dict(env,PUSH_CLIENT='fake',SPRING_MAIN_KEEP_ALIVE='true',
                    SPRING_APPLICATION_JSON=json.dumps({'peachtalk.proactive.scan-cron':'-', 'peachtalk.proactive.send-cron':'-', 'peachtalk.event.send-cron':'*/2 * * * * *'}))
                args=[]
                for key,value in batch_env.items(): args.extend(['-e',key+'='+value])
                consumer=run('batch-events',manifest['images']['batch'],*args)
                wait(lambda:sql(f"SELECT status FROM character_events WHERE id={int(events[1])}")=='DONE',120)
                if sql(f"SELECT status FROM character_events WHERE id={int(events[0])}")!='CANCELED':
                    raise RuntimeError('Hidden character event was not canceled')
                if sql(f'SELECT count(*) FROM messages WHERE character_event_id={int(events[0])}')!='0':
                    raise RuntimeError('Hidden character emitted an event message')
                if sql(f'SELECT count(*) FROM messages WHERE character_event_id={int(events[1])}')!='1':
                    raise RuntimeError('Visible fixture event delivery failed or duplicated')
                b.docker('stop','--time','30',consumer)
                probe(old,control_id); probe(new,control_id)
                record('event_delivery_hidden_cancellation_and_old_new_history_reads_passed')
        else:
            raise ValueError('Required character visibility schema missing')
        b.docker('stop','--time','30',new)
        b.docker('restart','--time','30',old)
        wait(lambda: b.healthy(address(old)+'/health'))
        probe(old,control_id)
        request(old,f'/characters/{char_id}',token=token(old),expected=(404,) if report['rollback_capability_preserved'] else (200,))
        record('old_restart_and_requests_after_candidate_stop_passed')
        b.docker('start',new)
        wait(lambda: b.healthy(address(new)+'/health'))
        auth=token(new)
        request(new,f'/characters/{char_id}',token=auth,expected=(404,))
        request(new,f'/admin/characters/{char_id}/unhide',{},auth)
        probe(new,char_id)
        record('candidate_restart_preserves_hidden_state_and_unhide_passed')
        report.update(result='PASSED',
                      old_and_new_requests_passed=True,rollback_passed=True)
    except BaseException as error:
        report.update(result='FAILED', error_type=type(error).__name__, message=str(error))
        for container in containers:
            if container.endswith(('-old','-new')):
                (directory/(container+'.log')).write_text(b.docker('logs',container))
        raise
    finally:
        (directory/'evidence.json').write_text(json.dumps(report,indent=2)+'\n')
        cleanup_errors=[]
        for container in reversed(containers):
            try:
                if b.inspect(container)['Config']['Labels'].get('io.peachtalk.compat') != tag: raise ValueError('Fixture identity changed')
                b.docker('rm','-f','-v',container)
            except Exception as error: cleanup_errors.append(str(error))
        if network_created:
            try: b.docker('network','rm',tag)
            except Exception as error: cleanup_errors.append(str(error))
        (directory/'env.json').unlink(missing_ok=True)
        if cleanup_errors: raise RuntimeError('Fixture cleanup failed; inspect '+str(directory))
    report['evidence']=str(directory/'evidence.json')
    report['evidence_sha256']=hashlib.sha256((directory/'evidence.json').read_bytes()).hexdigest()
    return report
