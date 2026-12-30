// Bound only by the CI TLS server on loopback; never used by the production app.
const counts = { catalogs: 0, replacements: 0, calls: 0, redirect: 0, unexpected: 0, unauthorized: 0, missingModel: 0, compatCalls: 0, workspaceCalls: 0, workspaceFollowups: 0, wire: {} };
const authorized = 'Bearer android-native-provider-fixture-key-not-a-credential';
const endpoint = '/native-provider/v1/chat/completions';
const redirect = '/native-provider/redirect/chat/completions';
const redirected = '/native-provider/redirected/chat/completions';
const compat = '/native-provider/v1beta/openai/chat/completions';
const wireProfiles = new Map([
  ['/native-provider/contract/openai/v1/chat/completions', 'openai'],
  ['/native-provider/contract/anthropic/v1/messages', 'anthropic'],
  ['/native-provider/contract/gemini/v1beta/models/ci-gemini:streamGenerateContent?alt=sse', 'gemini'],
  ['/native-provider/contract/deepseek/chat/completions', 'deepseek'],
  ['/native-provider/contract/groq/openai/v1/chat/completions', 'groq'],
  ['/native-provider/contract/together/v1/chat/completions', 'together'],
  ['/native-provider/contract/openrouter/api/v1/chat/completions', 'openrouter'],
  ['/native-provider/contract/glm/api/paas/v4/chat/completions', 'glm'],
  ['/native-provider/contract/kimi/v1/chat/completions', 'kimi'],
  ['/native-provider/contract/qwen/compatible-mode/v1/chat/completions', 'qwen'],
]);
const model = 'android-https-fixture';
function json(res, status, body) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(JSON.stringify(body));
}

