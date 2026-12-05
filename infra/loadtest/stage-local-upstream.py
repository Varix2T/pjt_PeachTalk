import asyncio,json,time
from fastapi import FastAPI,Request
app=FastAPI();calls=[]
@app.post('/v1/chat/completions')
async def answer(request:Request):
 payload=await request.json();guard=payload['model']=='gpt-5.6-luna';start=time.perf_counter()
 await asyncio.sleep(1 if guard else 3)
 calls.append({'kind':'guardrail' if guard else 'generation','elapsed_ms':(time.perf_counter()-start)*1000})
 content={'blocked':False,'reason':None} if guard else {'text':'무료 단계별 시험용 응원 답변입니다.','emotion':'happy'}
 return {'choices':[{'finish_reason':'stop','message':{'content':json.dumps(content,ensure_ascii=False)}}],'usage':{'total_tokens':0}}
@app.get('/audit')
def audit():return {'calls':calls,'attempted':len(calls)}
if __name__=='__main__':
 import uvicorn
 uvicorn.run(app,host='0.0.0.0',port=8001,access_log=False,ssl_keyfile='/harness/results/gms-tls/key.pem',ssl_certfile='/harness/results/gms-tls/cert.pem')
