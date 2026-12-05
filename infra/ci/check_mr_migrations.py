"""Check exactly the MR revision delivered by an authenticated GitLab webhook.

Trusted pinned checker code reads Git objects; candidate MR code never executes.
No polling, production database access, deployment commands, MR comments or merges.
"""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import urllib.request

import check_migration_policy as checker

API='https://lab.ssafy.com/api/v4'
PROJECT=1455413
CONTEXT='jenkins/migration-policy'


def api(path, data=None):
    request=urllib.request.Request(API+path,
        headers={'PRIVATE-TOKEN':os.environ['MIGRATION_API_TOKEN'],'Content-Type':'application/json'},
        data=json.dumps(data).encode() if data is not None else None)
    with urllib.request.urlopen(request,timeout=30) as response:return json.load(response)


def status(sha, state, description):
    api(f'/projects/{PROJECT}/statuses/{sha}',dict(state=state,name=CONTEXT,
        target_url=os.environ['BUILD_URL'],description=description[:255]))


def fetch(repo, iid):
    with tempfile.TemporaryDirectory(prefix='migration-fetch-') as directory:
        helper=Path(directory)/'askpass'
        helper.write_text('#!/bin/sh\ncase "$1" in *Username*) printf "%s\\n" oauth2 ;; *) printf "%s\\n" "$MIGRATION_API_TOKEN" ;; esac\n')
        helper.chmod(0o700)
        result=subprocess.run(['git','-C',str(repo),'-c','core.hooksPath=/dev/null','fetch','--no-recurse-submodules','origin',
            '+refs/heads/dev:refs/remotes/origin/dev',f'+refs/merge-requests/{iid}/head:refs/remotes/origin/merge-requests/{iid}'],
            env=dict(os.environ,GIT_ASKPASS=str(helper),GIT_TERMINAL_PROMPT='0'),stdout=subprocess.PIPE,stderr=subprocess.PIPE)
        if result.returncode:raise ValueError('Cannot fetch exact MR/target Git objects')


def run(repo, iid, sha, output):
    if not isinstance(iid,int) or iid<=0 or not re.fullmatch(r'[0-9a-f]{40}',sha):
        raise ValueError('Webhook must identify one MR and its exact head SHA')
    repo=Path(repo);output=Path(output);output.parent.mkdir(parents=True,exist_ok=True)
    mr=api(f'/projects/{PROJECT}/merge_requests/{iid}')
    if mr['source_project_id']!=PROJECT or mr['target_project_id']!=PROJECT or mr['target_branch']!='dev':
        raise ValueError('Only same-project dev merge requests are approved')
    if mr['state']!='opened' or mr['sha']!=sha:
        output.write_text(json.dumps({'result':'SKIPPED_STALE','mr_iid':iid,'event_sha':sha}))
        print('SKIPPED_STALE: MR closed or webhook head superseded');return 0
    status(sha,'running','Checking migration policy for MR !'+str(iid))
    try:
        fetch(repo,iid)
        target=checker.git(repo,'rev-parse','refs/remotes/origin/dev').decode().strip()
        report=checker.inspect(repo,target,sha,data_rehearsal=True)
        report.update(mr_iid=iid,checker_sha=checker.git(repo,'rev-parse','HEAD').decode().strip())
        output.write_text(json.dumps(report,ensure_ascii=False,indent=2)+'\n')
        current=api(f'/projects/{PROJECT}/merge_requests/{iid}')
        branch=api(f'/projects/{PROJECT}/repository/branches/dev')
        if current['state']!='opened' or current['sha']!=sha or branch['commit']['id']!=target:
            status(sha,'canceled','MR or dev changed during comparison; resend MR webhook to recheck')
            print('STALE_COMPARISON: resend the MR webhook');return 1
        passed=report['result']=='POLICY_PASSED'
        message='Migration checks passed; deployment rehearsal still required'
        if not passed:
            first=report['errors'][0];message=Path(first['file']).name+': '+first['reason']
        status(sha,'success' if passed else 'failed',message)
        print(f'MR !{iid} {sha[:12]}: '+report['result'])
        for error in report.get('errors',[]):print(error['file']+': '+error['reason'])
        return 0 if passed else 1
    except Exception as error:
        # Do not print HTTP headers, credentials or remote response bodies.
        report={'result':'COMPARISON_FAILED','mr_iid':iid,'source_sha':sha,'error_type':type(error).__name__}
        output.write_text(json.dumps(report,indent=2)+'\n')
        status(sha,'failed','Migration comparison unavailable; inspect Jenkins and retry this webhook')
        print('COMPARISON_FAILED: '+type(error).__name__);return 1


if __name__=='__main__':
    import argparse
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--repo',default='.')
    p.add_argument('--output',default='.ci-state/migration-policy.json')
    args=p.parse_args()
    raise SystemExit(run(args.repo,int(os.environ.get('MIGRATION_MR_IID','0')),os.environ.get('MIGRATION_MR_SHA',''),args.output))
