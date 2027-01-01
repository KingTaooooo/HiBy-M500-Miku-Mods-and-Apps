#!/usr/bin/env node
// 自测客户端：以 stdio 拉起 server.mjs，列工具、逐个调用，打印真实返回。
// 用法：node selftest.mjs [工具名...]   不带参数则跑默认一组（不含会占用前台的自检 run=true）。

import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { StdioClientTransport } from '@modelcontextprotocol/sdk/client/stdio.js';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));

const calls = process.argv.length > 2
  ? process.argv.slice(2).map(n => ({ name: n, args: {} }))
  : [
      { name: 'm500_status', args: {} },
      { name: 'm500_modules', args: {} },
      { name: 'm500_getprop', args: {} },
      { name: 'm500_selfcheck', args: { run: false } },
      { name: 'm500_contract', args: {} },
      { name: 'm500_logcat', args: { lines: 80, grep: 'BatteryService' } },
    ];

const transport = new StdioClientTransport({
  command: process.execPath,
  args: [path.join(here, 'server.mjs')],
  env: { ...process.env },
});
const client = new Client({ name: 'selftest', version: '0.1.0' });
await client.connect(transport);

const listed = await client.listTools();
console.log(`已连接，工具 ${listed.tools.length} 个：`);
for (const t of listed.tools) {
  console.log(`- ${t.name}：${(t.description || '').split('\n')[0].slice(0, 80)}（参数 ${Object.keys(t.inputSchema?.properties || {}).join(',') || '无'}）`);
}
console.log('');

let ok = 0;
let bad = 0;
for (const c of calls) {
  const t0 = Date.now();
  try {
    const res = await client.callTool({ name: c.name, arguments: c.args });
    const body = (res.content || []).map(p => p.text ?? '').join('\n');
    const ms = Date.now() - t0;
    console.log(`=== ${c.name}（${ms} ms，${body.length} 字符）===`);
    console.log(body.slice(0, 700) + (body.length > 700 ? '\n…（截断）' : ''));
    console.log('');
    ok++;
  } catch (err) {
    console.log(`=== ${c.name} FAILED ===`);
    console.log(String(err?.message || err));
    console.log('');
    bad++;
  }
}

await client.close();
console.log(`结果：成功 ${ok} / 失败 ${bad}`);
process.exit(bad ? 1 : 0);
