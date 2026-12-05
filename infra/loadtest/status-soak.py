import pathlib,json,re,datetime
p=pathlib.Path(__file__).resolve().parent/'results'
log=(p/'soak-20261120-100vu-measure.log').read_text(encoding='utf-8')
progress=re.findall(r'comparison\s+\[.*',log)
print(progress[-1] if progress else 'Starting')
f=p/'soak-20261120-100vu-resources-live.json'
if f.exists():
 try:
  a=json.loads(f.read_text(encoding='utf-8'))
  for name in sorted({r['Name'] for r in a}):
   z=[r for r in a if r['Name']==name][-1]
   print(name,z['CPUPerc'],z['MemUsage'])
 except ValueError: print('Resource checkpoint updating; retry later')
errors=[x for x in log.splitlines() if 'level=error' in x or 'thresholds on metrics' in x]
print('Error log lines:',len(errors))
