// Only anomalous timings are returned. Never include headers, bodies, URLs or tokens.
export function timingAnomaly(response, context){
 const fields=['duration','blocked','connecting','tls_handshaking','sending','waiting','receiving'];
 const timings={};
 for(const key of fields)timings[key]=response.timings[key];
 if(!fields.some(k=>timings[k]<0)&&context.wallElapsedMs>=0)return null;
 return {step:context.step,phase:context.phase,vu:context.vu,iteration:context.iteration,
  startedAtMs:context.startedAtMs,wallElapsedMs:context.wallElapsedMs,status:response.status,timings};
}
