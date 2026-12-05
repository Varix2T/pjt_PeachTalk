"""Aggregate soak metrics without exposing tokens or fixture credentials."""
import json,re,pathlib,statistics,datetime
P=pathlib.Path(__file__).resolve().parent; R=P/'results'; prefix='soak-20261120'
def mem(s):
 n,u=re.match(r'([\d.]+)\s*([A-Za-z]+)',s.split('/')[0].strip()).groups()
 return float(n)*{'B':1/1048576,'kB':1000/1048576,'KB':1000/1048576,'KiB':1/1024,'MB':1000000/1048576,'MiB':1,'GB':1000000000/1048576,'GiB':1024}[u]
def resources(rows):
 result={}
 for name in sorted({r['Name'] for r in rows}):
  a=[r for r in rows if r['Name']==name]; c=[float(r['CPUPerc'].rstrip('%')) for r in a]; m=[mem(r['MemUsage']) for r in a]
  result[name]={'samples':len(a),'cpu_mean_pct':statistics.mean(c),'cpu_max_pct':max(c),'memory_mean_mib':statistics.mean(m),'memory_max_mib':max(m),'memory_first_mib':m[0],'memory_last_mib':m[-1]}
 return result
s=json.loads((R/f'{prefix}-100vu-measure.json').read_text(encoding='utf-8')); m=s['metrics']
log=(R/f'{prefix}-100vu-measure.log').read_text(encoding='utf-8')
start=int(re.search(r'WINDOW_START_MS=(\d+)',log).group(1)); end=start+1800000
rows=json.loads((R/f'{prefix}-100vu-resources.json').read_text(encoding='utf-8'))
def values(k,default=None): return m[k]['values'] if k in m else default
a={'start_kst':datetime.datetime.fromtimestamp(start/1000,datetime.timezone(datetime.timedelta(hours=9))).isoformat(),'duration_seconds':1800,'vus':100,'requests':values('measured_requests')['count'],'rps':values('measured_requests')['count']/1800,'error_rate':values('request_failed')['rate'],'negative':values('negative_timing_samples')['count'],'checks':values('checks'),'latency_ms':{k:values(k+'_ms') for k in ('list','history')},'refresh':{'count':values('refresh_requests')['count'],'error_rate':values('refresh_failed')['rate'],'latency_ms':values('refresh_ms'),'negative':values('refresh_negative')['count']},'resources':resources([r for r in rows if r['sample_start_ms']>=start and r['sample_end_ms']<=end]),'buckets':[],'thresholds_passed':all(t['ok'] for v in m.values() for t in v.get('thresholds',{}).values())}
for i in range(6):
 b=f'bucket_{i}_'; lo=start+i*300000; hi=lo+300000
 a['buckets'].append({'minutes':[i*5,(i+1)*5],'requests':values(b+'requests')['count'],'rps':values(b+'requests')['count']/300,'error_rate':values(b+'failed')['rate'],'negative':values(b+'negative')['count'],'latency_ms':{k:values(b+k+'_ms') for k in ('list','history')},'refresh_count':values(b+'refresh',{'count':0})['count'],'refresh_ms':values(b+'refresh_ms'),'resources':resources([r for r in rows if r['sample_start_ms']>=lo and r['sample_end_ms']<=hi])})
assert sum(b['requests'] for b in a['buckets'])==a['requests']
assert sum(b['refresh_count'] for b in a['buckets'])==a['refresh']['count']
(R/f'{prefix}-analysis.json').write_text(json.dumps(a,indent=2),encoding='utf-8')
print(json.dumps(a,indent=2))
