// Outputs: dedicated read, dedicated write, local audit. Never publishes MQTT.
const KEY='dasPlcDemoOriginal', LOCK='dasPlcDemoPending';
const audit=(result,reason,extra={})=>({topic:'das-local/plc-manual',payload:{t:new Date().toISOString(),result,reason,...extra}});
const values={STOP:[0,0],IDLE:[1,0],RUN:[2,0],FAULT:[3,1]};
let pending=context.get(LOCK);
function finish(result,reason,extra={}){
 if(pending){clearTimeout(pending.timer);context.set(LOCK,undefined);}
 node.status({fill:result==='VERIFIED'?'green':'red',shape:'dot',text:reason});
 return [null,null,audit(result,reason,{action:pending?.action,values:pending?.values,...extra})];
}
function read(stage){
 return [{demoToken:pending.token,demoStage:stage},null,null];
}
function write(){
 return [null,{demoToken:pending.token,demoStage:'write',demoAddress:'D3000,2',payload:pending.values},null];
}
function words(raw){
 if(!Array.isArray(raw)||raw.length!==3||!raw.every(v=>Number.isInteger(v)&&v>=-32768&&v<=65535))return null;
 const d=raw.map(v=>v&65535);return d[0]<=3?d:null;
}
if(!msg.demoStage){
 if(env.get('DAS_PLC_WRITE_ENABLED')!=='true')return [null,null,audit('REJECTED','manual write disabled')];
 const action=msg.demoAction;
 if(!Object.hasOwn(values,action)&&action!=='RESTORE')return [null,null,audit('REJECTED','unknown action')];
 if(pending)return [null,null,audit('REJECTED','another request is in progress')];
 let original;
 try{
  // Node-RED silently falls back to default memory for an unknown store name.
  const probe='plc-demo:'+Date.now();flow.set('dasPlcDemoFileProbe',probe,'file');
  const fallback=flow.get('dasPlcDemoFileProbe');flow.set('dasPlcDemoFileProbe',undefined,'file');
  if(fallback===probe)throw Error('file store falls back to default context');
  original=flow.get(KEY,'file');
 }catch(e){return [null,null,audit('FAILED','file context unavailable: '+e.message)];}
 if(action==='RESTORE'&&!original)return [null,null,audit('REJECTED','no saved original')];
 if(original&&(!Array.isArray(original.values)||original.values.length!==2||!original.values.every(v=>Number.isInteger(v)&&v>=0&&v<=65535)||original.values[0]>3))return [null,null,audit('FAILED','invalid saved original')];
 const counter=(context.get('demoCounter')||0)+1;context.set('demoCounter',counter);
 pending={token:Date.now()+':'+counter,action,values:action==='RESTORE'?original.values:values[action]};
 const token=pending.token;
 pending.timer=setTimeout(()=>{
  const active=context.get(LOCK);if(active?.token!==token)return;
  context.set(LOCK,undefined);
  node.send([null,null,audit('FAILED','timeout; write outcome may be unknown; backup retained',{action:active.action,values:active.values})]);
 },8000);
 context.set(LOCK,pending);
 return original?write():read('save');
}
// Late replies from a timed-out request cannot initiate further writes.
if(!pending||pending.token!==msg.demoToken)return null;
if(msg.error||msg.problem||msg.mcReadDetails?.errorMsg||msg.mcReadDetails?.isGood===false||msg.mcWriteDetails?.isGood===false){
 return finish('FAILED','MC request failed; backup retained',{error:String(msg.error?.message||msg.mcReadDetails?.errorMsg||'bad quality')});
}
if(msg.demoStage==='save'){
 const d=words(msg.payload);if(!d)return finish('FAILED','invalid initial read');
 try{flow.set(KEY,{values:d.slice(0,2),count:d[2],savedAt:new Date().toISOString()},'file');}
 catch(e){return finish('FAILED','cannot save original: '+e.message);}
 node.send([null,null,audit('SAVED','original saved',{values:d.slice(0,2)})]);
 return write();
}
if(msg.demoStage==='write'){
 if(msg.payload!==true)return finish('FAILED','write not acknowledged; backup retained');
 return read('verify');
}
if(msg.demoStage==='verify'){
 const d=words(msg.payload);
 if(!d||d[0]!==pending.values[0]||d[1]!==pending.values[1])return finish('FAILED','readback mismatch; backup retained',{readback:d});
 if(pending.action==='RESTORE'){
  try{flow.set(KEY,undefined,'file');}catch(e){return finish('FAILED','restore verified but backup clear failed');}
 }
 return finish('VERIFIED',pending.action==='RESTORE'?'original restored':'test write verified',{readback:d});
}
return finish('FAILED','unknown response stage');