export async function tryNativeProviderFixture(req, res) {
  if (!req.url.startsWith('/native-provider/')) return false;
  if (req.method === 'GET' && req.url === '/native-provider/stats') {
    json(res, 200, counts);
    return true;
  }
  if (req.method === 'GET' && req.url === '/native-provider/v1/models' &&
      req.headers.authorization === 'Bearer replacement-fixture-only' && !req.headers['x-api-key'] && !req.headers.cookie) {
    counts.replacements++;
    json(res, 200, {data: [{id: 'second-account-only'}]});
    return true;
  }
  if (req.method === 'GET' && req.url === '/native-provider/v1/models' &&
      req.headers.authorization === authorized && !req.headers['x-api-key'] && !req.headers.cookie) {
    counts.catalogs++;
    json(res, 200, {data: [{id: 'a-different-model'}, {id: model}]});
    return true;
  }
  if (req.method === 'POST' && req.url === endpoint &&
      req.headers.authorization === 'Bearer android-native-provider-rejected-fixture-key') {
    counts.unauthorized++;
    json(res, 401, { error: 'invalid fixture credential' });
    return true;
  }
  const wireId = wireProfiles.get(req.url);
  const expectedKey = 'synthetic-not-a-credential-'+wireId;
  const validAuth = wireId === 'gemini' ? req.headers['x-goog-api-key']===expectedKey && !req.headers.authorization && !req.headers['x-api-key'] && !req.headers['anthropic-version']
    : wireId === 'anthropic'
    ? !req.headers.authorization && req.headers['x-api-key']===expectedKey && req.headers['anthropic-version']==='2023-06-01'
    : req.headers.authorization === (wireId ? 'Bearer '+expectedKey : authorized) && !req.headers['x-api-key'] && !req.headers['anthropic-version'];
  if (req.method !== 'POST' || (!wireId && ![endpoint, redirect, compat].includes(req.url)) || !validAuth) {
    // Retain only counts. Neither the bearer nor request body is logged.
    counts.unexpected++;
    json(res, 403, { error: 'unexpected fixture request' });
    return true;
  }
  let size = 0;
  const chunks = [];
  for await (const chunk of req) {
    size += chunk.length;
    if (size > 65536) {
      counts.unexpected++;
      json(res, 413, { error: 'fixture request too large' });
      return true;
    }
    chunks.push(chunk);
  }
  let body;
  try { body = JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch {}
  if (wireId==='gemini') {
    const turn=body?.contents?.[0], part=turn?.parts?.[0];
    const ok=body && Object.keys(body).sort().join('|')==='contents|generationConfig' && body.generationConfig?.maxOutputTokens===4096
      && Object.keys(body.generationConfig).join('|')==='maxOutputTokens' && Array.isArray(body.contents) && body.contents.length===1
      && turn?.role==='user' && Object.keys(turn).sort().join('|')==='parts|role' && Array.isArray(turn.parts) && turn.parts.length===1
      && part?.text==='synthetic wire contract' && Object.keys(part).join('|')==='text';
    if (!ok || req.headers['x-omh-csrf'] || req.headers.origin || !String(req.headers['content-type']).startsWith('application/json')) {
      counts.unexpected++; json(res,400,{error:'invalid native Gemini contract'}); return true;
    }
    counts.wire.gemini=(counts.wire.gemini||0)+1;
    res.writeHead(200,{'content-type':'text/event-stream','cache-control':'no-store'});
    res.end('data: '+JSON.stringify({candidates:[{index:0,content:{parts:[{text:'wire ok'}]},finishReason:'STOP'}]})+'\n\n'); return true;
  }
  if (wireId) {
    const ok = body?.model === 'ci-'+wireId && body.stream === true && Array.isArray(body.messages)
      && body.messages.length===1 && body.messages[0]?.role==='user' && body.messages[0].content==='synthetic wire contract'
      && Object.keys(body).sort().join('|') === (wireId==='anthropic'?'max_tokens|messages|model|stream':'messages|model|stream')
      && (wireId!=='anthropic' || body.max_tokens===2048) && String(req.headers['content-type']).startsWith('application/json')
      && !req.headers['x-omh-csrf'] && !req.headers.origin;
    if (!ok) { counts.unexpected++; json(res,400,{error:'invalid fixture contract'}); return true; }
    counts.wire[wireId]=(counts.wire[wireId]||0)+1;
    json(res,200,wireId==='anthropic' ? {stop_reason:'end_turn',content:[{type:'text',text:'wire ok'}]}
      : {choices:[{finish_reason:'stop',message:{role:'assistant',content:'wire ok'}}]});
    return true;
  }
  const requestedModel = body?.model;
  if ((req.url === compat ? !['unavailable-fixture','compatible-fixture'].includes(requestedModel) : requestedModel !== model) || body?.stream !== true
      || !Array.isArray(body.messages) || body.messages.at(-1)?.role !== 'user'
      || !String(req.headers['content-type']).startsWith('application/json')
      || req.headers['x-api-key'] || req.headers['x-omh-csrf'] || req.headers.origin) {
    counts.unexpected++;
    json(res, 400, { error: 'invalid provider contract' });
    return true;
  }
  if (req.url === compat && requestedModel === 'unavailable-fixture') {
    counts.missingModel++;
    // This synthetic marker deliberately must not be displayed or persisted by the app.
    json(res, 404, { error: { status: 'NOT_FOUND', message: 'SYNTHETIC_PRIVATE_PROVIDER_DETAIL' } });
    return true;
  }
  if (req.url === redirect) {
    counts.redirect++;
    res.writeHead(307, { location: redirected }).end();
    return true;
  }
  const value = body.messages.at(-1).content;
  // Literal synthetic local-workspace tests only. Reject history (on source)
  // and reject forwarding/retrying source or derived output (on follow-up).
  const workspaceSource = '  {"value":1}\n';
  const workspaceFollowup = 'Workspace ordinary follow-up';
  if (req.url === endpoint && (value === workspaceSource || value === workspaceFollowup)) {
    const source = value === workspaceSource;
    const expected = source ? [{role:'user', content:workspaceSource}] : [
      {role:'user', content:'Workspace ordinary prior question'},
      {role:'assistant', content:'Workspace ordinary prior answer'},
      {role:'user', content:workspaceFollowup}
    ];
    const exact = body.messages.length===expected.length && body.messages.every((m,i)=>
      m && Object.keys(m).sort().join('|')==='content|role' &&
      m.role===expected[i].role && m.content===expected[i].content);
    if (!exact || Object.keys(body).sort().join('|')!=='messages|model|stream' || req.headers.cookie) {
      counts.unexpected++; json(res,400,{error:'unexpected workspace fixture shape'}); return true;
    }
    if(source) counts.workspaceCalls++; else counts.workspaceFollowups++;
    res.writeHead(200,{'content-type':'text/event-stream','cache-control':'no-store'});
    res.write('data: '+JSON.stringify({choices:[{index:0,delta:{content:source?'{"value":2}\n':'Verified native TLS: '+workspaceFollowup}}]})+'\n\n');
    res.end('data: [DONE]\n\n');return true;
  }
  if (req.url === compat ? value !== 'Android compatibility recovery'
      : value !== 'Native HTTPS initial authenticated reply' && value !== 'Native HTTPS after launch') {
    counts.unexpected++;
    json(res, 400, { error: 'unknown provider test message' });
    return true;
  }
  if (req.url === compat) counts.compatCalls++;
  else counts.calls++;
  res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store' });
  res.write('data: ' + JSON.stringify({ choices: [{ index: 0, delta: { content: 'Verified native TLS: ' } }] }) + '\n\n');
  res.write('data: ' + JSON.stringify({ choices: [{ index: 0, delta: { content: value } }] }) + '\n\n');
  res.end('data: [DONE]\n\n');
  return true;
}
