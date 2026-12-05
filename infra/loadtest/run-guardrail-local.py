import subprocess,json
from pathlib import Path
p=Path(__file__).resolve().parent
out=p/'results/guardrail-queue-20261123.json'
assert not out.exists()
rows=[]
for n in [20,200]:
 row=json.loads(subprocess.check_output(['python',str(p/'local-https-validation.py'),'guardrail',str(n)],text=True))
 rows.append(row);out.write_text(json.dumps(rows,indent=2))
 print(json.dumps({k:v for k,v in row.items() if k!='rows'}),flush=True)
