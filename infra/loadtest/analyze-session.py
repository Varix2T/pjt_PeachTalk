import json,re,pathlib,statistics
P=pathlib.Path(__file__).resolve().parent/'results'
def mem_mib(s):
    n,u=re.match(r'([\d.]+)\s*([A-Za-z]+)',s.split('/')[0].strip()).groups()
    return float(n)*{'B':1/1048576,'kB':1000/1048576,'KB':1000/1048576,'KiB':1/1024,
        'MB':1000000/1048576,'MiB':1,'GB':1000000000/1048576,'GiB':1024}[u]
out=[]
for vus in (1,5,10):
    src=P/f'session-{vus}vu-measure.json'
    if not src.exists(): continue
    s=json.loads(src.read_text(encoding='utf-8-sig')); m=s['metrics']
    log=(P/f'session-{vus}vu-measure.log').read_text(encoding='utf-8-sig')
    start=int(re.search(r'WINDOW_START_MS=(\d+)',log).group(1))
    all_rows=json.loads((P/f'session-{vus}vu-resources.json').read_text(encoding='utf-8-sig'))
    rows=[r for r in all_rows if r['sample_start_ms']>=start and r['sample_end_ms']<=start+120000]
    resource={}
    for name in sorted({r['Name'] for r in rows}):
        values=[r for r in rows if r['Name']==name]
        cpu=[float(r['CPUPerc'].rstrip('%')) for r in values]
        memory=[mem_mib(r['MemUsage']) for r in values]
        resource[name]={'samples':len(values),'cpu_mean_pct':statistics.mean(cpu),'cpu_max_pct':max(cpu),
            'memory_mean_mib':statistics.mean(memory),'memory_max_mib':max(memory),
            'memory_first_mib':memory[0],'memory_last_mib':memory[-1]}
    item={'vus':vus,'window_start_ms':start,'measurement_seconds':120,
        'requests':m['measured_requests']['values']['count'],
        'rps':m['measured_requests']['values']['count']/120,
        'http_error_rate':m['request_failed']['values']['rate'],
        'session_logins':m['session_logins']['values']['count'],
        'list_requests':m['list_requests']['values']['count'],
        'history_requests':m['history_requests']['values']['count'],
        'session_login_ms':m['session_login_ms']['values'],
        'checks':m['checks']['values'],
        'latency_ms':{k:m[k+'_ms']['values'] for k in ('list','history')},
        'resources':resource,'thresholds_passed':all(t['ok'] for v in m.values() for t in v.get('thresholds',{}).values())}
    out.append(item)
(P/'session-analysis.json').write_text(json.dumps(out,indent=2),encoding='utf-8')
print(json.dumps(out,indent=2))


