// Bound only by the CI TLS server on loopback; never used by the production app.
const counts = { calls: 0, redirect: 0, unexpected: 0, unauthorized: 0 };
const authorized = 'Bearer android-native-provider-fixture-key-not-a-credential';
const endpoint = '/native-provider/v1/chat/completions';
const redirect = '/native-provider/redirect/chat/completions';
const redirected = '/native-provider/redirected/chat/completions';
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
  if (req.method === 'POST' && req.url === endpoint &&
      req.headers.authorization === 'Bearer android-native-provider-rejected-fixture-key') {
    counts.unauthorized++;
    json(res, 401, { error: 'invalid fixture credential' });
    return true;
  }
  if (req.method !== 'POST' || ![endpoint, redirect].includes(req.url) || req.headers.authorization !== authorized) {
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
  if (body?.model !== model || body?.stream !== true
      || !Array.isArray(body.messages) || body.messages.at(-1)?.role !== 'user'
      || !String(req.headers['content-type']).startsWith('application/json')
      || req.headers['x-api-key'] || req.headers['x-omh-csrf'] || req.headers.origin) {
    counts.unexpected++;
    json(res, 400, { error: 'invalid provider contract' });
    return true;
  }
  if (req.url === redirect) {
    counts.redirect++;
    res.writeHead(307, { location: redirected }).end();
    return true;
  }
  const value = body.messages.at(-1).content;
  if (value !== 'Native HTTPS initial authenticated reply' && value !== 'Native HTTPS after launch') {
    counts.unexpected++;
    json(res, 400, { error: 'unknown provider test message' });
    return true;
  }
  counts.calls++;
  res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store' });
  res.write('data: ' + JSON.stringify({ choices: [{ index: 0, delta: { content: 'Verified native TLS: ' } }] }) + '\n\n');
  res.write('data: ' + JSON.stringify({ choices: [{ index: 0, delta: { content: value } }] }) + '\n\n');
  res.end('data: [DONE]\n\n');
  return true;
}
