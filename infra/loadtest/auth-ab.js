import http from 'k6/http';
import exec from 'k6/execution';
import {check,fail,sleep} from 'k6';
import {Trend,Rate,Counter} from 'k6/metrics';
const mode=__ENV.AUTH_MODE;
if(!['repeat','reuse'].includes(mode))throw new Error('Invalid auth mode');
const fixtures=JSON.parse(open('/results/session-fixtures.json'));
const vus=Number(__ENV.TEST_VUS), seconds=Number(__ENV.TEST_SECONDS), phase=__ENV.TEST_PHASE;
if(![1,5,10].includes(vus)||!['warmup','measure'].includes(phase)||![30,120].includes(seconds))
 throw new Error('Invalid isolated session parameters');
const times={list:new Trend('list_ms',true),history:new Trend('history_ms',true)};
const loginTime=new Trend('setup_login_ms',true);
const repeatedTime=new Trend('login_ms',true);
const repeatedCount=new Counter('measured_login_requests');
const totalRepeated=new Counter('repeated_logins_total');
const allFailures=new Rate('all_request_failed');
const cycleTime=new Trend('cycle_ms',true);
const logins=new Counter('session_logins');
const counts=new Counter('measured_requests');
const listCount=new Counter('list_requests');
const historyCount=new Counter('history_requests');
const failures=new Rate('request_failed');
export const options={
 scenarios:{comparison:{executor:'constant-vus',vus,duration:seconds+'s',gracefulStop:'5s'}},
 thresholds:{checks:['rate==1'],request_failed:['rate==0'],measured_requests:['count>0'],
  session_logins:['count=='+vus],all_request_failed:['rate==0'],
  repeated_logins_total:[mode==='reuse'?'count==0':'count>0']},
 summaryTrendStats:['avg','min','med','max','p(95)','p(99)'],
};
function assert(v,label){if(!check(v,{[label]:x=>x}))fail(label);}
export function setup(){
 repeatedCount.add(0); totalRepeated.add(0);
 // Once per active session, before measurement window. Reused for every iteration.
 return fixtures.slice(0,vus).map(f=>{
  const r=http.post('http://api:8080/api/auth/login',JSON.stringify({email:f.email,password:f.password}),
   {headers:{'Content-Type':'application/json'},timeout:'10s',tags:{phase:'session_setup',name:'login'}});
  logins.add(1); loginTime.add(r.timings.duration);
  assert(r.status===200,'session login HTTP 200');
  const data=r.json();
  assert(data.member.memberId===f.memberId && !!data.tokens.accessToken,'session identity');
  return {...f,token:data.tokens.accessToken};
 });
}
function get(path,token,name){
 const inWindow=Date.now()-exec.scenario.startTime<seconds*1000;
 const r=http.get('http://api:8080/api'+path,{headers:{Authorization:'Bearer '+token},
  timeout:'10s',redirects:0,tags:{name,phase}});
 if(inWindow){
  times[name].add(r.timings.duration);counts.add(1);failures.add(r.status!==200);allFailures.add(r.status!==200);
  (name==='list'?listCount:historyCount).add(1);
 }
 assert(r.status===200,name+' HTTP 200');
 return r.json();
}
function repeatLogin(f){
 const inWindow=Date.now()-exec.scenario.startTime<seconds*1000;
 const r=http.post('http://api:8080/api/auth/login',JSON.stringify({email:f.email,password:f.password}),
  {headers:{'Content-Type':'application/json'},timeout:'10s',redirects:0,tags:{phase,name:'login',mode}});
 totalRepeated.add(1);
 if(inWindow){repeatedTime.add(r.timings.duration);repeatedCount.add(1);allFailures.add(r.status!==200);}
 assert(r.status===200,'repeat login HTTP 200');
 const body=r.json();
 assert(body.member.memberId===f.memberId && !!body.tokens.accessToken,'repeat login identity');
 return body.tokens.accessToken;
}
export default function(data){
 const cycleStart=Date.now();
 if(__VU===1&&__ITER===0)console.log('WINDOW_START_MS='+exec.scenario.startTime);
 const f=data[__VU-1];
 const token=mode==='repeat'?repeatLogin(f):f.token;
 const rooms=get('/chats',token,'list');
 assert(rooms.length===f.rooms.length,'all fixture rooms present');
 const roomIds={};
 for(const room of rooms){
  const expected=f.rooms.find(x=>x.characterId===String(room.characterId));
  assert(!!expected && !roomIds[room.characterId],'room ownership and uniqueness');
  roomIds[room.characterId]=true;
  assert(room.lastMessage.id===expected.newestId && room.unreadCount===expected.unreadCount,'latest message and unread count');
 }
 const target=f.rooms[__ITER%f.rooms.length];
 let cursor=null,previous=Infinity;
 const seen={};
 for(let pageIndex=0;pageIndex<3;pageIndex++){
  sleep(0.2);
  const page=get('/chats/'+target.characterId+'/messages?limit=20'+
   (cursor?'&cursor='+encodeURIComponent(cursor):''),token,'history');
  assert(page.items.length===20 && !!page.nextCursor,'20 messages and older page exists');
  let last=-1;
  for(const item of page.items){
   const expected=target.expected[item.id];
   assert(!!expected && !seen[item.id],'expected unique message');
   assert(item.text===expected.text && item.sender===expected.sender &&
    String(item.characterId)===target.characterId,'message content and ownership');
   assert(Number(item.id)>last && Number(item.id)<previous,'ordered page and cursor boundary');
   seen[item.id]=true;last=Number(item.id);
  }
  previous=Number(page.items[0].id);cursor=page.nextCursor;
 }
 assert(Object.keys(seen).length===60,'latest 60 messages without gaps');
 sleep(0.2);
 if(cycleStart-exec.scenario.startTime<seconds*1000)cycleTime.add(Date.now()-cycleStart);
}
export function handleSummary(data){
 return {['/results/ab-'+vus+'vu-'+mode+'-'+phase+'.json']:JSON.stringify(data,null,2)};
}

