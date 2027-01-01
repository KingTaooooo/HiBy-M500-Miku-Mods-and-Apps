---
name: m500-firmware-ota-bringup
description: 在星海贝 M500（M500_MIKU_4G，Android 14 / API 34，root + Magisk + Vector 框架）上做官方固件 OTA 以及在升级后把 root、Magisk、模块、Xposed 全量恢复、并对新固件做纯净基线验收的完整流程。当任务是：官方推送升级 / 升级到新固件（如 1.41G→1.50G）/ OTA 后 root 没了 / 需要还原 init_boot 后升级 / 用 9008(EDL) 取新 init_boot / Magisk patch 后刷回 / 升级后判断官方是否修了我们补过的问题 / 恢复模块并把自检跑绿时使用。适用于 M500 这一台设备，不适用于其它安卓机。
---

# M500 固件 OTA 与升级后接管

## 动之前先确认红线（违反必坏，取自 `experience/m500-device-handbook.md` 第 0 节）

1. Xposed 只能用 **Vector（`zygisk_vector`）+ Zygisk Next（`zygisksu`）**。绝不装官方 LSPosed 2.x：它会 patch `linker64`，在这台 ROM 上必崩（SIGSEGV_ACCERR，`0x14a9e0`/`0x14aa08`），重启即失效。
2. 内置 Zygisk 与 Zygisk Next 互斥，必须保持 `zygisk=0`。
3. `m500_telecom_restore` 的 `disable` 标记是用户主动选择，任何恢复动作都不得清掉它。
4. **不许在任何模块目录里新增或改写文件**（尤其 `/data/adb/modules/zygisksu/`、`zygisk_vector/`）：Zygisk Next 会校验自身目录完整性，多一个文件就判 `Module files corrupted` 并拒绝注入，整机 Xposed 全瘫。自检契约一律写 `/data/adb/selftest.d/<模块id>.conf`。

## 铁律：OTA 只校验分区，不看运行中的 su

官方 OTA 校验的是分区状态，因此**必须先把手改过的分区还原成原厂**再升级；升级完再重新 patch。跳过还原会卡验证失败。

## 阶段与完成判据

按 P0→P8 顺序执行，每个阶段的判据没绿不许进下一阶段。

| 阶段 | 动作 | 完成判据 |
|---|---|---|
| P0 | 备份现场 | `E:\M500` 工作区干净、`git status` 无未提交；`/data/adb/lspd`、`/data/adb/modules` 清单已落 `E:\M500\02_报告\` |
| P1 | 刷回原厂 `init_boot` | `adb shell su -c 'dd if=/dev/block/by-name/init_boot ...'` 或 fastboot 刷入原厂镜像后，重启确认 `su` 已不可用、分区为未 patch 状态 |
| P2 | 官方 OTA | 升级完成并重启；记下新 `ro.build.date` 与新槽位 |
| P3 | 9008 取新 `init_boot` | 新镜像与当前固件版本同源（大小一致、能 patch 成功） |
| P4 | Magisk patch + 刷回 | 重启后 `su` 可用、Magisk 版本号不变、`magisk -v` 正常 |
| P5 | 装框架与模块 | Vector/Zygisk Next 先装、装完重启一次再装其余模块；模块数、启用状态与升级前清单逐条对上 |
| P6 | 纯净基线（关掉全部模块） | 逐项现象记录完毕，见 `references/baseline-checks.md` |
| P7 | 判断 dexopt 是否跑完 | 等 ART 后台编译补齐再谈耗电/流畅度，见下 |
| P8 | 恢复模块 + 自检全绿 | `M500 自检` 17 项全 OK；唤不醒的项按 `m500-change-acceptance` 技能处理 |

## 关键执行细节

**槽位会变**：升级后 active slot 可能切到另一侧（本次 1.41G→1.50G 从 `_b` 切到 `_a`）。P3/P4 一律先读实际槽位再决定刷哪个分区：

```powershell
$adb = 'C:\Users\KingT\AppData\Local\Android\Sdk\platform-tools\adb.exe'; $sn = '8255798f'
& $adb -s $sn shell getprop ro.boot.slot_suffix
& $adb -s $sn shell getprop ro.build.date
```

**9008（EDL）读 init_boot**：设备是 **eMMC**，用 `D:\GeekFlashTool.exe`，模式选 eMMC。产出的 `init_boot.img` 必须与当前固件同源——patch 失败或刷完起不来，说明取错了分区或镜像不全，不要反复重刷，回到 P3 重取。

**Magisk patch 参数固定**：

```
KEEPVERITY=true KEEPFORCEENCRYPT=true PREINITDEVICE=metadata
```

patch 产物刷入 `init_boot` 分区（不是 `boot`），刷完 `fastboot reboot`。

**P7 的判据**：升级后头几天「更耗电、更钝」默认先归因 ART 后台 dexopt 未跑完，不要在这之前堆基准测量。看 `adb shell cmd package bg-dexopt-job` 状态与 `dumpsys package dexopt` 是否仍在编译；编译补齐后再交用户上手判断。

**P6 的纪律**：纯净基线的目的是判断「官方有没有修我们补过的问题」，不是顺手调参。此阶段禁用全部模块（保留框架不影响、但 Xposed 模块要一起停），一次只跑一类观测，边看边记数值，别边测边改。

## 失败分支

| 现象 | 处置 |
|---|---|
| OTA 校验失败 / 卡验证 | P1 没还原干净：重新刷原厂 `init_boot`，确认无 `su` 再升级；不要试图 patch 后再升级 |
| patch 后起不来 | 槽位搞错或镜像取错：回到 P3 重取，用原厂镜像恢复后重来 |
| fastboot 不识别设备 | 按 handbook 第 1 节：Zadig 给 `USB\VID_18D1&PID_D00D` 装 WinUSB + 注册表 `DeviceInterfaceGUIDs` = `{F72FE0D4-CBCB-407d-8814-9ED673D0DD6B}` + `pnputil /restart-device` |
| 刷错 dtbo 停在 FastBoot | 只能等长替换；救回 `fastboot flash dtbo E:\M500\04_固件分析\dtbo原厂备份\dtbo_b_1.41G原厂.img` |
| 装完模块 Xposed 不注入 | 查 `/data/adb/lspd/log/modules_*.log` 里目标 pid 有无 `Loading legacy module <pkg>`；再查 `/data/adb/modules/zygisksu/` 是否被塞了多余文件 |

## 参考

- `references/baseline-checks.md` — 纯净基线下逐条要观测的现象、命令与「官方已修 / 未修」判定口径。
- `E:\M500\02_报告\1.50G升级与验收报告.md` — 1.41G→1.50G 的实测结果表（可直接照抄格式做下一次）。
- `experience/m500-device-handbook.md` — 红线、fastboot、dtbo、签名、模块清单、「返回成功但没做」的命令清单。
- 改完东西的验收口径走 `m500-change-acceptance` 技能，不要在本流程里临时发明判据。
