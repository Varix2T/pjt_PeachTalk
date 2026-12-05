import http from 'k6/http';
import {check,fail,sleep} from 'k6';
import {Counter,Rate,Trend} from 'k6/metrics';
import {timingAnomaly} from './timing-diagnostics.js';
const base='http://api:8080/api';
const errors=new Rate('flow_error_rate'), requests=new Counter('flow_requests');
const negative=new Counter('negative_duration'), anomalies=new Counter('timing_anomalies');
const sentCount=new Counter('sent_messages'), replyCount=new Counter('received_replies');
const times=Object.fromEntries(['login','characters','open','list','history','send'].map(k=>[k,new Trend(k+'_ms',true)]));
let diagnosticLogs=0;
export const options={scenarios:{flow:{executor:'per-vu-iterations',vus:100,iterations:1,maxDuration:'2m'}},
 thresholds:{checks:['rate==1'],flow_error_rate:['rate==0'],flow_requests:['count==800'],sent_messages:['count==100'],received_replies:['count==100'],iterations:['count==100']},summaryTrendStats:['avg','min','max','p(95)'],setupTimeout:'1m'};
function assert(ok,label){if(!check(ok,{[label]:v=>v}))fail(label);}
function observe(r,step,start,phase){
 negative.add(r.timings.duration<0?1:0);
 const d=timingAnomaly(r,{step,phase,vu:typeof __VU==='undefined'?0:__VU,iteration:typeof __ITER==='undefined'?-1:__ITER,startedAtMs:start,wallElapsedMs:Date.now()-start});
 anomalies.add(d?1:0);
 if(d&&diagnosticLogs++<5)console.warn('TIMING_ANOMALY='+JSON.stringify(d));
}
function req(method,path,body,token,step){
 const start=Date.now();
 const r=http.request(method,base+path,body===null?null:JSON.stringify(body),{headers:{'Content-Type':'application/json',...(token?{Authorization:'Bearer '+token}:{})},timeout:'30s',redirects:0,tags:{name:step,phase:'flow'}});
 observe(r,step,start,'flow');requests.add(1);errors.add(r.status!==200);times[step].add(r.timings.duration);
 if(step==='send')console.log('SEND_RESULT='+JSON.stringify({vu:__VU,status:r.status,duration_ms:r.timings.duration,started_ms:start,ended_ms:Date.now()}));
 assert(r.status===200,step+' HTTP 200');return r.json();
}
function createAccount(index){
 const ctx={step:'selftest',phase:'selftest',vu:0,iteration:0,startedAtMs:1,wallElapsedMs:2};
 assert(timingAnomaly({status:200,timings:{duration:1,sending:1}},ctx)===null,'diagnostics ignore normal timing');
 const d=timingAnomaly({status:200,timings:{duration:-1,sending:-2},body:'never-log',headers:{Authorization:'never-log'}},ctx);
 assert(d.timings.duration===-1&&d.timings.sending===-2&&!JSON.stringify(d).includes('never-log'),'negative diagnostic includes timing only');
 const stamp=String(Date.now()+index);
 const f={email:'journey427-'+stamp+'@example.invalid',password:'LocalSmoke427Pass',stamp};
 const body={email:f.email,password:f.password,nickname:'jr'+stamp.slice(-9),birthday:'2000-01-01',agreements:['TERMS_OF_SERVICE','PRIVACY_POLICY'].map(termsType=>({termsType,version:'smoke-427',agreed:true}))};
 const t=Date.now();const r=http.post(base+'/auth/signup',{request:http.file(JSON.stringify(body),'request.json','application/json')},{timeout:'10s',tags:{name:'signup',phase:'prepare'}});
 observe(r,'signup',t,'prepare');assert(r.status===200,'new isolated account created');
 return f;
}
export function setup(){return Array.from({length:100},(_,index)=>createAccount(index));}
export default function(accounts){
 const f=accounts[__VU-1];
 const auth=req('POST','/auth/login',{email:f.email,password:f.password},null,'login');
 assert(!!auth.tokens.accessToken&&!!auth.member.memberId,'authenticated session');
 const token=auth.tokens.accessToken;
 const chars=req('GET','/characters',null,token,'characters');assert(chars.length>0,'public character available');
 const characterId=String(chars[0].id);
 const room=req('POST','/chats/'+characterId,null,token,'open');
 assert(room.lastMessage&&room.lastMessage.sender==='ai','initial greeting exists');
 const expected={[room.lastMessage.id]:room.lastMessage};let latest=room.lastMessage.id,previousQuota=null;
 function verify(){
  const rooms=req('GET','/chats',null,token,'list');
  assert(rooms.length===1&&String(rooms[0].characterId)===characterId&&rooms[0].lastMessage.id===latest,'list shows this account latest reply');
  const page=req('GET','/chats/'+characterId+'/messages?limit=20',null,token,'history');
  assert(page.items.length===Object.keys(expected).length&&!page.nextCursor,'all saved messages returned');
  const seen={};let last=-1;
  for(const item of page.items){
   const e=expected[item.id];
   assert(!!e&&!seen[item.id]&&Number(item.id)>last,'unique ordered saved message');
   assert(item.text===e.text&&item.sender===e.sender&&String(item.characterId)===characterId,'saved content sender and room match');
   seen[item.id]=true;last=Number(item.id);
  }
 }
 verify();
 for(let i=0;i<1;i++){
  sleep(0.2);
  const text='안녕! 오늘 하루를 시작하는 팬에게 짧게 응원 한마디 해줘.', clientMessageId='journey427-'+f.stamp+'-'+i;
  const result=req('POST','/chats/'+characterId+'/messages',{text,clientMessageId},token,'send');
  const user=result.userMessage,reply=result.aiMessage;
  assert(result.clientMessageId===clientMessageId&&user&&reply,'send returns correlated user message and reply');
  assert(user.text===text&&user.sender==='user'&&String(user.characterId)===characterId,'sent message matches input');
  assert(reply.sender==='ai'&&!!reply.text&&String(reply.characterId)===characterId,'nonempty reply from selected character');
  assert(!expected[user.id]&&!expected[reply.id]&&Number(reply.id)>Number(user.id)&&Number(user.id)>Number(latest),'new ordered message ids');
  assert(Number.isInteger(result.remainingQuota)&&result.remainingQuota>=0&&(previousQuota===null||result.remainingQuota===previousQuota-1),'quota decreases once per turn');
  previousQuota=result.remainingQuota;sentCount.add(1);replyCount.add(1);
  expected[user.id]=user;expected[reply.id]=reply;latest=reply.id;
  verify();
  console.log('AI_REPLY='+JSON.stringify({vu:__VU,text:reply.text,emotion:reply.emotion}));
 }
 console.log('FLOW_RESULT='+JSON.stringify({vu:__VU,memberId:auth.member.memberId,characterId,turns:1,totalMessages:Object.keys(expected).length,remainingQuota:previousQuota,answerMode:'local-only'}));
}
export function handleSummary(data){return {'/results/db-isolation-dedicated100-20261123-summary.json':JSON.stringify(data,null,2)};}
