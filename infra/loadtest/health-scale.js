import http from 'k6/http';
import {sleep,check,fail} from 'k6';
export const options={vus:1,iterations:1,thresholds:{checks:['rate==1']}};
export default function(){
 let ready=false;
 for(let i=0;i<45;i++){
  if(http.get('http://api:8080/api/health',{timeout:'2s'}).status===200){ready=true;break;}
  sleep(1);
 }
 check(ready,{'isolated API ready':x=>x});
 if(!ready)fail('API not ready');
}
