// Native Node-RED MC Read/Write against localhost only. No real PLC connections.
const fs=require('node:fs'),path=require('node:path'),net=require('node:net');
const {spawn}=require('node:child_process'),{once}=require('node:events'),assert=require('node:assert/strict');
const deps=process.env.DAS_NODE_MODULES||'C:/dev/node-red-opcua-test/node_modules',hw=process.env.DAS_MC_NODE_MODULES||deps;
const mqtt=require(path.join(deps,'mqtt')),root=path.join(__dirname,'.runtime','plc-write-'+Date.now());fs.mkdirSync(root,{recursive:true});
let words=[2,0,40000],d200=40000,deny=false,log='',client;const writes=[],children=[],sockets=new Set(),results=[];
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
const server=net.createServer(socket=>{sockets.add(socket);socket.on('close',()=>sockets.delete(socket));socket.on('error',()=>{});let buffer=Buffer.alloc(0);
 socket.on('data',chunk=>{buffer=Buffer.concat([buffer,chunk]);while(buffer.length>=9){const size=9+buffer.readUInt16LE(7);if(buffer.length<size)return;
  const req=buffer.subarray(0,size);buffer=buffer.subarray(size);const cmd=req.readUInt16LE(11),addr=req.readUIntLE(15,3),count=req.readUInt16LE(19);let error=0,values=[];
  if(cmd===0x0401){values=addr===200?[(++d200)&65535]:addr===3000?words.slice(0,count):[];}
  else if(cmd===0x1401){assert.equal(addr,3000);assert.equal(count,2);const data=[req.readUInt16LE(21),req.readUInt16LE(23)];writes.push({address:addr,count,values:data,denied:deny});if(deny)error=0xc051;else words=[...data,words[2]];deny=false;}
  else throw Error('unexpected command '+cmd);
  const reply=Buffer.alloc(11+values.length*2);reply.writeUInt16LE(0xd0,0);req.copy(reply,2,2,7);reply.writeUInt16LE(2+values.length*2,7);reply.writeUInt16LE(error,9);values.forEach((v,i)=>reply.writeUInt16LE(v,11+i*2));socket.write(reply);
 }});
});
async function listen(s){await new Promise(r=>s.listen(0,'127.0.0.1',r));return s.address().port;}
async function port(){const s=net.createServer(),p=await listen(s);await new Promise(r=>s.close(r));return p;}
async function wait(pred,label,ms=75000){const end=Date.now()+ms;while(Date.now()<end){if(pred())return;await sleep(80);}throw Error('TIMEOUT '+label);}
function launch(exe,args){const child=spawn(exe,args,{cwd:root,windowsHide:true});children.push(child);child.stdout?.on('data',b=>log+=b);child.stderr?.on('data',b=>log+=b);return child;}
(async()=>{
 const mcPort=await listen(server),mqttPort=await port(),httpPort=await port();
 fs.writeFileSync(path.join(root,'mqtt.conf'),`listener ${mqttPort} 127.0.0.1\nallow_anonymous true\npersistence false\n`);
 launch('C:/mosquitto/mosquitto.exe',['-c',path.join(root,'mqtt.conf')]);await sleep(400);
 client=mqtt.connect('mqtt://127.0.0.1:'+mqttPort,{reconnectPeriod:0});await once(client,'connect');client.on('message',(t,b)=>results.push({topic:t,...JSON.parse(b)}));await new Promise((r,j)=>client.subscribe('ontrack/v1/equip/S1-PLC1/status',{qos:1},e=>e?j(e):r()));
 const all=JSON.parse(fs.readFileSync(path.join(__dirname,'ontrack-das-integrated.json')));
 const plcRead=all.find(n=>n.type==='Ind MC Read'&&n.name.includes('D3000'));
 const tab=all.find(n=>n.id===plcRead.z);tab.disabled=false;tab.env.find(n=>n.name==='DAS_PLC_WRITE_ENABLED').value='true';
 tab.env.find(n=>n.name==='DAS_MQTT_PORT').value=String(mqttPort);
 const keep=new Set(all.filter(n=>n.id.startsWith('plc-demo-')||n===tab||n.type==='mqtt-broker'||(n.type==='json'&&n.action==='str')||n.type==='mqtt out'||n.type==='Ind MC Protocol Connection'||n.name?.startsWith('PLC ')).map(n=>n.id));
 const flow=all.filter(n=>keep.has(n.id)&&n.type!=='catch');
 // Hardware conversion uses the original Function, JSON and MQTT nodes unchanged.
 const ids=new Set(flow.map(n=>n.id));for(const n of flow)if(n.wires)n.wires=n.wires.map(w=>w.filter(id=>ids.has(id)));
 const config=flow.find(n=>n.type==='Ind MC Protocol Connection');config.host='127.0.0.1';config.port=String(mcPort);
 const debug=flow.find(n=>n.id==='plc-demo-debug');debug.console=true;
 const user=path.join(root,'node-red');fs.mkdirSync(user);fs.mkdirSync(path.join(user,'node_modules'));
 fs.symlinkSync(path.join(hw,'node-red-tienho-mcprotocol'),path.join(user,'node_modules/node-red-tienho-mcprotocol'),'junction');
 fs.writeFileSync(path.join(user,'package.json'),JSON.stringify({name:'plc-manual-isolated-test',private:true,dependencies:{'node-red-tienho-mcprotocol':'2.0.0'}}));
 const file=path.join(user,'flows.json');fs.writeFileSync(file,JSON.stringify(flow));
 const settings=path.join(user,'settings.js');fs.writeFileSync(settings,`module.exports={uiHost:'127.0.0.1',uiPort:${httpPort},functionExternalModules:true,externalModules:{modules:{allowInstall:false}},contextStorage:{default:{module:'memory'},file:{module:'localfilesystem',config:{flushInterval:1}}}};`);
 launch(process.execPath,[path.join(deps,'node-red/red.js'),'--userDir',user,'--settings',settings,file]);
 await wait(()=>results.some(r=>r.state==='RUN'),'native PLC read to MQTT');assert.equal(writes.length,0);
 async function click(action){const before=log.length;const res=await fetch(`http://127.0.0.1:${httpPort}/inject/plc-demo-${action}`,{method:'POST'});assert.equal(res.status,200);return before;}
 for(const [action,value,alarm] of [['STOP',0,0],['IDLE',1,0],['RUN',2,0],['FAULT',3,1]]){
  const r=results.length,at=await click(action);await wait(()=>log.slice(at).includes('VERIFIED'),action+' readback');
  assert.deepEqual(words,[value,alarm,40000]);await wait(()=>results.slice(r).some(v=>v.state===action),action+' MQTT');
  if(action==='FAULT')assert.equal(results.at(-1).alarm_code,'1');
  console.log(`PASS ${action}: D3000=${value}, D3001=${alarm}, MQTT=${action}`);
 }
 let at=await click('RESTORE');await wait(()=>log.slice(at).includes('original restored'),'restore');assert.deepEqual(words,[2,0,40000]);
 const before=writes.length;at=await click('RESTORE');await wait(()=>log.slice(at).includes('no saved original'),'second restore');assert.equal(writes.length,before);
 deny=true;at=await click('FAULT');await wait(()=>log.slice(at).includes('FAILED'),'write rejection');assert.deepEqual(words,[2,0,40000]);
 const r=results.length;await wait(()=>results.length>r&&results.at(-1).state==='RUN','reading after write failure');
 at=await click('RESTORE');await wait(()=>log.slice(at).includes('original restored'),'restore after failed write');
 assert.equal(writes.length,7);assert.ok(writes.every(w=>w.address===3000&&w.count===2));
 console.log('PASS restore, cleared backup, write rejection, preserved backup, continued reads, unchanged D3002, automatic writes=0');
 fs.writeFileSync(path.join(__dirname,'verification-plc-manual.json'),JSON.stringify({result:'PASS',hardware:'localhost MC 3E mock only; no real PLC writes',automaticWrites:0,manualWrites:writes,checks:['STOP/IDLE/RUN/FAULT 2-word write/readback/MQTT','restore initial words','second restore rejected','failed write retains backup','read collection continues','D200/D3002 not written']},null,2)+'\n');
})().catch(e=>{console.error(e.stack);process.exitCode=1;}).finally(async()=>{
 fs.writeFileSync(path.join(root,'node-red.log'),log);console.log('Log: '+path.join(root,'node-red.log'));
 if(client)client.end(true);for(const c of children.reverse()){if(c.exitCode===null){const ended=once(c,'exit');c.kill();await ended;}}
 for(const socket of sockets)socket.destroy();await new Promise(r=>server.close(r));
});
