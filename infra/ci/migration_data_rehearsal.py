"""Execute reviewed DML scenarios in a disposable PostgreSQL 17 container.

No production connection, host mount, published port, Docker socket, or outbound
network is given to the container. SQL runs as a non-superuser, not postgres.
"""
import json
import subprocess
import time
import uuid

from migration_sql import assertions, snapshot, verify_rows


def scenario(query, sql, changes, case):
    if case.get('fixture_sql'):
        query(case['fixture_sql'])
    assertions(query, case['before'])
    before = snapshot(query)
    query(sql)
    after = snapshot(query)
    verify_rows(before, after, case['rules'], changes)
    assertions(query, case['after'])
    return {'scenario': case['name'], 'result': 'PASSED', 'rules_checked': len(case['rules'])}


def rehearse(baseline, sql, changes, contract, image='pgvector/pgvector:0.8.7-pg17'):
    name = 'peachtalk-sql-check-' + uuid.uuid4().hex[:12]
    def docker(*args, stdin=None):
        result = subprocess.run(['docker', *args], input=stdin.encode('utf-8') if stdin else None,
                                stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=120)
        if result.returncode:
            # Never print SQL/row payloads. Detailed fixtures can contain private data
            # if a caller violates the synthetic-only contract.
            raise RuntimeError('ISOLATED_DATABASE_FAILED: ' + (result.stderr.decode('utf-8', errors='replace').splitlines() or ['exit code ' + str(result.returncode)])[0][:240])
        return result.stdout.decode('utf-8').strip()
    created = False
    try:
        image_id = docker('image', 'inspect', '--format', '{{.Id}}', image)
        docker('run', '-d', '--pull=never', '--name', name,
               '--label', 'io.peachtalk.sql-rehearsal=' + name,
               '--network', 'none', '--memory', '512m', '--cpus', '1', '--pids-limit', '128',
               '--tmpfs', '/var/lib/postgresql/data', '-e', 'POSTGRES_HOST_AUTH_METHOD=trust', image_id)
        created = True
        for _ in range(60):
            try:
                docker('exec', name, 'pg_isready', '-U', 'postgres')
                break
            except RuntimeError:
                time.sleep(0.5)
        else:
            raise RuntimeError('ISOLATED_DATABASE_NOT_READY')
        def admin(statement):
            return docker('exec', '-i', name, 'psql', '-XqAt', '-v', 'ON_ERROR_STOP=1', '-U', 'postgres', stdin=statement)
        admin('CREATE ROLE migration_fixture LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;')
        checks = []
        for index, case in enumerate(contract['scenarios']):
            database = 'fixture_' + str(index)
            admin('CREATE DATABASE ' + database + ' OWNER migration_fixture;')
            def query(statement):
                return docker('exec', '-i', '-e', 'PGOPTIONS=-c statement_timeout=10000 -c lock_timeout=3000', name,
                              'psql', '-XqAt', '-v', 'ON_ERROR_STOP=1', '-U', 'migration_fixture', '-d', database, stdin=statement)
            # Baseline is immutable target-branch history; no candidate Python/shell.
            query('\n'.join(baseline))
            checks.append(scenario(query, sql, changes, case))
        return {'result': 'PASSED', 'database_image': image_id, 'checks': checks,
                'scope': 'SQL and synthetic data only; old/new application compatibility is a separate deployment check.'}
    finally:
        if created:
            label = docker('inspect', '--format', '{{index .Config.Labels "io.peachtalk.sql-rehearsal"}}', name)
            if label != name:
                raise RuntimeError('ISOLATED_CLEANUP_IDENTITY_MISMATCH')
            docker('rm', '-f', '-v', name)
