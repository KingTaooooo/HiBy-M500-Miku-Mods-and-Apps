<p align="center">
  <img src="assets/banner.jpg" alt="HiBy M500 · 模块与 App（初音未来主题）" width="100%">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Magisk-10_modules-39C5BB?style=flat-square&labelColor=1b1b1f" alt="Magisk 模块 10 个">
  <img src="https://img.shields.io/badge/Apps-11-39C5BB?style=flat-square&labelColor=1b1b1f" alt="自制 App 11 个">
  <img src="https://img.shields.io/badge/Android-14-39C5BB?style=flat-square&labelColor=1b1b1f" alt="Android 14">
  <img src="https://img.shields.io/badge/Xposed-Vector_%2B_Zygisk_Next-39C5BB?style=flat-square&labelColor=1b1b1f" alt="Xposed 框架">
  <img src="https://img.shields.io/badge/License-MIT-39C5BB?style=flat-square&labelColor=1b1b1f" alt="开源许可">
</p>

海贝 M500 便携播放器（`M500_MIKU_4G`，Android 14，SM6225）的**自制 Magisk 模块与自制 App 工具箱**。

官方 ROM 在这台机器上有几处长期没修的毛病：充电状态与电源节点不同步、熄屏后 WiFi 不肯断、桌面图标内存泄漏、播放时采样率被打回 48 kHz、待机耗电偏高、通话组件被裁。这个仓库把每一处都做成可装、可回退、可自检的小件：**10 个 Magisk 模块 + 11 个自制 App + 一套电脑端自检工具**，全部围绕"把这台机器调到该有的状态"。

界面按初音未来（Miku）主题定制：配色、充电动画、状态栏元素。

## 🎵 内容

### ⚙️ Magisk 模块（10）

| 模块 | 版本 | 作用 |
|---|---|---|
| 播放采样率采集 | v1.10 | 读取播放流实际采样率并推到状态栏（含配套 App） |
| 充电器在线状态导出 | v1.6 | 把充电器在线、电池充放电状态写成 `sys.m500.*` 属性供 App 读取；放行系统服务只读电源节点，供 VBUS 直读；插电期间每秒同步刷新充放电属性，不再等事件或 300 秒兜底 |
| 电池事件时间线 | v1.6 | 记录电池状态变化，便于追溯掉电与充电异常 |
| 高清通道自动守卫 | v3.2 | 插耳机后自动把播放拉回直通/高清通道 |
| 后台耗电管控 | v2.0 | 限制后台进程与待机唤醒 |
| 通话恢复 | v1.1 | 恢复被裁掉的 Telecom 组件（可选，默认禁用） |
| 稳定性修复 | v1.2 | 针对本机偶发崩溃/异常重启的修补 |
| 熄屏断网省电 | v5.3 | 熄屏关 WiFi、亮屏恢复 |
| 性能调优 | v3.2 | sysfs/procfs 参数调整（调度、内存、I/O） |
| ADB 固定端口 | v1.1 | 无线调试固定 5555 端口 |

### 📱 自制 App（11）

**独立安装即可用（7）**

| App | 版本 | 作用 |
|---|---|---|
| M500 自检 | v2.10 | 全栈自检，17 项一次跑完（模块、属性、节点、Doze、服务） |
| 音色调音台 | v3.61 | 音效与调音（预设、甲乙类、前置增益、互锁保护） |
| M500 回放增益 | v1.2.0 | ReplayGain/R128 分析，批量处理曲库响度 |
| M500 曲库体检 | v1.2.0 | 曲库健康检查：假无损、重复、标签、封面 |
| M500 整轨拆分 | v1.2.0 | CUE 整轨拆分，按专辑切分并写标签 |
| 回到直通 | v2.3 | 一键把播放拉回直通通道 |
| 插电常亮 | v2.0 | 插电时保持屏幕常亮的开关 |

**需要 Xposed 框架（4）**

| App | 版本 | 作用 |
|---|---|---|
| 电池状态防抖 | v3.1 | 源头判定真假插拔：插拔定性看适配器 VBUS 电压，满电插着（含满电后的补电段）一律钉死成“已充满”，界面不再反复弹充电动画；拔线与插回 1 秒内响应 |
| 充电抖动防唤醒 | v1.4 | 插拔充电器不点亮屏幕 |
| 桌面图片内存修复 | v2.2 | 修桌面图标内存泄漏 |
| DRE 开关不被顶回 | v1.2 | 防止系统把设置里的开关改回去 |

> 框架只支持 **Vector（zygisk_vector）+ Zygisk Next**。本机 ROM 上官方 LSPosed 2.x 会 patch `linker64`，两种 dex2oat 模式必崩，**不要装**。

### 💻 电脑端工具

