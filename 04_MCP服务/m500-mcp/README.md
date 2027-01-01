# m500-mcp · 海贝 M500 的 MCP 服务端

把 M500（M500_MIKU_4G，adb 序列号 `8255798f`）的现场状态、自检结果、模块清单暴露成 MCP 工具，任何支持 MCP 的客户端（Claude Desktop、Inspector、自写 Agent）都能直接问设备现状，不必每次现写 adb 命令。

- 传输：**stdio**（本地子进程），协议实现 MCP 2025-11-25
- SDK：`@modelcontextprotocol/sdk` v1.32.3（v1 维护线；v2 是 `@modelcontextprotocol/server`，需要 2026-07-28 规范时再迁）
- 全部设备访问走 `adb` 子进程 + 参数数组，不拼 shell 字符串；只有 `m500_selfcheck` 带明确副作用

## 工具

| 工具 | 参数 | 做什么 |
| --- | --- | --- |
| `m500_status` | 无 | 型号/Android/构建日期/槽位/电量与温度/充电状态/内存/开机时长 |
| `m500_selfcheck` | `run`（默认 false）、`waitSeconds`（默认 45） | 读自检缓存；`run=true` 会拉起自检 Activity 并等到结果写回 |
| `m500_modules` | `onlyEnabled`（默认 false） | 14 个模块的启用状态 + `service.sh` 字节数（0 字节即「脚本被清空」静默失效） |
| `m500_getprop` | `prefix`（默认 `sys.m500.`） | 按前缀读系统属性，用来核对契约值是否真的刷新 |
| `m500_logcat` | `lines`（默认 200）、`grep` | 抓近期日志并按关键字过滤 |

## 跑起来

```powershell
Set-Location 'E:\M500\04_MCP服务\m500-mcp'
node server.mjs        # stdio 模式，等客户端接
node selftest.mjs      # 自测：列工具 + 逐个真调一遍
```

可改的环境变量：`M500_ADB`（adb 路径，默认 `C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe`）、`M500_SERIAL`（默认 `8255798f`）。

## 客户端配置片段

Claude Desktop 的 `claude_desktop_config.json`（其他 MCP 客户端同构）：

```json
{
  "mcpServers": {
    "m500": {
      "command": "node",
      "args": ["E:\\M500\\04_MCP服务\\m500-mcp\\server.mjs"]
    }
  }
}
```

官方 Inspector 调试：

```powershell
npx @modelcontextprotocol/inspector node "E:\M500\04_MCP服务\m500-mcp\server.mjs"
```

## 自测记录（2027-01-01，真机）

```
已连接，工具 5 个
m500_status    365 ms   型号 M500_MIKU_4G / Android 14 / 槽位 _a / 100% 已充满 / 可用 1552 MB / 开机 8.6 h
m500_modules  1119 ms   14 个模块：启用 11 / 未启用 3，service.sh 个个非 0 字节
m500_getprop   221 ms   sys.m500.batt_charging=1、chg_online=1、vbus=1
m500_selfcheck 446 ms   上次缓存 2027-01-01 00:31:26，通过 17 / 注意 0 / 异常 0
m500_selfcheck 13787 ms run=true 实跑一次 → 09:20:02 通过 17 / 注意 0 / 异常 0
m500_logcat    219 ms   抓 202 行（grep 为空时全给）
```

## 踩过的坑（改代码前先看）

1. `adb shell su -c <复合命令>` 会被设备端 sh 拆开报 `syntax error: unexpected 'do'`：`su` 的 `-c` 只吃一个参数，必须自己加单引号，内部单引号按 POSIX 规矩转义成 `'\''`（见 `shRoot()`）。
2. adb 路径里带中文目录时，用 `new URL(import.meta.url).pathname` 会拿到百分号编码（`04_MCP%E6%9C%8D...`），必须用 `fileURLToPath()`。
3. `logcat -d -t N` 的行数上限受环形缓冲限制，设备空闲时会「抓不到」某些 tag（本次 `BatteryService` 命中 0 而 `m500` 命中 202），别把 0 命中当模块失效——先用宽关键字确认缓冲里有日志。
4. 自检缓存 `/data/local/tmp/.selfcheck_last.txt` 的 mtime 是判断「这次结果是不是刚写的」的唯一可靠依据，所以 `run=true` 的等待逻辑比对的是 mtime 而不是内容。

## 目录

```
m500-mcp/
├─ server.mjs        服务端（5 个工具）
├─ selftest.mjs      stdio 自测客户端
├─ package.json      type: module，依赖 sdk + zod
└─ node_modules/     98 个包，约 20 MB
参考/                官方 mcp-builder 规范（node 服务端写法、最佳实践、评测方法）
```
