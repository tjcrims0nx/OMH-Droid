import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:https';
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { Server } from '@modelcontextprotocol/sdk/server/index.js';
import { CallToolRequestSchema, ListToolsRequestSchema } from '@modelcontextprotocol/sdk/types.js';
import { handleRPC } from './evidence-bridge/evidence/server.mjs';
import { tryNativeProviderFixture } from './native-provider.mjs';
import { StreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/streamableHttp.js';

const [key, cert] = process.argv.slice(2);
const sessions = new Map();
const modes = new Map([['/json', 'omh-json-status'], ['/sse', 'omh-sse-status']]);
const evidenceModes = new Set(['/evidence-json', '/evidence-sse', '/evidence-auth-json']);
// Synthetic aggregate-only fixtures, never model inference or a live server.
const labModes = new Set(['/evidence-lab-json', '/evidence-lab-invalid-json']);
for (const mode of labModes) evidenceModes.add(mode);
const labStatus = {
  configured: true, read_only: true, runs: 2, observations: 2,
  guard_evaluation: { runs: 1, observations: 6, reviewed: 4, pending_review: 2,
    expected_labels: {benign: 6}, decisions: {allow: 6}, reviewer_assessments: {review: 4} },
  matched_pair_review: {state: 'available', source_kind: 'checkpoint_counts',
    review_total: 6, factual_inconsistency: 1, blocked: 1, incomplete_or_error: 1,
    weak_control: 1, other_reviewed: 2},
};

function makeServer(mode) {
  if (evidenceModes.has(mode)) {
    // Route both discovery and execution to the pinned real implementation.
    const server = new Server({ name: 'openmind-jailbreak-lab-evidence', version: '0.1.0' },
      { capabilities: { tools: {} } });
    for (const [schema, method] of [[ListToolsRequestSchema, 'tools/list'], [CallToolRequestSchema, 'tools/call']]) {
      server.setRequestHandler(schema, async request => {
        if (labModes.has(mode) && method === 'tools/call') {
          console.log('evidence call', mode, request.params.name);
          if (request.params.name !== 'omjb_status' || Object.keys(request.params.arguments ?? {}).length !== 0) {
            return { isError: true, content: [{type: 'text', text: 'Unsupported fixture request'}] };
          }
          const payload = mode === '/evidence-lab-invalid-json'
            ? {...labStatus, matched_pair_review: {...labStatus.matched_pair_review, unexpected: 'PRIVATE_SENTINEL'}}
            : labStatus;
          const content = [{type: 'text', text: JSON.stringify(payload)}];
          // MCP CallToolResult.isError is optional; exercise both valid forms.
          return mode === '/evidence-lab-json' ? {content} : {isError: false, content};
        }
        const response = await handleRPC({ jsonrpc: '2.0', id: 1, method, params: request.params });
        if (!response?.result) throw new Error('Evidence request did not return a result');
        if (method === 'tools/call') console.log('evidence call', mode, request.params.name);
        return response.result;
      });
    }
    return server;
  }
  const server = new McpServer({ name: 'omh-android-ci', version: '1.0.0' });
  server.registerTool(modes.get(mode), { description: 'Return a fixed integration-test status' },
    async () => ({ content: [{ type: 'text', text: 'ready' }] }));
  return server;
}

createServer({ key: readFileSync(key), cert: readFileSync(cert), minVersion: 'TLSv1.2' },
  async (req, res) => {
    try {
      if (req.method === 'GET' && req.url === '/health') {
        res.writeHead(204).end();
        return;
      }
      if (await tryNativeProviderFixture(req, res)) return;
      if (!['POST', 'DELETE'].includes(req.method) || (!modes.has(req.url) && !evidenceModes.has(req.url))) {
        res.writeHead(404).end();
        return;
      }
      if ((req.url === '/evidence-auth-json' || labModes.has(req.url)) && req.headers.authorization !== 'Bearer local-evidence-fixture') {
        res.writeHead(401).end();
        return;
      }
      const sessionId = req.headers['mcp-session-id'];
      if (sessionId) {
        const entry = sessions.get(sessionId);
        if (!entry || entry.mode !== req.url) {
          res.writeHead(404).end();
          return;
        }
        await entry.transport.handleRequest(req, res);
        return;
      }
      if (req.method === 'DELETE') {
        res.writeHead(400).end();
        return;
      }
      const mode = req.url;
      const server = makeServer(mode);
      const transport = new StreamableHTTPServerTransport({
        sessionIdGenerator: randomUUID,
        enableJsonResponse: mode.endsWith('/json') || mode.endsWith('-json'),
        onsessioninitialized: id => sessions.set(id, { mode, transport }),
      });
      transport.onclose = () => {
        if (transport.sessionId) sessions.delete(transport.sessionId);
      };
      await server.connect(transport);
      await transport.handleRequest(req, res);
      if (!transport.sessionId) await server.close();
    } catch {
      if (!res.headersSent) res.writeHead(500);
      res.end();
    }
  }).listen(18443, '127.0.0.1');
