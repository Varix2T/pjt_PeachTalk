import subprocess,json
from pathlib import Path
p=Path(__file__).resolve().parent;out=p/'results/direct-guardrail-calibration-20261123.json';assert not out.exists();rows=[]
for kind in ['guardrail','counted_guardrail','counted_guardrail','guardrail']:
 row=json.loads(subprocess.check_output(['python',str(p/'direct-guardrail-calibration.py'),kind,'100'],text=True));rows.append(row);out.write_text(json.dumps(rows,indent=2));print(json.dumps({k:v for k,v in row.items() if k!='rows'}),flush=True)
