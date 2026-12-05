"""PostgreSQL syntax parsing and bounded data-change verification.

Parsing is NOT approval. Reviewed fixture contracts and database execution are
required for DML; arbitrary SQL never becomes approved merely by parsing.
"""
import hashlib
import json
from pathlib import Path


def trees(sql):
    try:
        from pglast.parser import parse_sql_json, get_postgresql_version, ParseError
    except ImportError as error:
        raise ValueError('PARSER_UNAVAILABLE: install requirements-migration.txt') from error
    if get_postgresql_version()[0] != 17:
        raise ValueError('PARSER_VERSION_MISMATCH: PostgreSQL 17 required')
    try:
        return [row['stmt'] for row in json.loads(parse_sql_json(sql)).get('stmts', [])]
    except ParseError as error:
        raise ValueError('SQL_SYNTAX_ERROR: ' + str(error)) from error


def walk(value):
    if isinstance(value, dict):
        for key, child in value.items():
            yield key, child
            yield from walk(child)
    elif isinstance(value, list):
        for child in value:
            yield from walk(child)


def review(reason):
    raise ValueError('MANUAL_MIGRATION_REVIEW_REQUIRED: ' + reason)


def safe_expressions(statement):
    safe_functions = {'now', 'replace', 'strpos', 'lower', 'upper', 'trim',
                      'btrim', 'ltrim', 'rtrim', 'length', 'char_length', 'concat',
                      'concat_ws', 'substring', 'substr', 'md5', 'count',
                      'bool_and', 'bool_or', 'min', 'max', 'sum'}
    for node, value in walk(statement):
        if node in ('UpdateStmt', 'InsertStmt', 'DeleteStmt', 'MergeStmt', 'IntoClause'):
            review('nested writes require explicit review')
        if node == 'RangeVar':
            if value.get('schemaname', 'public') != 'public' or value['relname'].startswith(('pg_', 'sql_')) or value['relname'] == 'flyway_schema_history':
                review('system/cross-schema relation access')
        if node == 'FuncCall':
            name = [part['String']['sval'] for part in value['funcname']]
            if len(name) > 2 or (len(name) == 2 and name[0] != 'pg_catalog') or name[-1] not in safe_functions:
                review('function requires review: ' + '.'.join(name))
        if node == 'TypeCast':
            names = [part['String']['sval'] for part in value['typeName']['names']]
            if len(names) > 2 or (len(names) == 2 and names[0] != 'pg_catalog') or names[-1] not in ('text','varchar','bool','int2','int4','int8','numeric','float4','float8','date','timestamp','timestamptz','json','jsonb','uuid'):
                review('custom cast requires review')


def data_change(tree, fixture=False):
    kind = next(iter(tree))
    if kind not in ('UpdateStmt', 'InsertStmt'):
        review('statement requires a separate structural/destructive-change rehearsal: ' + kind)
    statement = tree[kind]
    relation = statement['relation']
    if relation.get('schemaname', 'public') != 'public':
        review('data changes outside public schema')
    table = relation['relname']
    if table == 'flyway_schema_history':
        review('migration history is immutable')
    # Do not permit writable CTEs, custom functions or system-table reads in the
    # automatic path. These are review reasons, never PostgreSQL syntax errors.
    safe_expressions(statement)
    if kind == 'UpdateStmt':
        if not statement.get('whereClause'):
            review('unbounded UPDATE requires explicit review')
        targets = statement.get('targetList', [])
    else:
        conflict = statement.get('onConflictClause')
        if conflict and not (fixture and conflict.get('action') == 'ONCONFLICT_NOTHING'):
            review('UPSERT needs a dedicated conflict-case contract')
        targets = statement.get('cols', [])
        if not targets:
            review('INSERT must name its columns')
    columns = []
    for target in targets:
        entry = target['ResTarget']
        if not entry.get('name') or entry.get('indirection'):
            review('compound assignment requires explicit review')
        columns.append(entry['name'])
    return {'kind': 'data_update' if kind == 'UpdateStmt' else 'data_insert',
            'table': table, 'columns': columns}


