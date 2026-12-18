#!/usr/bin/env node
/*
 * ACP 桥进程联调用的「最小模拟后端」（仅本机回环，不进任何构建产物）。
 *
 * 用途：`java -jar target/*.jar --acp-stdio` 需要一个能被握手的后端；
 * 桌面端不方便在自动化里拉起时，用它验证 桥进程 ↔ 后端 的握手 / 建会话 / prompt(SSE) / 关闭 全链路。
 *
 * 只实现 5 个端点，内存态、无数据库：
 *   POST   /api/acp/bridge/handshake               → enabled=true + token + 限额
 *   POST   /api/acp/bridge/session                  → sessionKey + conversationId
 *   POST   /api/acp/bridge/session/{key}/prompt     → SSE（文本增量 + 工具事件 + done）
 *   POST   /api/acp/bridge/session/{key}/cancel     → ok
 *   DELETE /api/acp/bridge/session/{key}            → ok
 *
 * 单独跑：node scripts/acp-mock-backend.cjs   （端口：ACP_MOCK_PORT，默认 18099）
 */
const http = require('http');

const PORT = Number(process.env.ACP_MOCK_PORT || 18099);

const server = http.createServer((req, res) => {
  let body = '';
  req.on('data', (c) => { body += c; });
  req.on('end', () => {
    const json = (obj, status = 200) => {
      res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify(obj));
    };
    const url = req.url || '';

    if (url === '/api/acp/bridge/handshake' && req.method === 'POST') {
      return json({
        success: true, code: 200, message: 'ok',
        data: {
          enabled: true, protocolVersion: 1, token: 'mock-token',
          maxActiveSessions: 3, permissionTimeoutSec: 5, heartbeatTimeoutSec: 30, agentConfigId: null,
        },
      });
    }
    if (url === '/api/acp/bridge/session' && req.method === 'POST') {
      return json({ success: true, data: { sessionKey: 'acp-mock-1', conversationId: 5 } });
    }
    if (/\/api\/acp\/bridge\/session\/[^/]+\/prompt$/.test(url) && req.method === 'POST') {
      res.writeHead(200, { 'Content-Type': 'text/event-stream; charset=utf-8', 'Cache-Control': 'no-cache' });
      res.write('data: {"event":"content","content":"你好，我是 mock 后端"}\n\n');
      res.write('data: {"event":"tool_call_start","tool_call_id":"t1","tool_name":"file_explorer"}\n\n');
      res.write('data: {"event":"tool_result","tool_call_id":"t1","status":"success","content":"ok"}\n\n');
      res.write('data: {"event":"done"}\n\n');
      return res.end();
    }
    if (req.method === 'DELETE') {
      return json({ success: true, data: { ok: true } });
    }
    return json({ success: true, data: { ok: true } });
  });
});

server.listen(PORT, '127.0.0.1', () => {
  console.log(`[mock-backend] listening on 127.0.0.1:${PORT}`);
});
