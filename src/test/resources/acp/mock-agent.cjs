#!/usr/bin/env node
/*
 * 方向 B 的 mock ACP Agent（测试资源；被 AcpProcessLifecycleTest 拉起，不进构建产物）。
 *
 * 行为由命令行参数切换（默认正常）：
 *   --mode=normal        正常握手 + session/new + session/prompt（回文本增量 + 工具事件 + end_turn）
 *   --mode=exit-now      启动后立即退出（验证 PROCESS_EXITED）
 *   --mode=bad-output    握手阶段输出非法帧（验证 INVALID_OUTPUT）
 *   --mode=no-handshake  永不回复 initialize（验证 CONNECT_TIMEOUT）
 *
 * 协议：换行分帧 JSON-RPC 2.0（一行一条，stdout 只写协议帧，日志走 stderr）。
 */
const mode = (process.argv.find((a) => a.startsWith('--mode=')) || '--mode=normal').split('=')[1];

function send(obj) {
  process.stdout.write(JSON.stringify(obj) + '\n');
}

function log(msg) {
  process.stderr.write('[mock-agent] ' + msg + '\n');
}

if (mode === 'exit-now') {
  log('exit-now: 立即退出');
  process.exit(3);
}

let buffer = '';
process.stdin.setEncoding('utf8');
process.stdin.on('data', (chunk) => {
  buffer += chunk;
  let idx;
  while ((idx = buffer.indexOf('\n')) >= 0) {
    const line = buffer.slice(0, idx).trim();
    buffer = buffer.slice(idx + 1);
    if (line) handle(line);
  }
});

function handle(line) {
  if (mode === 'bad-output') {
    // 连发 5 条非法帧：读循环「连续非法帧 > 3」才判 INVALID_OUTPUT（只发 1 条会被当成偶发噪声、
    // 走到握手超时 → 误判成 CONNECT_TIMEOUT）
    for (let i = 0; i < 5; i++) {
      process.stdout.write('这不是 JSON 帧 ' + i + '\n');
    }
    return;
  }
  let msg;
  try {
    msg = JSON.parse(line);
  } catch (e) {
    return;
  }
  if (msg.method === 'initialize') {
    if (mode === 'no-handshake') {
      log('no-handshake: 不回复 initialize');
      return;
    }
    send({
      jsonrpc: '2.0', id: msg.id,
      result: { protocolVersion: 1, agentCapabilities: {}, agentInfo: { name: 'mock-agent', version: '1.0' } },
    });
    return;
  }
  if (msg.method === 'session/new') {
    send({ jsonrpc: '2.0', id: msg.id, result: { sessionId: 'mock-sess-1' } });
    return;
  }
  if (msg.method === 'session/prompt') {
    const sid = (msg.params && msg.params.sessionId) || 'mock-sess-1';
    send({
      jsonrpc: '2.0', method: 'session/update',
      params: { sessionId: sid, update: { sessionUpdate: 'agent_message_chunk', content: { type: 'text', text: 'hello from mock' } } },
    });
    send({
      jsonrpc: '2.0', method: 'session/update',
      params: { sessionId: sid, update: { sessionUpdate: 'tool_call', toolCallId: 't1', title: 'demo', status: 'in_progress' } },
    });
    send({ jsonrpc: '2.0', id: msg.id, result: { stopReason: 'end_turn' } });
    return;
  }
  if (msg.method === 'session/cancel') {
    log('收到 session/cancel');
  }
}
