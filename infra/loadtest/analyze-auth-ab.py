import json,re,pathlib,statistics
P=pathlib.Path(__file__).resolve().parent/'results'
def mem_mib(s):
    n,u=re.match(r'([\d.]+)\s*([A-Za-z]+)',s.split('/')[0].strip()).groups()
    return float(n)*{'B':1/1048576,'kB':1000/1048576,'KB':1000/1048576,'KiB':1/1024,
        'MB':1000000/1048576,'MiB':1,'GB':1000000000/1048576,'GiB':1024}[u]
meta=json.loads((P/'ab-metadata.json').read_text(encoding='utf-8-sig'))
out=[]
for vus in (1,5,10):
 for mode in ('repeat','reuse'):
    stem=f'ab-{vus}vu-{mode}'
    src=P/(stem+'-measure.json')
    rp=P/(stem+'-resources.json')
    trial=next((x for x in meta['sequence'] if x['vus']==vus and x['mode']==mode),None)
    if not src.exists() or not rp.exists() or trial is None: continue
    m=json.loads(src.read_text(encoding='utf-8-sig'))['metrics']
    log=(P/(stem+'-measure.log')).read_text(encoding='utf-8-sig')
    start=int(re.search(r'WINDOW_START_MS=(\d+)',log).group(1))
    rows=[r for r in json.loads(rp.read_text(encoding='utf-8-sig'))
          if r['sample_start_ms']>=start and r['sample_end_ms']<=start+120000]
    resources={}
    for name in sorted({r['Name'] for r in rows}):
        values=[r for r in rows if r['Name']==name]
        cpu=[float(r['CPUPerc'].rstrip('%')) for r in values]
        memory=[mem_mib(r['MemUsage']) for r in values]
        resources[name]={'samples':len(values),'cpu_mean_pct':statistics.mean(cpu),'cpu_max_pct':max(cpu),
            'memory_mean_mib':statistics.mean(memory),'memory_max_mib':max(memory)}
    reads=m['measured_requests']['values']['count']
    login=m['measured_login_requests']['values']['count']
    item={'vus':vus,'mode':mode,'window_start_ms':start,'seconds':120,
        'read_requests':reads,'login_requests':login,'total_requests':reads+login,
        'read_rps':reads/120,'login_rps':login/120,'total_rps':(reads+login)/120,
        'read_error_rate':m['request_failed']['values']['rate'],
        'all_error_rate':m['all_request_failed']['values']['rate'],
        'checks':m['checks']['values'],'cycle_ms':m['cycle_ms']['values'],
        'latency_ms':{k:m[k+'_ms']['values'] for k in ('list','history','login') if k+'_ms' in m},
        'resources':resources,'metadata':trial,
        'setup_logins':m['session_logins']['values']['count'],
        'repeated_logins_including_grace':m['repeated_logins_total']['values']['count'],
        'thresholds_passed':all(t['ok'] for v in m.values() for t in v.get('thresholds',{}).values())}
    api=resources.get('peachtalk-427-smoke-api-1')
    if api: item['estimated_api_core_ms_per_read']=api['cpu_mean_pct']*10/item['read_rps']
    delta=trial['redis_keys_after_measure']-trial['redis_keys_before_measure']
    item['redis_growth_matches_logins']=delta==item['setup_logins']+item['repeated_logins_including_grace']
    out.append(item)
(P/'ab-analysis.json').write_text(json.dumps(out,indent=2),encoding='utf-8')
for x in out:
 print(json.dumps({k:x[k] for k in ('vus','mode','read_requests','login_requests','read_rps',
     'all_error_rate','latency_ms','cycle_ms','resources','redis_growth_matches_logins','thresholds_passed')},ensure_ascii=False))

