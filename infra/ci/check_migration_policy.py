"""Read-only MR preflight using the exact deployment SQL classifier.

Run trusted checker code against Git objects, never import/execute MR code.
This does not replace the image/database rehearsal at deployment time.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

import migration_compatibility as policy
from deploy_backend import version

FLYWAY = 'backend/api/src/main/resources/db/migration/'
CONTRACTS = 'backend/api/src/main/resources/db/migration-contracts/'
ALEMBIC = 'ai-service/alembic/versions/'
NAME = re.compile(r'V([0-9]+(?:[._][0-9]+)*)__.+\.sql\Z')


def git(repo, *args):
    result = subprocess.run(['git','-C',str(repo),*args],stdout=subprocess.PIPE,stderr=subprocess.PIPE)
    if result.returncode:
        raise ValueError('Git comparison unavailable: fetch both exact source and target revisions')
    return result.stdout


def files(repo, revision):
    return {p.decode('utf-8') for p in git(repo,'ls-tree','-r','--name-only','-z',revision).split(b'\0') if p}


def content(repo, revision, path):
    return git(repo,'show',revision+':'+path)


def inspect(repo, target, head, data_rehearsal=False):
    for sha in (target,head):
        if not re.fullmatch(r'[0-9a-f]{40}',sha): raise ValueError('Exact 40-character commit SHA required')
        git(repo,'cat-file','-e',sha+'^{commit}')
    base = git(repo,'merge-base',target,head).decode().strip()
    source_files, base_files, target_files = (files(repo,sha) for sha in (head,base,target))
    relevant = lambda p: (p.startswith(FLYWAY) or p.startswith(ALEMBIC)) and not p.endswith('/.gitkeep')
    changed = sorted(p for p in source_files | base_files if relevant(p) and
        (p not in source_files or p not in base_files or content(repo,head,p)!=content(repo,base,p)))
    report = dict(policy=policy.POLICY, policy_sha256=hashlib.sha256(Path(policy.__file__).read_bytes()).hexdigest(),
                  source_sha=head,target_sha=target,merge_base=base,checked=[],errors=[],
                  scope='PostgreSQL syntax/policy plus optional isolated synthetic-data rehearsal; deployment still requires old/new image and visibility rehearsal.')
    def reject(path, reason): report['errors'].append({'file':path,'reason':reason})
    target_versions = {}
    for path in sorted(target_files):
        if path.startswith(FLYWAY) and (match:=NAME.fullmatch(path[len(FLYWAY):])):
            target_versions[version(match[1])] = path
    additions=[]
    seen=dict(target_versions)
    highest=max(target_versions,default=(0,))
    for path in changed:
        if path not in source_files:
            reject(path,'Existing migration deletion/rename is forbidden; add a new version.');continue
        if path in base_files:
            reject(path,'Existing migration content changed; preserve its checksum and add a new version.');continue
        if path.startswith(ALEMBIC):
            reject(path,'AI Alembic changes require separate compatibility review.');continue
        match=NAME.fullmatch(path[len(FLYWAY):])
        if not match:
            reject(path,'Only versioned Flyway V<number>__name.sql files are supported.');continue
        key=version(match[1])
        if path in target_files and content(repo,head,path)==content(repo,target,path):
            report['checked'].append({'file':path,'result':'ALREADY_IN_TARGET'});continue
        if key in seen:
            reject(path,'Migration version collides with '+seen[key]);continue
        seen[key]=path
        if key<=highest:
            reject(path,'New migration version must be newer than the target branch history.');continue
        try:
            raw=content(repo,head,path)
            if len(raw)>1024*1024: raise ValueError('Migration exceeds 1 MiB policy input limit')
            changes=policy.classify(raw.decode('utf-8-sig'))
            if not changes: raise ValueError('Migration contains no statements')
            additions.append((key,path,changes))
        except (ValueError,UnicodeError,RuntimeError) as error: reject(path,str(error))
    # Known target tables provide an early duplicate/unknown table check. Runtime
    # validation uses the real restored PostgreSQL catalog, not this inventory.
    tables=set()
    for path in target_versions.values():
        text=content(repo,target,path).decode('utf-8-sig')
        tables.update(re.findall(r'(?im)^\s*CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(?:public\.)?([a-z_][a-z0-9_]*)',text))
    cumulative=[]
    baseline=[content(repo,target,path).decode('utf-8-sig') for _,path in sorted(target_versions.items())]
    from migration_sql import contract_for

    for _,path,changes in sorted(additions):
        try:
            policy.validate_additions(cumulative+changes,tables)
            cumulative+=changes
            statement=content(repo,head,path).decode('utf-8-sig')
            if any(c['kind'].startswith('data_') for c in changes):
                contract_path=CONTRACTS+hashlib.sha256(statement.encode('utf-8')).hexdigest()+'.json'
                if contract_path in base_files and contract_path not in source_files:
                    raise ValueError('DATA_CONTRACT_INVALID: candidate deleted the required contract')
                revision=head if contract_path in source_files else target if contract_path in target_files else None
                document=json.loads(content(repo,revision,contract_path)) if revision else None
                contract=contract_for(statement,document)
                if not data_rehearsal:
                    raise ValueError('DATA_REHEARSAL_REQUIRED: use --rehearse-data; syntax alone is not approval')
                from migration_data_rehearsal import rehearse
                proof=rehearse(baseline,statement,changes,contract)
                report['checked'].append({'file':path,'result':'DATA_REHEARSAL_PASSED','changes':changes,'evidence':proof})
            else:
                report['checked'].append({'file':path,'result':'SUPPORTED_ADDITION','changes':changes})
            baseline.append(statement)
        except (ValueError, RuntimeError) as error: reject(path,str(error))
    report['result']='REVIEW_REQUIRED' if report['errors'] else 'POLICY_PASSED'
    return report


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo',default='.')
    parser.add_argument('--rehearse-data',action='store_true',help='Run trusted synthetic scenarios in isolated Docker PostgreSQL')
    parser.add_argument('--target',required=True)
    parser.add_argument('--head',required=True)
    parser.add_argument('--output',default='.ci-state/migration-policy.json')
    args=parser.parse_args()
    try: report=inspect(args.repo,args.target,args.head,args.rehearse_data)
    except (ValueError,UnicodeError,RuntimeError) as error:
        report={'result':'COMPARISON_FAILED','errors':[{'file':'<comparison>','reason':str(error)}]}
    output=Path(args.output);output.parent.mkdir(parents=True,exist_ok=True)
    output.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
    print(report['result'])
    for error in report.get('errors',[]): print(error['file']+': '+error['reason'])
    if report['result']!='POLICY_PASSED':
        print('See infra/docs/migration-policy.md. No production database was changed; isolated fixture SQL may have executed.')
        return 1
    return 0


if __name__=='__main__': sys.exit(main())
