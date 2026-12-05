import http from 'k6/http';
import {check,fail,sleep} from 'k6';
const accounts=[];
export const options={vus:1,iterations:1,setupTimeout:'5m',thresholds:{checks:['rate==1']}};
function ok(r,label){if(!check(r,{[label]:x=>x.status===200}))fail(label+' HTTP '+r.status);return r.json();}
export function setup(){
 const stamp=String(Date.now());
 for(let i=0;i<50;i++){
  const email='scale427-'+stamp+'-'+i+'@example.invalid',password='LocalSmoke427Pass';
  const body={email,password,nickname:'sc'+stamp.slice(-6)+String(i).padStart(2,'0'),birthday:'2000-01-01',agreements:['TERMS_OF_SERVICE','PRIVACY_POLICY'].map(termsType=>({termsType,version:'smoke-427',agreed:true}))};
  ok(http.post('http://api:8080/api/auth/signup',{request:http.file(JSON.stringify(body),'request.json','application/json')}),'signup');
  const login=ok(http.post('http://api:8080/api/auth/login',JSON.stringify({email,password}),{headers:{'Content-Type':'application/json'}}),'login');
  const params={headers:{Authorization:'Bearer '+login.tokens.accessToken}};
  const chars=ok(http.get('http://api:8080/api/characters',params),'characters');
  if(!chars.length)fail('No public characters');
  for(const c of chars)ok(http.post('http://api:8080/api/chats/'+c.id,null,params),'open room');
  accounts.push({email,password,memberId:login.member.memberId});
 }
 return accounts;
}
export default function(){}
export function teardown(data){console.log('SCALE_ACCOUNTS='+JSON.stringify(data));}
