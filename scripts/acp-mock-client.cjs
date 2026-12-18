#!/usr/bin/env node
/*
 * 桥进程（`--acp-stdio`）的最小模拟 ACP client + 驱动脚本。
 *
 * 做三件事：
 *   1. 拉起 scripts/acp-mock-backend.cjs（模拟桌面端后端的 5 个桥端点）
 *   2. 拉起 `java -jar <target 里的 jar> --acp-stdio --port=18099`
 *   3. 走 initialize → session/new → session/prompt（收 SSE 翻译出的 session/update）→ 断言 → 退出
 *
 * 运行：先 `mvn -DskipFrontend=true -DskipTests package`，再 `node scripts/acp-mock-client.cjs`
 * 退出码：0 = 全链路成功；1 = 失败（并打印已收到的帧）
 */
const { spawn } = require('child_process');
const fs = require('fs');
const path = require('path');

const ROOT = path.join(__dirname, '..');
const TARGET = path.join(ROOT, 'target');
const MOCK_PORT = 18099;

function findJar() {
  const files = fs.readdirSync(TARGET).filter((f) => f.endsWith('.jar') && !f.endsWith('.original'));
  if (!files.length) {
    console.error('找不到可执行 jar，请先执行：mvn -DskipFrontend=true -DskipTests package');
    process.exit(1);
  }
  files.sort((a, b) => fs.statSync(path.join(TARGET, b)).mtimeMs - fs.statSync(path.join(TARGET, a)).mtimeMs);
  return path.join(TARGET, files[0]);
}

const frames = [];      // 桥进程写回 stdout 的报文（已解析）
let rawOut = '';
let phase = 0;          // 0=等 initialize 结果 1=等 session/new 结果 2=等 prompt 结果 3=完成
let failed = false;

const backend = spawn(process.execPath, [path.join(__dirname, 'acp-mock-backend.cjs')], {
  env: { ...process.env, ACP_MOCK_PORT: String(MOCK_PORT) },
  stdio: ['ignore', 'pipe', 'pipe'],
});
backend.stdout.on('data', (d) => process.stdout.write('[backend] ' + d));

const jarPath = findJar();
console.log('[client] jar =', jarPath);

const bridge = spawn('java', ['-jar', jarPath, '--acp-stdio', '--port=' + MOCK_PORT], {
  cwd: ROOT,
  stdio: ['pipe', 'pipe', 'pipe'],
});
bridge.stderr.on('data', (d) => process.stdout.write('[bridge:err] ' + d));

function send(obj) {
  bridge.stdin.write(JSON.stringify(obj) + '\n');
}

bridge.stdout.on('data', (chunk) => {
  const text = chunk.toString('utf8');
  rawOut += text;
  process.stdout.write('[bridge:out] ' + text);
  let idx;
  while ((idx = rawOut.indexOf('\n')) >= 0) {
    const line = rawOut.slice(0, idx).trim();
    rawOut = rawOut.slice(idx + 1);
    if (!line) continue;
    try {
      onFrame(JSON.parse(line));
    } catch (e) {
      console.error('[client] 非法帧（不是 JSON）：', line);
      failed = true;
    }
  }
});

function onFrame(msg) {
  frames.push(msg);
  if (msg.id === 1 && phase === 0) {
    phase = 1;
    if (msg.error) { failed = true; return; }
    send({ jsonrpc: '2.0', id: 2, method: 'session/new', params: { cwd: ROOT, mcpServers: [] } });
  } else if (msg.id === 2 && phase === 1) {
    phase = 2;
    if (msg.error || !msg.result || !msg.result.sessionId) { failed = true; return; }
    send({
      jsonrpc: '2.0', id: 3, method: 'session/prompt',
      params: { sessionId: msg.result.sessionId, prompt: [{ type: 'text', text: '你好' }] },
    });
  } else if (msg.id === 3 && phase === 2) {
    phase = 3;
    if (msg.error) { failed = true; }
    finish();
  }
}

function finish() {
  const updates = frames.filter((f) => f.method === 'session/update');
  const textOk = updates.some((u) => JSON.stringify(u).includes('session_update') || JSON.stringify(u).includes('agent_message_chunk'));
  const toolOk = updates.some((u) => JSON.stringify(u).includes('tool_call'));
  const doneOk = frames.some((f) => f.id === 3 && f.result && f.result.stopReason === 'end_turn');
  console.log('\n===== 断言 =====');
  console.log('收到 session/update 条数 =', updates.length);
  console.log('文本增量（agent_message_chunk）:', textOk ? 'OK' : 'MISSING');
  console.log('工具事件（tool_call / tool_call_update）:', toolOk ? 'OK' : 'MISSING');
  console.log('prompt 响应 stopReason=end_turn:', doneOk ? 'OK' : 'MISSING');
  const ok = !failed && textOk && toolOk && doneOk;
  console.log('结果:', ok ? '通过' : '失败');
  try { bridge.kill(); } catch (e) { /* ignore */ }
  try { backend.kill(); } catch (e) { /* ignore */ }
  setTimeout(() => process.exit(ok ? 0 : 1), 300);
}

// 进程启动后握手 + initialize
setTimeout(() => {
  console.log('[client] 发送 initialize');
  send({
    jsonrpc: '2.0', id: 1, method: 'initialize',
    params: { protocolVersion: 1, clientCapabilities: {}, clientInfo: { name: 'mock-client', version: '1.0' } },
  });
}, 2500);

setTimeout(() => {
  if (phase < 3) {
    console.error('\n[client] 超时：phase=' + phase + '（已收帧 ' + frames.length + ' 条）');
    try { bridge.kill(); } catch (e) { /* ignore */ }
    try { backend.kill(); } catch (e) { /* ignore */ }
    process.exit(1);
  }
}, 30000);
