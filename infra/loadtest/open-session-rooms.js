import http from 'k6/http';
import {check,fail} from 'k6';
const fs=JSON.parse(open('/results/comparison-fixtures.json'));
export const options={vus:1,iterations:1,thresholds:{checks:['rate==1']}};
function ok(r,label){if(!check(r,{[label]:x=>x.status===200}))fail(label);return r.json();}
export default function(){
 for(const f of fs){
  const login=ok(http.post('http://api:8080/api/auth/login',JSON.stringify({email:f.email,password:f.password}),
   {headers:{'Content-Type':'application/json'}}),'login');
  const p={headers:{Authorization:'Bearer '+login.tokens.accessToken}};
  const chars=ok(http.get('http://api:8080/api/characters',p),'characters');
  for(const c of chars)ok(http.post('http://api:8080/api/chats/'+c.id,null,p),'open room');
 }
}

