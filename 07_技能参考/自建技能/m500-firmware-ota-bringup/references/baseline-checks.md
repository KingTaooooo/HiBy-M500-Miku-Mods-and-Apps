# 纯净基线观测清单

前提：全部 Magisk 模块停用、Xposed 模块停用、已重启一次。目的是判断**新固件官方有没有修我们补过的问题**，不是调参。

判读纪律（先看，否则数会误读）：

- 单点读数不可信：`dumpsys meminfo` 同一进程相邻两次可差 20+ MiB，任何内存类数值先连读 3 次稳定后再当基线。
- 「返回成功」不算生效：本机 `am set-standby-bucket` 全线空转（读回恒为 5、返回码 0），凡改状态必须读回值。
- 每条结论都要能落到一条命令的输出片段，没有输出就不要写「已修 / 未修」。

## 1. 插拔判定（我们补过：拔线后长时间仍显示充电）

```powershell
& $adb shell dumpsys battery | Select-String "status|plugged|level"
& $adb shell getprop sys.m500.batt_charging
& $adb shell getprop sys.m500.chg_online
```

判定：拔线 30 秒后 `plugged` 仍非 0 且 `batt_charging` 仍为 true = 未修。注意 `sys.m500.batt_charging` 是旧补丁导出的属性，纯净基线下可能压根不存在，别把「属性没有」当成「已修」。物理供电看 VBUS 节点电流，prop 有「假插电」（prop=1 但没插线）。

## 2. 熄屏断网（补过：熄屏自动关 WiFi）

```powershell
& $adb shell cmd wifi status
& $adb shell dumpsys power | Select-String mWakefulness
```

判定：熄屏 60 秒后 WiFi 仍 ON = 未修。`svc wifi` 在模块环境双向静默失效，基线观测只用读，不用它下判断。

## 3. 桌面内存（补过：launcher3 图标内存修复）

判据用 `com.android.launcher3` 的 **Native Heap PSS** 与 **Graphics**（API 34 的 `dumpsys meminfo` 没有 Bitmap 计数，`am dumpheap -b png` 需要 `ro.debuggable=1`，user 版做不到，别硬凑）。

操作：切 6 首封面，每轮读一次，20 轮。判定看**后 15 轮是否单调上升**，不看首末差值——冷启到稳定会先掉一大截，那个差值不是泄漏。2026-12-31 纯基线实测 48 MB→82 MB，属未挂钩子的缓存堆积，`am send-trim-memory` 或退后台 10 秒可回收约 100 MiB。

## 4. 状态栏采样率（补过：状态栏显示采样率）

```powershell
& $adb shell getprop vendor.audio.hiby.hw.sample_rate
& $adb shell getprop debug.m500.sr
```

判定：播放中两个属性都为空、状态栏无文本 = 未修。

## 5. 耳机 44.1k 直通（补过：耳机直通）

```powershell
& $adb shell dumpsys media.audio_flinger
```

判定：插耳机播放时输出线程全是 MIXER 型、`48000 Hz`、`PCM_32_BIT`、无 DIRECT 线程 = 未修。

## 6. 待机耗电 / Doze（补过：熄屏进 Doze）

```powershell
& $adb shell dumpsys deviceidle
& $adb shell dumpsys power | Select-String "DOZE_WAKE_LOCK"
& $adb shell su -c "dmesg | grep -i suspend | tail -20"
```

判定：进 Doze 后 `DozeService` 持 `dream:doze` 唤醒锁、`Suspend Blockers ref count` >0、dmesg 里 suspend 尝试 0 次 = 未修。

## 7. 唤醒源枚举（1.50G 新发现的 SELinux 拒绝）

```powershell
& $adb shell su -c "dmesg | grep -i avc | grep -E 'cw2015|tcpm|gpio_keys|mp2731'"
```

判定：`system_suspend` 域对这些 `wakeup` 节点读被拒 = 唤醒源枚举不完整。

## 8. DRE 开关被顶回（补过：DRE 开关不再被顶回）

在设置里拨到目标档，等 10 秒读回再重启读一次；被改回原值 = 未修（1.50G 上 `setDreMode` 顶回逻辑仍在）。

## 9. 电池状态抖动（补过：BattFilter 去重）

```powershell
& $adb shell logcat -d -s PowerUI | Select-String onBatteryChanged
```

判定：插电后每约 8 秒重复一次 `onBatteryChanged` 且数值不变 = 未修。

## 10. 充电动画（补过：初音充电动画）

亮屏充电时看 logcat 是否报 `LoopAnimImageView is an AppCompat widget that can only be used with a Theme.AppCompat theme`；报了就是未修。

## 11. 桌宠（判断官方是否参考过我们的报告）

看桌面桌宠帧图实际加载尺寸：按 272 dpi 取到 `765×753` 说明仍是 `hdpi` 档、体积没优化 = 官方没跟进。这是「官方有没有看我们的报告」最直接的指纹。

## 12. 通话组件（补过：telecom 恢复）

`m500_telecom_restore` 关着的前提下确认官方是否把被裁的通话组件补回；该项在纯净基线下就是一次只读核对，不要顺手把它打开。

## 收尾

观测完把每一项的**命令 + 原始输出片段 + 判定**写进 `E:\M500\02_报告\<版本>升级与验收报告.md`，再恢复模块，转 `m500-change-acceptance` 做验收。
