// Offline server contract sanity check. No emulator or live model is used.
import assert from 'node:assert/strict';
import { Readable } from 'node:stream';
import { tryNativeProviderFixture } from './native-provider.mjs';

const url = '/native-provider/contract/gemini/v1beta/models/ci-gemini:streamGenerateContent?alt=sse';
const headers = { 'x-goog-api-key': 'synthetic-not-a-credential-gemini', 'content-type': 'application/json' };
const body = { generationConfig: { maxOutputTokens: 4096 }, contents: [{ parts: [{ text: 'synthetic wire contract' }], role: 'user' }] };
async function send(h, b) {
  const req = Readable.from([Buffer.from(JSON.stringify(b))]);
  Object.assign(req, { url, method: 'POST', headers: h });
  const res = { code: 0, body: '', writeHead(c) { this.code = c; return this; }, end(x) { this.body = x; return this; } };
  assert.equal(await tryNativeProviderFixture(req, res), true);
  return res;
}
const ok = await send(headers, body);
assert.equal(ok.code, 200);
assert.match(ok.body, /wire ok/);
assert.match(ok.body, /STOP/);
assert.equal((await send({ ...headers, authorization: 'Bearer other-fixture' }, body)).code, 403);
assert.equal((await send(headers, { ...body, safetySettings: [] })).code, 400);
assert.equal((await send(headers, { ...body, contents: [{ role: 'assistant', parts: [{ text: 'wrong' }] }] })).code, 400);
assert.equal((await send(headers, { ...body, generationConfig: { maxOutputTokens: 1 } })).code, 400);
console.log('PASS 5/5 offline Gemini server-fixture scenarios, no network.');
