import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:https';
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { StreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/streamableHttp.js';

const [key, cert] = process.argv.slice(2);
const sessions = new Map();
const modes = new Map([['/json', 'omh-json-status'], ['/sse', 'omh-sse-status']]);

createServer({ key: readFileSync(key), cert: readFileSync(cert), minVersion: 'TLSv1.2' },
  async (req, res) => {
    try {
      if (req.method === 'GET' && req.url === '/health') {
        res.writeHead(204).end();
        return;
      }
      if (req.method !== 'POST' || !modes.has(req.url)) {
        res.writeHead(404).end();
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
      const mode = req.url;
      const server = new McpServer({ name: 'omh-android-ci', version: '1.0.0' });
      server.registerTool(modes.get(mode), {
        description: 'Return a fixed integration-test status',
      }, async () => ({ content: [{ type: 'text', text: 'ready' }] }));
      const transport = new StreamableHTTPServerTransport({
        sessionIdGenerator: randomUUID,
        enableJsonResponse: mode === '/json',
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
