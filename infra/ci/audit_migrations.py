"""Inventory every historical SQL without mistaking policy review for SQL errors."""
import argparse
import json
from pathlib import Path
import re
from check_migration_policy import git, files, content, FLYWAY, NAME
from deploy_backend import version
from migration_compatibility import AdditiveSQL, classify
from migration_sql import trees


def audit(repo, revision):
    if not re.fullmatch('[0-9a-f]{40}', revision):
        raise ValueError('Exact source SHA required')
    result = []
    paths = [p for p in files(repo,revision) if p.startswith(FLYWAY) and NAME.fullmatch(p[len(FLYWAY):])]
    for path in sorted(paths,key=lambda p:version(NAME.fullmatch(p[len(FLYWAY):])[1])):
        sql = content(repo,revision,path).decode('utf-8-sig')
        row = {'file':Path(path).name}
        try:
            row.update(syntax='VALID', statements=[next(iter(t)) for t in trees(sql)])
        except ValueError as error:
            row.update(syntax='INVALID_OR_PARSER_UNAVAILABLE',syntax_reason=str(error))
        try:
            AdditiveSQL(sql).statements();row['legacy_policy']='SUPPORTED'
        except ValueError as error:
            row.update(legacy_policy='REJECTED',legacy_reason=str(error))
        try:
            changes=classify(sql)
            row['new_policy']='DATA_REHEARSAL_REQUIRED' if any(c['kind'].startswith('data_') for c in changes) else 'STRUCTURAL_REHEARSAL_REQUIRED_AT_DEPLOY'
        except ValueError as error:
            row.update(new_policy='REVIEW_REQUIRED',review_reason=str(error))
        result.append(row)
    return {'source_sha':revision,'files':result,'scope':'Syntax and policy coverage only; not production approval.'}


if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--repo',default='.')
    p.add_argument('--revision',required=True)
    p.add_argument('--output',required=True)
    a=p.parse_args()
    output=Path(a.output);output.parent.mkdir(parents=True,exist_ok=True)
    output.write_text(json.dumps(audit(a.repo,a.revision),ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
