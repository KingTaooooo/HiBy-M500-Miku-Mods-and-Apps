---
name: m500-change-acceptance
description: 在星海贝 M500 上做完任何改动（改 Magisk 模块脚本、改自制 Xposed App、重新装包、改系统属性或 appops、改自检契约）之后，按统一口径做真机验收并清理现场的流程。当任务是：装完包要验证是否真的生效 / 判断刚改的模块有没有跑起来 / 判断 Xposed 钩子有没有挂到目标进程 / 自检出现 FAIL 或 WARN 要定位 / 「模块在但行为失效」这类静默失效排查 / 交付前自查时使用。适用于 M500 这一台设备。
---

# M500 改完之后的验收

核心原则：**进程在 ≠ 行为生效**。验收要落到「外部可见状态读回」，不是「装上了、重启了、进程有」。

先备好两条路径（每次 shell 调用都是全新进程，变量不跨调用保留）：

```powershell
$adb = 'C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe'; $sn = '8255798f'
```

## 六步

1. **装 / 改**
   - 模块：改 `E:\M500\01_模块与工具\<中文目录>\` 下脚本 → `模块自检.ps1` 出 `0 项需处理` → 压 zip（`module.prop` 必须在 zip 根，历史 zip 先挪出去）→ Magisk 安装 → 重启。
   - App：`pwsh -File 01_模块与工具\<App>\build.ps1` → 产物 `App名v版本.apk` → `adb install -r`（testkey 签名，可覆盖安装保留数据与 Xposed 作用域）。
2. **进程归属**：确认目标进程真的属于这个模块，而不是同名或残留。

   ```powershell
   & $adb -s $sn shell 'su -c "ps -A -o PID,PPID,ETIME,ARGS | grep service.sh | grep -v grep"'
   ```

   归属判据按 **cmdline 里的绝对路径**（`/data/adb/modules/<id>/service.sh`）。**不要用 `cwd` 归属**：Magisk 拉起的守护 cwd 实测全是 `/`，`readlink /proc/<pid>/cwd` 判不出模块。
   常驻模块的判据是**主进程各 1 个、`PPID=1`**，不是条数：`ps | grep service.sh` 会数到「8 主 + 8 常驻子 shell」共 16 条，子 shell 的 cmdline 与主进程一字不差（管道 fork），只有 `PPID` 不同。`setsid` 不改 PPID，进程在也不代表开机自起。
3. **钩子归属**（Xposed 类）：Vector 的钩子**只在新进程创建时加载**。老进程里没有钩子，不代表模块坏了。判据是日志里该 pid 有没有加载记录：

   ```powershell
   & $adb shell su -c "ls -t /data/adb/lspd/log/modules_*.log | head -1"
   & $adb shell su -c "grep -n 'Loading legacy module <包名>' /data/adb/lspd/log/modules_*.log | tail -5"
   ```

   要让钩子对某个进程生效，只能 `am force-stop` 该进程让它重新起，或重启。
4. **关键路径实操**：去把功能真正用一遍（插拔线、熄屏、切封面、播放、拨开关），同时读回外部状态：`getprop` / `dumpsys` / `cmd appops get` / 模块状态文件（`.running`、`guard.state`、`pk_guard.state`、`/data/local/tmp/m500stab.state`）。
5. **自检全绿**：跑 `M500 自检`（Activity `com.kingtaooooo.m500.selfcheck/.SelfCheckActivity`），17 项全 OK；缓存 `/data/local/tmp/.selfcheck_last.txt`（`TIME= / SUMMARY= / 状态|名称|说明`）。有 FAIL 先判断是**真失效**还是**判据误红**，见 `references/pitfalls.md`。
6. **清理现场**：关掉为验收临时打开的应用、恢复媒体音量/亮度原档、删 `/data/local/tmp` 下的临时脚本与 dump、`git status` 干净。汇报时给「命令 + 读回值」，不给「应该没问题」。

## 三条最容易翻车的判据

- **`adb shell 'su -c "..."'` 双层嵌套会吞变量**：`$VAR`、`$(...)`、反引号在设备 shell 收到字符串时就展开成空。复杂脚本一律本地写好 `.sh`（LF、UTF-8 无 BOM）→ `adb push /data/local/tmp/` → `su -c "sh /data/local/tmp/x.sh"`。脚本里不要用 `/tmp`（Android 没有），用 `/data/local/tmp/`。
- **「返回成功」不等于生效**：`am set-standby-bucket` 全线空转（读回恒为 5）；`svc wifi` 在模块环境双向静默失效；`cmd appops get` 对未设置的 op 返回 `No operations. Default mode: allow`（不是报错）。凡是改状态，一律设完读回、按读回值写日志。
- **模块脚本可能被清空**：守护没在跑时先看该模块 `service.sh` 是不是 0 字节，再看进程/权限/锁；只看进程活性会漏掉脚本损坏。

## 交付前的自查问题

- 这个改动有没有外部可见状态？有，就必须有一条「现状对账」检查项（这也是自检 App 存在的意义）。
- 白名单 / 豁免类逻辑改了吗？改了就要求它启动时**主动对账并自愈**，不能只防新限制、不恢复旧账。
- 签名还是 testkey（SHA-1 `61ED377E85D386A8DFEE6B864BD85B0BFAA5AF81`）吗？公开交付的包必须与构建脚本里的签名参数一致，两处都要查。

## 参考

- `references/pitfalls.md` — 判据与静默失效的具体坑（含自检误红、单实例锁、SELinux 背光、重启冲刷缓冲）。
- `experience/m500-device-handbook.md` 第 10、11、12、13、14 节。
- `experience/selftest-predicate-pitfalls.md`、`experience/magisk-daemon-single-instance.md`、`experience/m500-module-script-empty-silent-stop.md`。
