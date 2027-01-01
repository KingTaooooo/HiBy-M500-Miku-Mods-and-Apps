#!/usr/bin/env node
// M500 MCP 服务端 —— 把海贝 M500（8255798f）的现场状态、自检、模块清单暴露成 MCP 工具。
// 传输：stdio（本地进程集成）。协议：MCP 2025-11-25（@modelcontextprotocol/sdk v1.x）。
// 设计约束：所有设备访问都走 adb 子进程 + 参数数组（不拼 shell 字符串），只读为主；
//           唯一有副作用的工具是 m500_selfcheck（会拉起自检 Activity），需显式传 run=true。

import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js';
import { z } from 'zod';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const execFileAsync = promisify(execFile);

const ADB = process.env.M500_ADB || 'C:\\Users\\KingT\\AppData\\Local\\Android\\Sdk\\platform-tools\\adb.exe';
const SERIAL = process.env.M500_SERIAL || '8255798f';
const SELFTEST_CACHE = '/data/local/tmp/.selfcheck_last.txt';
const SELFTEST_ACTIVITY = 'com.kingtaooooo.m500.selfcheck/.SelfCheckActivity';

/** 跑一条 adb 命令（参数数组，不拼 shell），返回 stdout。超时与失败都抛结构化错误。 */
async function adbRaw(argv, { timeout = 20000 } = {}) {
  try {
    const { stdout } = await execFileAsync(ADB, ['-s', SERIAL, ...argv], { timeout, maxBuffer: 4 * 1024 * 1024, windowsHide: true });
    return stdout;
  } catch (err) {
    const detail = (err.stderr || err.message || '').trim();
    throw new Error(`adb ${argv.join(' ')} 失败：${detail || '未知错误'}${err.killed ? '（超时）' : ''}`);
  }
}

// 普通 shell：整条命令作为单个参数交给设备端 sh
const sh = (cmd, opts) => adbRaw(['shell', cmd], opts);

