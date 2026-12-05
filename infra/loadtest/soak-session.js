import http from 'k6/http';
import exec from 'k6/execution';
import {check,fail,sleep} from 'k6';
import {Trend,Rate,Counter} from 'k6/metrics';
import encoding from 'k6/encoding';
import {SharedArray} from 'k6/data';
const fixtures=new SharedArray('scale-fixtures',()=>JSON.parse(open('/results/scale-fixtures.json')));
let localFixture,session;
const vus=Number(__ENV.TEST_VUS), seconds=Number(__ENV.TEST_SECONDS), phase=__ENV.TEST_PHASE;
if(!((vus===1&&phase==='smoke'&&seconds===10)||(vus===100&&((phase==='warmup'&&seconds===60)||(phase==='measure'&&seconds===1800)))))
 throw new Error('Invalid isolated session parameters');
const times={list:new Trend('list_ms',true),history:new Trend('history_ms',true)};
const loginTime=new Trend('session_login_ms',true);
const logins=new Counter('session_logins');
const counts=new Counter('measured_requests');
const listCount=new Counter('list_requests');
const historyCount=new Counter('history_requests');
const failures=new Rate('request_failed');
const negativeTimings=new Counter('negative_timing_samples');
const refreshCount=new Counter('refresh_requests');
const refreshFailed=new Rate('refresh_failed');
const refreshTime=new Trend('refresh_ms',true);
const refreshNegative=new Counter('refresh_negative');
const buckets=Array.from({length:6},(_,i)=>({
 list:new Trend('bucket_'+i+'_list_ms',true),history:new Trend('bucket_'+i+'_history_ms',true),
 requests:new Counter('bucket_'+i+'_requests'),failed:new Rate('bucket_'+i+'_failed'),negative:new Counter('bucket_'+i+'_negative'),
 refresh:new Counter('bucket_'+i+'_refresh'),refreshTime:new Trend('bucket_'+i+'_refresh_ms',true)}));
function bucket(){return Math.min(5,Math.max(0,Math.floor((Date.now()-exec.scenario.startTime)/300000)));}
function unpack(tokens,memberId){
 const claims=JSON.parse(encoding.b64decode(tokens.accessToken.split('.')[1],'rawurl','s'));
 assert(String(claims.sub)===String(memberId),'access token identity');
 assert(tokens.accessTokenExpiresIn===1800 && claims.exp*1000>Date.now(),'30 minute access lifetime');
 assert(!!tokens.refreshToken,'refresh token exists');
 return {token:tokens.accessToken,refreshToken:tokens.refreshToken,renewAt:claims.exp*1000-60000};
}
function renew(){
 const old=session.refreshToken, b=bucket();
 const r=http.post('http://api:8080/api/auth/reissue',JSON.stringify({refreshToken:old}),
  {headers:{'Content-Type':'application/json'},timeout:'10s',redirects:0,tags:{name:'reissue',phase}});
 refreshCount.add(1);refreshFailed.add(r.status!==200);refreshTime.add(r.timings.duration);refreshNegative.add(r.timings.duration<0?1:0);
 buckets[b].refresh.add(1);buckets[b].refreshTime.add(r.timings.duration);
 assert(r.status===200,'reissue HTTP 200');
 session=unpack(r.json(),localFixture.memberId);
 assert(session.refreshToken!==old,'refresh token rotated');
}
export const options={
 scenarios:{comparison:{executor:'constant-vus',vus,duration:seconds+'s',gracefulStop:'5s'}},
 thresholds:{checks:['rate==1'],request_failed:['rate==0'],measured_requests:['count>0'],
  session_logins:['count=='+vus],refresh_requests:['count=='+(phase==='warmup'?0:vus)],refresh_failed:['rate==0']},
 summaryTrendStats:['avg','min','med','max','p(95)','p(99)'],
};
function assert(v,label){if(!check(v,{[label]:x=>x}))fail(label);}
export function setup(){
 refreshCount.add(0);if(phase==='warmup')refreshFailed.add(false);refreshNegative.add(0);
 assert(fixtures.length===50 && new Set(Array.from({length:fixtures.length},(_,i)=>fixtures[i].memberId)).size===50,"50 distinct accounts");
 // Once per active session, before measurement window. Reused for every iteration.
 return Array.from({length:vus},(_,i)=>fixtures[i%fixtures.length]).map(f=>{
  const r=http.post('http://api:8080/api/auth/login',JSON.stringify({email:f.email,password:f.password}),
   {headers:{'Content-Type':'application/json'},timeout:'10s',tags:{phase:'session_setup',name:'login'}});
  logins.add(1); loginTime.add(r.timings.duration);
  assert(r.status===200,'session login HTTP 200');
  const data=r.json();
  assert(data.member.memberId===f.memberId && !!data.tokens.accessToken,'session identity');
  const value=unpack(data.tokens,f.memberId);
  if(phase==='smoke') value.renewAt=Date.now()+2000;
  return value;
 });
}
function get(path,token,name){
 if(Date.now()>=session.renewAt) renew();
 token=session.token;
 const b=bucket();
 const inWindow=Date.now()-exec.scenario.startTime<seconds*1000;
 const r=http.get('http://api:8080/api'+path,{headers:{Authorization:'Bearer '+token},
  timeout:'10s',redirects:0,tags:{name,phase}});
 if(inWindow){
  buckets[b][name].add(r.timings.duration);buckets[b].requests.add(1);buckets[b].failed.add(r.status!==200);buckets[b].negative.add(r.timings.duration<0?1:0);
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
 if(!session) session={...data[__VU-1]};
 const token=session.token;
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

