const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
function harness(enabled=true){
 const memory=new Map(),persistent=new Map(),flowMemory=new Map(),sent=[],timers=[];
 const store=m=>({get:k=>m.get(k),set:(k,v)=>m.set(k,v)});
 const flow={get:(k,s)=>(s==='file'?persistent:flowMemory).get(k),set:(k,v,s)=>(s==='file'?persistent:flowMemory).set(k,v)};
 const scope={msg:null,flow,context:store(memory),env:{get:()=>String(enabled)},Date,
  setTimeout:f=>{timers.push(f);return timers.length;},clearTimeout:()=>{},
  node:{send:m=>sent.push(m),status:()=>{}}};
 const code=new vm.Script('(function(){'+fs.readFileSync(path.join(__dirname,'src/plc-manual.js'),'utf8')+'})()');
 const run=m=>{scope.msg=structuredClone(m);return code.runInNewContext(scope);};
 return {run,persistent,sent,timers,flow};
}
const request=action=>({demoAction:action});
function advance(h,action,original=[2,0,42]){
 const read=h.run(request(action))[0];
 const write=h.run({...read,payload:original})[1];
 const verify=h.run({...write,payload:true,mcWriteDetails:{isGood:true}})[0];
 return {read,write,verify};
}
test('default disabled and unknown actions issue no IO',()=>{
 assert.equal(harness(false).run(request('FAULT'))[0],null);
 assert.equal(harness().run(request('unknown'))[0],null);
});
for(const [action,values] of [['STOP',[0,0]],['IDLE',[1,0]],['RUN',[2,0]],['FAULT',[3,1]]])test(action+' saves first read, writes only D3000/D3001, verifies',()=>{
 const h=harness(),{write,verify}=advance(h,action);
 assert.deepEqual(Array.from(write.payload),values);assert.equal(write.demoAddress,'D3000,2');
 const result=h.run({...verify,payload:[...values,42]});assert.equal(result[2].payload.result,'VERIFIED');
 assert.deepEqual(Array.from(h.persistent.get('dasPlcDemoOriginal').values),[2,0]);
});
test('second write preserves first original; successful restore clears it',()=>{
 const h=harness(),first=advance(h,'FAULT',[1,0,42]);h.run({...first.verify,payload:[3,1,42]});
 const write=h.run(request('STOP'))[1];assert.deepEqual(Array.from(h.persistent.get('dasPlcDemoOriginal').values),[1,0]);
 const verify=h.run({...write,payload:true})[0];h.run({...verify,payload:[0,0,42]});
 const restore=h.run(request('RESTORE'))[1];assert.deepEqual(Array.from(restore.payload),[1,0]);
 const read=h.run({...restore,payload:true})[0];assert.ok(h.persistent.get('dasPlcDemoOriginal'));
 h.run({...read,payload:[1,0,42]});assert.equal(h.persistent.get('dasPlcDemoOriginal'),undefined);
});
test('failed initial read cannot write or reserve original',()=>{
 const h=harness(),read=h.run(request('FAULT'))[0];
 assert.equal(h.run({...read,payload:[99,0,42]})[1],null);assert.equal(h.persistent.get('dasPlcDemoOriginal'),undefined);
});
test('busy rejects double click; failure and mismatched restore preserve backup',()=>{
 const h=harness(),read=h.run(request('FAULT'))[0];assert.equal(h.run(request('RUN'))[0],null);
 const write=h.run({...read,payload:[2,0,42]})[1];
 assert.equal(h.run({...write,payload:false,error:{message:'denied'}})[2].payload.result,'FAILED');
 const restore=h.run(request('RESTORE'))[1],verify=h.run({...restore,payload:true})[0];
 assert.equal(h.run({...verify,payload:[3,1,42]})[2].payload.result,'FAILED');assert.ok(h.persistent.get('dasPlcDemoOriginal'));
});
test('timeout preserves backup and ignores late reply',()=>{
 const h=harness(),{verify}=advance(h,'FAULT');h.timers.at(-1)();
 assert.equal(h.sent.at(-1)[2].payload.result,'FAILED');assert.equal(h.run({...verify,payload:[3,1,42]}),null);
 assert.ok(h.persistent.get('dasPlcDemoOriginal'));
});
test('restore without backup does not issue IO',()=>{const out=harness().run(request('RESTORE'));assert.equal(out[0],null);assert.equal(out[1],null);});
test('missing file store must not silently use memory',()=>{
 const h=harness(),data=new Map();h.flow.get=k=>data.get(k);h.flow.set=(k,v)=>data.set(k,v);
 const out=h.run(request('FAULT'));assert.equal(out[0],null);assert.equal(out[1],null);assert.equal(out[2].payload.result,'FAILED');
});
test('import keeps all existing read paths intact; new buttons cannot run automatically',()=>{
 const hashes=require('./fixtures/existing-node-hashes.json');
 const flow=JSON.parse(fs.readFileSync(path.join(__dirname,'ontrack-das-integrated.json')));
 const crypto=require('node:crypto');
 for(const [id,hash] of Object.entries(hashes))assert.equal(crypto.createHash('sha256').update(JSON.stringify(flow.find(n=>n.id===id))).digest('hex'),hash);
 assert.equal(flow.find(n=>n.type==='tab').env.find(n=>n.name==='DAS_PLC_WRITE_ENABLED').value,'false');
 const base=flow.filter(n=>hashes[n.id]||n.type==='tab');
 const added=flow.filter(n=>!base.some(b=>b.id===n.id));
 const buttons=added.filter(n=>n.type==='inject');assert.equal(buttons.length,5);
 for(const b of buttons){assert.equal(b.once,false);assert.equal(b.repeat,'');}
 assert.equal(added.find(n=>n.type==='Ind MC Write').connection,base.find(n=>n.type==='Ind MC Read').connection);
 const visited=new Set(),queue=base.filter(n=>n.type==='inject'&&(n.once||n.repeat)).map(n=>n.id);
 while(queue.length){const id=queue.shift();if(visited.has(id))continue;visited.add(id);assert.notEqual(id,'plc-demo-write');queue.push(...(flow.find(n=>n.id===id)?.wires||[]).flat());}
});
