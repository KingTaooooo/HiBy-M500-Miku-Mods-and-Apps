# 判据与静默失效的坑

表格里的每一条都是在本机实测踩过的，不是理论推演。

## 自检误红（判据写错，比真失效更常见）

| 坑 | 表现 | 正确写法 |
|---|---|---|
| `pgrep -x` 在本机恒失败 | 进程明明在，判据恒 FALSE | 用 `ps -A -o PID,ARGS` + `awk` 匹配，再核 `readlink /proc/<pid>/cwd` |
| cmdline 包含匹配误杀父进程 | 判「模块跑起来了」时把 `sh -c` 包装层也算成一个实例 | 排除 `sh -c` 启动层；只认 `$MODDIR/service.sh` 或 cwd=`$MODDIR` |
| 命令替换子 shell 自匹配 | 单实例锁把 `$(ps|awk …)` 自己的包装 shell 当成已有实例 → 守护 `exit 0`，模块目录与日志都在、进程一个没有 | 整串相等比对 + `$2 != me` + 删 cwd 兜底（见 `magisk-daemon-single-instance.md`） |
| `setsid` 不改 PPID | 「进程在」被当成「开机自起」 | 开机自起的判据是主进程 `PPID=1` |
| 重启冲刷 logcat 缓冲 | 按「条数增长」判断会被判成负增长 | 用时间戳窗口，别用条数差 |
| `logcat -b events` 的 threadtime 无括号 | 正则永远不匹配 | 按实际格式取样再写正则 |
| 版本一致性检查扫到注释 | 注释里的历史版本号造成误报 | 只看非注释行 |
| `ps` 数进程条数当实例数 | 2027-01-01 现场：8 个守护数到 16 条 `service.sh`（8 主 `PPID=1` + 8 个常驻管道子 shell，cmdline 与主进程一模一样，`ETIME` 只比主进程少 1 秒） | 按 `PPID=1` 或 pid 文件判主进程；子 shell 是管道 fork 的正常产物，不是第二实例 |
| `readlink /proc/<pid>/cwd` 当归属判据 | Magisk 拉起的守护 cwd 实测全是 `/`，判不出属于哪个模块 | 归属按 cmdline 里的 `/data/adb/modules/<id>/service.sh` 绝对路径 |
| 版本一致性检查漏掉脚本里的日志版本串 | `模块自检.ps1` 的非注释行扫描会把 `log "守护启动 v3.2…"` 这类日志串算进来；只改 `module.prop` 会立刻报 2 项 `[问题]` | 升版时把 `module.prop` 之外的日志版本串一并改（`log "vX.Y …"` 与文件头注释），改完再跑自检到 0/0/0 |
| 设备侧自检找不到入口 | `/data/local/tmp` 里没有自检脚本，`sh /data/adb/modules/m500_selfcheck/service.sh` 静默失败，`.selfcheck_last.txt` 还是上一轮旧数据（TIME 没更新） | 触发方式只有 `am start -n com.kingtaooooo.m500.selfcheck/.SelfCheckActivity`，等 ~25s 后核对 `TIME=` 是新时间才算跑过；跑完 `am force-stop` 回读前台回到 launcher |
| `stability_fix` 没有守护进程被误判缺进程 | 它是**一次性脚本**（等 `boot_completed` → 应用修复 → 退出），守护清单里永远只有 8 条 | 它的活性看 `/data/local/tmp/m500stab.log` 的启动时间戳与 `m500stab.state`，不看 `PPID=1` |

## 静默失效（模块在、进程在、行为没有）

- **单实例锁自杀**：`m500_audio_rate` / `m500_battlog` / `m500_netsleep` 曾因此每次开机三个守护全部 `exit 0`，熄屏根本不断网、采样率不采集、插拔不记录。查模块「有没有在干活」要看状态文件与外部可见状态，不是看进程。
- **脚本被清空**：`service.sh` 变 0 字节时守护自然不跑。先 `ls -l` 看大小，再查进程/权限/锁。
- **Xposed 钩子不加载到老进程**：Vector 只在进程创建时加载钩子，旧 pid 里没有 `Loading legacy module` 记录。判断是否挂上只能看 `/data/adb/lspd/log/modules_*.log` 里该 pid 的记录；要生效就 `am force-stop` 重起目标进程。
- **launcher3 收不到 `TRIM_MEMORY_UI_HIDDEN`**：桌面作为 HOME 宿主退后台后 `hasShownUi=true pendingUiClean` 仍为 true，任何依赖该回调的清理逻辑对桌面形同虚设。
- **SELinux 背光读不到**：`/sys/class/backlight/panel0-backlight/*` 的 label 是 `vendor_sysfs_graphics`，Magisk 域被拒；重启后策略回默认就复现。三层解法：模块根目录 `sepolicy.rule`、运行时 `magiskpolicy --live`、代码里读不到退回 `dumpsys power` 的 `mWakefulness`（**绝不可默认成灭屏**）。靠背光判亮灭的模块至少三个，任何模块放开都互相受益。
- **白名单只防新限制、不恢复旧账**：配置驱动的豁免类模块必须启动时逐项读当前真实状态并自愈，只对「应豁免但被限制」的项下发恢复命令，读回确认后再写日志。
- **改状态类命令假成功**：`am set-standby-bucket` 读回恒为 5、`svc wifi` 双向静默失效、`RUN_IN_BACKGROUND` 对 targetSdk≥28 读回仍是 default。能读回的替代：`cmd appops set <pkg> RUN_ANY_IN_BACKGROUND ignore`、`am force-stop`、`cmd wifi`。

## 读数纪律

- 内存类数值先连读 3 次稳定（单点可差 20+ MiB），判定看趋势不看首末差。
- 「用户在用设备」时不要反复真机装包/滚屏/截图；要验证先说明，一次跑完再汇报。
- 任何处置命令设完立刻读回，汇报只给命令 + 读回值。