// root shell：su -c 只吃一个参数，所以自行加一层单引号，内部单引号按 POSIX 规矩转义
const shRoot = (cmd, opts) => {
  const quoted = `'${cmd.replace(/'/g, `'\\''`)}'`;
  return adbRaw(['shell', `su -c ${quoted}`], opts);
};

/** 设备是否在线；不在线直接给出可执行的下一步。 */
async function ensureOnline() {
  const out = await adbRaw(['devices'], { timeout: 8000 });
  const line = out.split(/\r?\n/).find(l => l.startsWith(SERIAL));
  const state = line ? line.split(/\s+/)[1] : null;
  if (state !== 'device') {
    throw new Error(`设备 ${SERIAL} 当前状态为 ${state || '未连接'}：先用 USB 连上并确认 adb devices 里是 device，再重试。`);
  }
}

const text = (s) => ({ content: [{ type: 'text', text: s }] });

/** 从 `key: value` 风格的块文本里取值 */
function pick(block, key) {
  const m = block.match(new RegExp(`^\\s*${key}:\\s*(.+)$`, 'm'));
  return m ? m[1].trim() : null;
}

const server = new McpServer({
  name: 'm500',
  version: '0.1.0',
  description: '海贝 M500（M500_MIKU_4G / 8255798f）现场状态与自检工具集',
});

server.registerTool(
  'm500_status',
  {
    title: 'M500 设备概况',
    description: '读取 M500 的型号、Android 版本、构建日期、A/B 槽位、电池电量与温度、充电状态、可用内存、开机时长。用于「这台机器现在什么状态」这类问题，一次调用给全。',
    inputSchema: {},
    annotations: { readOnlyHint: true, openWorldHint: false },
  },
  async () => {
    await ensureOnline();
    const [props, battery, meminfo, uptime] = await Promise.all([
      sh('getprop ro.product.model; getprop ro.build.version.release; getprop ro.build.date; getprop ro.boot.slot_suffix; getprop sys.m500.batt_charging; getprop ro.build.display.id'),
      sh('dumpsys battery'),
      sh('cat /proc/meminfo'),
      sh('cat /proc/uptime'),
    ]);
    const p = props.split(/\r?\n/).map(s => s.trim());
    const level = pick(battery, 'level');
    const temp = pick(battery, 'temperature');
    const status = pick(battery, 'status');
    const voltage = pick(battery, 'voltage');
    const memTotal = Number((meminfo.match(/MemTotal:\s+(\d+)/) || [])[1] || 0);
    const memAvail = Number((meminfo.match(/MemAvailable:\s+(\d+)/) || [])[1] || 0);
    const upSec = Number((uptime.match(/^([\d.]+)/) || [])[1] || 0);
    const statusMap = { 1: '未知', 2: '充电中', 3: '放电中', 4: '未充电', 5: '已充满' };
    const lines = [
      `型号：${p[0] || '-'}`,
      `Android：${p[1] || '-'}（${p[5] || '-'}）`,
      `构建日期：${p[2] || '-'}`,
      `当前槽位：${p[3] || '-'}`,
      `电池：${level ? level + '%' : '-'} · ${statusMap[status] || status || '-'} · ${temp ? (Number(temp) / 10).toFixed(1) + ' ℃' : '-'} · ${voltage ? Number(voltage) + ' mV' : '-'}`,
      `充电属性 sys.m500.batt_charging：${p[4] ?? '-'}`,
      `内存：可用 ${(memAvail / 1024).toFixed(0)} MB / 共 ${(memTotal / 1024).toFixed(0)} MB`,
      `开机时长：${(upSec / 3600).toFixed(1)} 小时`,
    ];
    return text(lines.join('\n'));
  },
);

server.registerTool(
  'm500_selfcheck',
  {
    title: 'M500 自检结果',
    description: `读取自检结果。默认只读缓存（${SELFTEST_CACHE}），不打扰设备；传 run=true 会拉起自检 Activity 并等待其写回结果（约 20–40 秒，会短暂占用前台）。输出「通过 / 注意 / 异常」三项计数与逐条明细。`,
    inputSchema: {
      run: z.boolean().optional().describe('是否重新跑一次自检（默认 false，只读上次缓存）'),
      waitSeconds: z.number().int().min(5).max(120).optional().describe('run=true 时等待结果写回的最长秒数，默认 45'),
    },
    annotations: { readOnlyHint: false, openWorldHint: false },
  },
  async ({ run = false, waitSeconds = 45 }) => {
    await ensureOnline();
    const mtimeOf = async () => {
      try {
        const out = await shRoot(`stat -c %Y ${SELFTEST_CACHE}`);
        return Number(out.trim()) || 0;
      } catch { return 0; }
    };
    const before = await mtimeOf();
    if (run) {
      await sh(`am start -n ${SELFTEST_ACTIVITY}`);
      const deadline = Date.now() + waitSeconds * 1000;
      let after = before;
      while (Date.now() < deadline) {
        await new Promise(r => setTimeout(r, 2000));
        after = await mtimeOf();
        if (after > before) break;
      }
      if (after <= before) throw new Error(`自检 Activity 已拉起，但 ${waitSeconds} 秒内没有新的结果写回（缓存 mtime 未变）：可能前台被人机操作占着，或自检本身卡住。`);
    }
    const raw = await shRoot(`cat ${SELFTEST_CACHE}`);
    if (!raw.trim()) throw new Error(`没有自检结果：${SELFTEST_CACHE} 为空。传 run=true 跑一次。`);
    const head = raw.split(/\r?\n/).slice(0, 40);
    const summary = raw.match(/通过\s*(\d+)[^\d]+注意\s*(\d+)[^\d]+异常\s*(\d+)/);
    const stamp = raw.match(/\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}(:\d{2})?/);
    const verdict = summary
      ? `通过 ${summary[1]} 项，注意 ${summary[2]} 项，异常 ${summary[3]} 项`
      : '未能从缓存里解析出计数，下面给原文';
    return text([
      `自检时间：${stamp ? stamp[0] : '未知'}${run ? '（本次刚跑）' : '（上次缓存）'}`,
      `结论：${verdict}`,
      '',
      '原文前 40 行：',
      head.join('\n'),
    ].join('\n'));
  },
);

server.registerTool(
  'm500_modules',
  {
    title: 'Magisk 模块清单',
    description: '列出 /data/adb/modules 下的模块与启用状态（存在 disable 文件即被禁用），并按目录里是否有 service.sh、其大小是否为 0 标出「脚本被清空」这类静默失效风险。',
    inputSchema: {
      onlyEnabled: z.boolean().optional().describe('只列启用的模块，默认 false'),
    },
    annotations: { readOnlyHint: true, openWorldHint: false },
  },
  async ({ onlyEnabled = false }) => {
    await ensureOnline();
    const script = [
      'for d in /data/adb/modules/*/; do',
      'n=$(basename "$d");',
      'if [ -f "$d/disable" ]; then s=disabled; elif [ -f "$d/remove" ]; then s=remove; else s=enabled; fi;',
      'sz=$(stat -c %s "$d/service.sh" 2>/dev/null || echo -);',
      'echo "$s|$n|$sz";',
      'done',
    ].join(' ');
    const out = await shRoot(script, { timeout: 25000 });
    const rows = out.split(/\r?\n/).map(l => l.trim()).filter(Boolean).map(l => {
      const [state, name, size] = l.split('|');
      const note = size === '-' ? '无 service.sh' : (size === '0' ? '⚠ service.sh 为 0 字节（脚本被清空，守护不会真正工作）' : `service.sh ${size} B`);
      return { state, name, note };
    });
    const shown = onlyEnabled ? rows.filter(r => r.state === 'enabled') : rows;
    const enabled = rows.filter(r => r.state === 'enabled').length;
    const disabled = rows.filter(r => r.state !== 'enabled').length;
    const body = shown.map(r => `[${r.state === 'enabled' ? '启用' : r.state === 'disabled' ? '禁用' : '待删除'}] ${r.name} — ${r.note}`).join('\n');
    return text(`模块合计 ${rows.length}：启用 ${enabled} / 未启用 ${disabled}\n\n${body}`);
  },
);

server.registerTool(
  'm500_getprop',
  {
    title: '按前缀读系统属性',
    description: '按前缀过滤 getprop 结果，默认前缀 sys.m500.（模块自己导出的属性）。用来核对契约值、充电/待机模块导出的状态是否真的刷新。',
    inputSchema: {
      prefix: z.string().optional().describe('属性名前缀，默认 sys.m500.'),
    },
    annotations: { readOnlyHint: true, openWorldHint: false },
  },
  async ({ prefix = 'sys.m500.' }) => {
    await ensureOnline();
    const safe = String(prefix).replace(/[^A-Za-z0-9._-]/g, '');
    const out = await sh(`getprop | grep -F '[${safe}'`, { timeout: 15000 }).catch(() => '');
    const rows = out.split(/\r?\n/).map(l => l.trim()).filter(Boolean);
    if (!rows.length) return text(`没有以 ${safe} 开头的属性。`);
    const cleaned = rows.map(l => {
      const m = l.match(/^\[(.+?)\]:\s*\[(.*?)\]$/);
      return m ? `${m[1]} = ${m[2] || '(空)'}` : l;
    });
    return text(`${cleaned.length} 条：\n${cleaned.join('\n')}`);
  },
);

server.registerTool(
  'm500_logcat',
  {
    title: '抓取近期日志',
    description: '抓最近若干行 logcat（默认 200 行），可按关键字过滤（大小写不敏感）。用于「刚才那次弹窗/断连/崩有什么日志」这类取证，不做长时间抓取。',
    inputSchema: {
      lines: z.number().int().min(20).max(2000).optional().describe('抓取行数，默认 200'),
      grep: z.string().optional().describe('过滤关键字，多个用 | 分隔，如 BatteryService|VBUS'),
    },
    annotations: { readOnlyHint: true, openWorldHint: false },
  },
  async ({ lines = 200, grep }) => {
    await ensureOnline();
    const n = Math.floor(lines);
    const raw = await sh(`logcat -d -t ${n}`, { timeout: 30000 });
    const all = raw.split(/\r?\n/).filter(Boolean);
    let rows = all;
    if (grep) {
      const re = new RegExp(String(grep).replace(/[.*+?^${}()|[\]\\]/g, m => m === '|' ? m : `\\${m}`), 'i');
      rows = all.filter(l => re.test(l));
    }
    return text(`抓取 ${all.length} 行，命中 ${rows.length} 行${grep ? `（关键字 ${grep}）` : ''}：\n${rows.slice(-200).join('\n')}`);
  },
);

const transport = new StdioServerTransport();
await server.connect(transport);

