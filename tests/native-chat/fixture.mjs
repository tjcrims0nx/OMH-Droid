import http from 'node:http';
import https from 'node:https';
import { once } from 'node:events';
import { readFile,writeFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import { join,resolve } from 'node:path';
import { randomBytes } from 'node:crypto';
const dir=process.argv[2], upstreamHost='127.0.0.1';
const { makeCompanion }=await import(pathToFileURL(resolve(process.env.COMPANION_FILE)));
const { startDashboardServer }=await import(pathToFileURL(join(resolve(process.env.HARNESS_DIR),'scripts/omh-dashboard.mjs')));
const tls={key:await readFile(join(dir,'key.pem')),cert:await readFile(join(dir,'cert.pem'))};
const bind=async srv=>{srv.listen(0,upstreamHost);await once(srv,'listening');return srv.address().port;};
let bad=false;
const ck=(value)=>{if(!value){bad=true;throw Error('Local request contract failed');}};
const key='local-wire-test-not-a-real-key',token=randomBytes(32).toString('base64url');
const chunk=(s)=>"data: "+JSON.stringify({choices:[{index:0,delta:{content:s}}]})+"\n\n";
const api=async(req,res,inside)=>{
 try {
  const chunks=[];for await(const c of req)chunks.push(c);
  const body=JSON.parse(Buffer.concat(chunks));const last=body.messages.at(-1).content;
  ck(req.method==='POST'&&body.stream===true&&req.headers['content-type'].startsWith('application/json'));
  if(req.url==='/redirect-target'){bad=true;return res.writeHead(500).end();}
  if(req.url==='/v1/messages'){
   ck(!inside&&req.headers['x-api-key']===key&&!req.headers.authorization);
   if(last==='plain-truncated'){res.writeHead(200,{'content-type':'application/json'}).end(JSON.stringify({stop_reason:'max_tokens',content:[{type:'text',text:'unfinished'}]}));return;}
   res.writeHead(200,{'content-type':'text/event-stream'});res.end([
    {type:'content_block_delta',delta:{type:'thinking_delta',thinking:'not for display'}},
    {type:'content_block_delta',delta:{type:'text_delta',text:'public'}},{type:'message_stop'}
   ].map(o=>'data: '+JSON.stringify(o)+'\n\n').join(''));return;
  }
  ck(req.url==='/v1/chat/completions'&&req.headers.authorization==='Bearer '+key&&!req.headers['x-omh-csrf']&&!req.headers.origin);
  if(last==='redirect'){res.writeHead(307,{location:'/redirect-target'}).end();return;}
  if(last==='plain-truncated'){res.writeHead(200,{'content-type':'application/json'}).end(JSON.stringify({choices:[{finish_reason:'length',message:{content:'unfinished'}}]}));return;}
  if(last==='plain'){res.writeHead(200,{'content-type':'application/json'}).end(JSON.stringify({choices:[{message:{content:'all at once'}}]}));return;}
  res.writeHead(200,{'content-type':'text/event-stream'});
  if(last==='incomplete'){res.end(chunk('unfinished'));return;}
  if(last==='stop'){res.write(chunk('in progress'));const timer=setInterval(()=>res.write(': waiting\n\n'),160);res.on('close',()=>clearInterval(timer));return;}
  if(inside){
   if(last==='read this file\n\nFile: memo.txt\ndocument one'){res.write(chunk('file received'));}
   else {ck(last==='canonical');res.write(chunk('root = Stack([hello])\n'));res.write(chunk('hello = TextContent("Hello", "large-heavy")'));}
  }else {res.write('data: {"choices":[{"index":0,"delta":{"reasoning_content":"do not show"}}]}\n\n');res.write(chunk('a'));res.write(chunk('β'));}
  res.end('data: [DONE]\n\n');
 }catch(e){bad=true;res.destroy();process.stderr.write('local fixture contract failed\n');}
};
const provider=http.createServer((q,s)=>api(q,s,true)),personal=https.createServer(tls,(q,s)=>api(q,s,false));
const p=await bind(provider),pp=await bind(personal);
const {server:dashboard}=await startDashboardServer(join(dir,'state'),{port:0,workspace:dir,chatEnv:{OPENAI_API_KEY:key},chatEndpoints:{openai:'http://127.0.0.1:'+p+'/v1/chat/completions'}});
const companion=makeCompanion({...tls,token,upstreamPort:dashboard.address().port});const cp=await bind(companion);
await writeFile(join(dir,'token'),token,{mode:0o600});
await writeFile(join(dir,'urls'),['https://localhost:'+cp,'https://localhost:'+pp+'/v1'].join('\n')+'\n');
process.on('SIGTERM',()=>process.exit(bad?1:0));
