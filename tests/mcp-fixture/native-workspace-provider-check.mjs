// Offline handler self-check only. No network server or credential is opened.
import assert from 'node:assert/strict';
import {tryNativeProviderFixture} from './native-provider.mjs';
const endpoint='/native-provider/v1/chat/completions';
const auth='Bearer android-native-provider-fixture-key-not-a-credential';
const model='android-https-fixture';
const selection='  {"value":1}\n', followup='Workspace ordinary follow-up';
const prior=[{role:'user',content:'Workspace ordinary prior question'},{role:'assistant',content:'Workspace ordinary prior answer'}];
const msg=content=>({role:'user',content});
async function send(messages,override={}){
 const payload=Buffer.from(JSON.stringify({model,messages,stream:true}));
 const req={url:endpoint,method:'POST',headers:{authorization:auth,'content-type':'application/json',...override},
  async *[Symbol.asyncIterator](){yield payload;}};
 const capture={status:null,body:''};
 const res={writeHead(code){capture.status=code;return this},write(chunk){capture.body+=chunk},end(chunk=''){capture.body+=chunk}};
 assert.equal(await tryNativeProviderFixture(req,res),true);return capture;
}
async function stats(){
 const result={status:null,body:''};
 assert.equal(await tryNativeProviderFixture({method:'GET',url:'/native-provider/stats'},{
  writeHead(status){result.status=status;return this},end(chunk){result.body+=chunk}
 }),true);assert.equal(result.status,200);return JSON.parse(result.body);
}
const baseline=await stats();
let out=await send([msg(selection)]);
assert.equal(out.status,200);
assert.ok(out.body.includes(JSON.stringify({choices:[{index:0,delta:{content:'{"value":2}\n'}}]})));
assert.ok(out.body.endsWith('data: [DONE]\n\n'));
assert.equal((await send([...prior,msg(selection)])).status,400);
assert.equal((await send([msg(selection)],{authorization:'Bearer fixture-rejected'})).status,403);
assert.equal((await send([msg(selection)],{cookie:'synthetic'})).status,400);
assert.equal((await send([...prior,msg(selection),msg(followup)])).status,400);
assert.equal((await send([msg(followup)])).status,400);
out=await send([...prior,msg(followup)]);
assert.equal(out.status,200);
assert.ok(out.body.includes('Verified native TLS: Workspace ordinary follow-up'));
assert.equal((await send([msg('Native HTTPS initial authenticated reply')])).status,200);
const after=await stats();
assert.equal(after.workspaceCalls,baseline.workspaceCalls+1);
assert.equal(after.workspaceFollowups,baseline.workspaceFollowups+1);
assert.equal(after.calls,baseline.calls+1);
assert.equal(after.unexpected,baseline.unexpected+5);
console.log('PASS 8 offline workspace fixture cases; strict omitted history, local consent request shape, later history, auth/cookie rejection and existing ordinary reply preserved.');