`01_模块与工具/` 根下的 PowerShell 脚本就是电脑端工具：`模块自检.ps1`、`自检注入矩阵.ps1`、`M500签名自检.ps1`、`M500全栈自检.ps1`、`自检灵敏度验证.ps1`、`Xposed框架重启后验证.ps1`。契约文件与自检 App 共用同一份规则。

## ⬇️ 下载

不用自己构建，直接取打包好的产物。每个版本都在 [Releases](https://github.com/KingTaooooo/HiBy-M500-Miku-Mods-and-Apps/releases/latest) 页，附 SHA256 校验值。

| 文件 | 内容 |
|---|---|
| `M500-All-In-One-20261231-r4.zip` | 全套整合包（18.1 MB，12-31 第四版）：10 个 Magisk 模块、11 个自制 App、电脑端自检工具、安装说明、SHA256 清单 |
| `Source code (zip)` | 该版本源码快照，与仓库内容一致 |

只要单个模块或 App 时，展开整合包里的 `01_Magisk模块/` 与 `02_自制App/` 取对应文件即可。整合包里的 `04_Xposed框架（第三方·按需）/` 是 Vector 与 Zygisk Next 的原样分发包，版权归上游项目。

## 📦 安装

**Magisk 模块**：Magisk → 模块 → 从本地安装 → 选 zip → 重启。

**自制 App**：直接装 APK。需要 Xposed 的那 4 个，先在 Magisk 里装 Zygisk Next 与 Vector，再在 Vector 作用域里勾选对应 App。

**顺序建议**：先刷 `稳定性修复` 与 `性能调优`，再装其余模块；App 最后装，装完用 `M500 自检` 跑一遍确认全绿。

## 🔨 构建

App 走的是**无 Gradle 的手工构建链**，每个 App 目录里各有一个 `build.ps1`：

```powershell
pwsh -File "01_模块与工具\M500自检\build.ps1"
```

流程是 `aapt2 compile` → `aapt2 link` → `javac --release 8` → `d8` → `zipalign` → `apksigner`，产物 `App名v版本.apk` 落在同目录。

需要的东西：

- Android SDK：build-tools 37.0.0（`状态栏采样率` 那个用 36.0.0）、`platforms/android-34`
- JDK 17，Android Studio 自带的 JBR 就行
- 签名密钥 `01_模块与工具/签名密钥/` 下的 `testkey.pk8` 与 `testkey.x509.pem`（已入库）

> 脚本顶部写死的是作者本机的 SDK 路径、`JAVA_HOME` 与工程路径，clone 到别处后先把这几行改成本机路径，否则第一步就报找不到 `aapt2`。

Magisk 模块没有构建步骤，目录本身就是模块内容，改完重新压成 zip 就行（`module.prop` 必须在 zip 根）：

```powershell
Compress-Archive -Path "01_模块与工具\M500熄屏断网\*" -DestinationPath "熄屏断网省电v5.3.zip" -Force
```

压之前把目录里的历史 `*.zip` 先挪出去，否则会连旧包一起装进去。

## 🔐 签名

所有 APK 与模块统一使用 **AOSP 公开 testkey** 签名：

- 证书 SHA-1：`61ed377e85d386a8dfee6b864bd85b0bfaa5af81`
- 好处：换版本可以直接覆盖安装，数据与 LSPosed 作用域都保留；也方便任何人用同一密钥自行复现构建

私钥库（`p12`/`jks`）与自建密钥不入库。

## 🗂️ 目录结构

| 目录 | 内容 |
|---|---|
| `01_模块与工具/` | 各模块与 App 的源码、构建脚本、自检工具 |
| `02_报告/` | 各轮改造的验证截图与报告 |
| `05_通话界面源码/` | 通话界面定制源码 |
| `版本管理/` | 存档、回退、云端同步脚本 |

`03_刷机备份/`、`04_固件分析/` 与各类产物（`apk`/`zip`/工具二进制）不入库，见 `.gitignore`。

## 🌿 版本管理

工程在 Git 下管理，每次改动留一个可回退的版本点，并自动同步到本仓库：

```powershell
pwsh -File "版本管理\存档.ps1" "这次改了什么"
pwsh -File "版本管理\回退.ps1"        # 列出全部版本点
pwsh -File "版本管理\回退.ps1" 3      # 退到第 3 版
```

回退前会先自动存档当前状态，退错了能再走回来。

## ⚠️ 说明

- 只针对海贝 M500（`M500_MIKU_4G`，Android 14）。同厂其它机型、其它 SoC 不要直接套用，尤其是 `性能调优`、`稳定性修复` 与涉及电源节点的模块。
- 模块会改系统节点与属性，动手前先在 Magisk 里做好整机备份。
- 音频相关结论基于本机实测（耳机直通、采样率、增益），换耳机或换固件要重新验证。

## 👤 作者

KingTaooooo