def contract_for(sql, source):
    digest = hashlib.sha256(sql.encode('utf-8')).hexdigest()
    if isinstance(source, dict):
        contract = source
    elif source is None:
        contract = None
    else:
        path = Path(source)
        contract = json.loads(path.read_text(encoding='utf-8')) if path.is_file() else None
    if not contract:
        raise ValueError('DATA_REHEARSAL_REQUIRED: reviewed fixture contract missing for SQL SHA256 ' + digest)
    if contract.get('sql_sha256') != digest or contract.get('version') != 1:
        raise ValueError('DATA_CONTRACT_INVALID: SQL hash/version mismatch')
    scenarios = contract.get('scenarios')
    if not isinstance(scenarios, list) or not scenarios:
        raise ValueError('DATA_CONTRACT_INVALID: scenarios required')
    for scenario in scenarios:
        if not scenario.get('name') or not scenario.get('before') or not scenario.get('after') or not scenario.get('rules'):
            raise ValueError('DATA_CONTRACT_INVALID: named before/after assertions and row rules required')
        for rule in scenario['rules']:
            if not rule.get('key') or not rule.get('columns') or rule.get('operation') not in ('update', 'insert'):
                raise ValueError('DATA_CONTRACT_INVALID: exact row key, columns and operation required')
        for tree in trees(scenario.get('fixture_sql', '')):
            data_change(tree, fixture=True)
        for query in scenario['before'] + scenario['after']:
            parsed = trees(query)
            if len(parsed) != 1 or next(iter(parsed[0])) != 'SelectStmt':
                raise ValueError('DATA_CONTRACT_INVALID: assertions must be single SELECT statements')
            safe_expressions(parsed[0]['SelectStmt'])
    return contract


def verify_rows(before, after, rules, changes):
    """Only explicitly named rows/columns may change; every rule must be used.

    Full snapshots are synthetic fixtures only. A key need not be the PK, but
    must identify exactly one row in this scenario. Missing targets fail.
    """
    allowed = {}
    for change in changes:
        operation = {'data_update': 'update', 'data_insert': 'insert'}.get(change['kind'])
        if operation:
            allowed.setdefault((change['table'], operation), set()).update(change['columns'])
    remaining_before = {t: list(rows) for t, rows in before.items()}
    remaining_after = {t: [dict(row) for row in rows] for t, rows in after.items()}
    # New nullable fields are structural additions, not changes to old values.
    # Non-null values still require an explicit row rule and assertion.
    for change in changes:
        if change['kind'] == 'column':
            for row in remaining_after.get(change['table'], []):
                if row.get(change['name']) is None:
                    row.pop(change['name'], None)
    used = set()
    for rule in rules:
        table, key, operation = rule['table'], rule['key'], rule['operation']
        identity = (table, json.dumps(key, sort_keys=True))
        if identity in used:
            raise ValueError('DATA_CONTRACT_INVALID: duplicate row rule')
        used.add(identity)
        if not set(rule['columns']) <= allowed.get((table, operation), set()):
            raise ValueError('DATA_CONTRACT_INVALID: columns/operation not in migration')
        old = [r for r in remaining_before.get(table, []) if all(k in r and r[k] == v for k, v in key.items())]
        new = [r for r in remaining_after.get(table, []) if all(k in r and r[k] == v for k, v in key.items())]
        if len(new) != 1 or len(old) != (1 if operation == 'update' else 0):
            raise ValueError('DATA_SCOPE_FAILED: missing/duplicate target or unexpected insert/delete')
        if operation == 'update':
            difference = {k for k in old[0].keys() | new[0].keys() if old[0].get(k) != new[0].get(k)}
            if not difference or not difference <= set(rule['columns']):
                raise ValueError('DATA_SCOPE_FAILED: target unchanged or unapproved column changed')
            remaining_before[table].remove(old[0])
        remaining_after[table].remove(new[0])
    encode = lambda rows: sorted(json.dumps(row, sort_keys=True, ensure_ascii=False) for row in rows)
    for table in remaining_before.keys() | remaining_after.keys():
        if encode(remaining_before.get(table, [])) != encode(remaining_after.get(table, [])):
            raise ValueError('DATA_SCOPE_FAILED: unrelated rows changed in ' + table)


def quote(name):
    return '"' + name.replace('"', '""') + '"'


def snapshot(query):
    tables = json.loads(query("SELECT COALESCE(json_agg(tablename), '[]') FROM pg_tables WHERE schemaname='public' AND tablename <> 'flyway_schema_history'"))
    return {table: json.loads(query('SELECT COALESCE(json_agg(t),\'[]\') FROM public.' + quote(table) + ' t')) for table in tables}


def assertions(query, statements):
    for statement in statements:
        # PostgreSQL enforces read-only execution even for SELECT functions.
        result = query('BEGIN READ ONLY; SET LOCAL statement_timeout=10000; ' + statement.rstrip(';') + '; COMMIT;')
        rows = [line for line in result.strip().splitlines() if line not in ('BEGIN', 'SET', 'COMMIT')]
        if rows != ['t']:
            raise ValueError('DATA_ASSERTION_FAILED: expected one true boolean')
