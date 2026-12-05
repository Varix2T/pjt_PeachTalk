import http from 'k6/http';
import exec from 'k6/execution';
import {check,fail,sleep} from 'k6';
import {Trend,Rate,Counter} from 'k6/metrics';
import {SharedArray} from 'k6/data';
const fixtures=new SharedArray('scale-fixtures',()=>JSON.parse(open('/results/scale-fixtures.json')));
let localFixture;
const vus=Number(__ENV.TEST_VUS), seconds=Number(__ENV.TEST_SECONDS), phase=__ENV.TEST_PHASE;
if(![50,75,100].includes(vus)||!['warmup','measure'].includes(phase)||![10,60,300].includes(seconds))
 throw new Error('Invalid isolated session parameters');
const times={list:new Trend('list_ms',true),history:new Trend('history_ms',true)};
const loginTime=new Trend('session_login_ms',true);
const logins=new Counter('session_logins');
const counts=new Counter('measured_requests');
const listCount=new Counter('list_requests');
const historyCount=new Counter('history_requests');
const failures=new Rate('request_failed');
const negativeTimings=new Counter('negative_timing_samples');
export const options={
 scenarios:{comparison:{executor:'constant-vus',vus,duration:seconds+'s',gracefulStop:'5s'}},
 thresholds:{checks:['rate==1'],request_failed:['rate==0'],measured_requests:['count>0'],
  session_logins:['count=='+vus]},
 summaryTrendStats:['avg','min','med','max','p(95)','p(99)'],
};
function assert(v,label){if(!check(v,{[label]:x=>x}))fail(label);}
export function setup(){
 assert(fixtures.length===50 && new Set(Array.from({length:fixtures.length},(_,i)=>fixtures[i].memberId)).size===50,"50 distinct accounts");
 // Once per active session, before measurement window. Reused for every iteration.
 return Array.from({length:vus},(_,i)=>fixtures[i%fixtures.length]).map(f=>{
  const r=http.post('http://api:8080/api/auth/login',JSON.stringify({email:f.email,password:f.password}),
   {headers:{'Content-Type':'application/json'},timeout:'10s',tags:{phase:'session_setup',name:'login'}});
  logins.add(1); loginTime.add(r.timings.duration);
  assert(r.status===200,'session login HTTP 200');
  const data=r.json();
  assert(data.member.memberId===f.memberId && !!data.tokens.accessToken,'session identity');
  return {token:data.tokens.accessToken};
 });
}
function get(path,token,name){
 const inWindow=Date.now()-exec.scenario.startTime<seconds*1000;
 const r=http.get('http://api:8080/api'+path,{headers:{Authorization:'Bearer '+token},
  timeout:'10s',redirects:0,tags:{name,phase}});
 if(inWindow){
  negativeTimings.add(r.timings.duration<0?1:0);
  times[name].add(r.timings.duration);counts.add(1);failures.add(r.status!==200);
  (name==='list'?listCount:historyCount).add(1);
 }
 assert(r.status===200,name+' HTTP 200');
 return r.json();
}
export default function(data){
 if(__VU===1&&__ITER===0)console.log('WINDOW_START_MS='+exec.scenario.startTime);
 if(!localFixture) localFixture=fixtures[(__VU-1)%fixtures.length];
 const f=localFixture;
 const token=data[__VU-1].token;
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
}
export function handleSummary(data){
 return {['/results/'+(__ENV.RESULT_PREFIX||'scale-20261120')+'-'+vus+'vu-'+phase+'.json']:JSON.stringify(data,null,2)};
}

