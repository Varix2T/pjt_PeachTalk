import http from 'k6/http';
import exec from 'k6/execution';
import { check, fail, sleep } from 'k6';
import { Trend, Rate, Counter } from 'k6/metrics';
const fixtures = JSON.parse(open('/results/comparison-fixtures.json'));
const vus = Number(__ENV.TEST_VUS);
const seconds = Number(__ENV.TEST_SECONDS);
const phase = __ENV.TEST_PHASE;
if (![1,5,10].includes(vus) || !['warmup','measure'].includes(phase) || ![30,120].includes(seconds))
  throw new Error('Only approved isolated comparison parameters are allowed');
const times = { login: new Trend('login_ms', true), list: new Trend('list_ms', true),
  history: new Trend('history_ms', true) };
const failures = new Rate('request_failed');
const counts = new Counter('measured_requests');
export const options = {
  scenarios: { comparison: { executor: 'constant-vus', vus, duration: seconds+'s', gracefulStop: '5s' } },
  thresholds: { checks: ['rate==1'], request_failed: ['rate==0'], measured_requests: ['count>0'] },
  summaryTrendStats: ['avg','min','med','max','p(95)','p(99)'],
};
function assert(value, label) { if (!check(value,{[label]: x=>x})) fail(label); }
function req(method,path,body,token,name) {
  const inWindow = Date.now() - exec.scenario.startTime < seconds*1000;
  const r = http.request(method,'http://api:8080/api'+path,body===null?null:JSON.stringify(body),
    { headers: {'Content-Type':'application/json',...(token?{Authorization:'Bearer '+token}:{})},
      tags:{name,phase}, timeout:'10s', redirects:0 });
  if(inWindow) { times[name].add(r.timings.duration); failures.add(r.status!==200); counts.add(1,{api:name}); }
  assert(r.status===200,name+' HTTP 200');
  return r.json();
}
export default function() {
  if(__VU===1 && __ITER===0) console.log('WINDOW_START_MS='+exec.scenario.startTime);
  const f=fixtures[((__VU-1)+__ITER*vus)%fixtures.length];
  const login=req('POST','/auth/login',{email:f.email,password:f.password},null,'login');
  assert(login.member.memberId===f.memberId && !!login.tokens.accessToken,'login identity');
  const token=login.tokens.accessToken;
  sleep(0.2);
  const rooms=req('GET','/chats',null,token,'list');
  assert(rooms.length===1 && String(rooms[0].characterId)===f.characterId,'room ownership');
  let cursor=null, previous=Infinity, pages=0;
  const seen={};
  do {
    sleep(0.2);
    const page=req('GET','/chats/'+f.characterId+'/messages?limit=5'+
      (cursor?'&cursor='+encodeURIComponent(cursor):''),null,token,'history');
    assert(Array.isArray(page.items) && page.items.length>0 && page.items.length<=5,'page size');
    let last=-1;
    for(const item of page.items) {
      const expected=f.expected[item.id];
      assert(!!expected && !seen[item.id],'no duplicate or unexpected message');
      assert(item.text===expected.text && item.sender===expected.sender &&
        String(item.characterId)===f.characterId,'message content');
      assert(Number(item.id)>last && Number(item.id)<previous,'page order and boundary');
      seen[item.id]=true; last=Number(item.id);
    }
    previous=Number(page.items[0].id); cursor=page.nextCursor; pages++;
    assert(pages<=10,'finite pagination');
  } while(cursor);
  assert(Object.keys(seen).length===Object.keys(f.expected).length,'no missing messages');
  sleep(0.2);
}
export function handleSummary(data) {
  return {['/results/comparison-'+vus+'vu-'+phase+'.json']:JSON.stringify(data,null,2)};
}

