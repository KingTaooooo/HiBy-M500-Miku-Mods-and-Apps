# M500 USB DAC 功能实验结论

**设备**：星海贝 M500（`M500_MIKU_4G`，Android 14，骁龙 680 / SM6225，双 CS43198，内核 `5.15.153-android13`）
**方向**：M500 充当 USB 声卡（电脑把 M500 认成声卡，耳机口出声）
**日期**：2026-12-31
**结论**：**判定不可用，不再投入。** 不是"音质差一点"，而是"打开这个模式本身会让整机重启"。

---

## 一、结论先行

| 维度 | 结果 |
|---|---|
| 能不能被电脑认成声卡 | 能。官方 `audio,adb` 组合切入后，Windows 显示 `MEDIA → HiBy RS8II` |
| 能不能出声 | 能。`usbaudio` 建 48k 轨，耳机口有声音 |
| 采样率 | **只能 48kHz**，硬天花板，改不上去 |
| 音质 | **有杂音 / 断续**，根因是厂家服务供数跟不上，无法通过参数修正 |
| 稳定性 | **任何 gadget 重新配置都可能整机重启**，进出两个方向都命中过 |

因为第四、第五两条，这个功能不具备可用性：用户不可能为了当一次声卡，每次赌一次手机重启。

---

## 二、崩点清单（实测，全部整机重启）

| 动作 | 结果 |
|---|---|
| `echo 4e00000.dwc3 > /config/usb_gadget/g1/UDC`（手改 configfs 绑 sauac2.0） | 重启，命中 3 次 |
| `setprop sys.usb.config audio,adb`（官方入口切入） | 成功 1 次，未崩 |
| `setprop sys.usb.config adb`（从 audio 退回 adb） | **重启** |
| 改 `sauac2.0/samples_buf_max_num=128`、`samples_buf_max_time_ms=20` 后重绑 | 重启（驱动 bind 阶段越界） |

重启后 gadget 回到默认态，等于每次使用都要重新配置一次、再赌一次重启。

---

## 三、48kHz 为什么改不上去

三重约束，任何一层都过不去：

1. **USB 侧**：gadget 用的不是标准 `uac2.0`，而是厂家私有 `usb_f_uac2_sa`。`echo 48000 > c_srate` 返回 0 但读回仍是 64000（permissive 下同样），`sauac2.0` 的 configfs 里只有 `dynamic_feedback` / `samples_buf_max_num` / `samples_buf_max_time_ms`，**根本没有采样率字段**。
2. **播放侧**：厂家 `usbaudio` 在 AudioFlinger 里固定建 `SRate 48000` 的混音轨。更高码率必须绕开混音走直通，而外部服务拿不到直通通道。
3. **电脑侧**：Windows 该端点上报能力仅 44.1k/48k，播放器就算输出 96k 也会被系统先重采样成 48k。

M500 播本地文件能上高码率，但"当电脑声卡"这一路固定 48k。

---

## 四、杂音的真实根因

`dumpsys media.audio_flinger` 里 `usbaudio` 的轨：

```
AT::add ... 48000 3 1 ... FrmCnt 3844 FrmRdy 480 ... Underruns 27840 ... Latency 138.15k
```

- 缓冲 3844 帧（80ms），**实际可用只剩 480 帧（10ms）**，欠载累计 27840 帧。
- 即厂家服务读 `/dev/uac_sa` 的速度跟不上 48k 的实时消费，每次欠载补空 → 可闻咔哒/断续。
- 驱动侧环形缓冲溢出（`UAC2: ring buf overflow`）在 16bit 属性下归零，说明**驱动没问题，是服务供数太慢**。

### 反直觉的验证：加实时性反而更差

照着厂家脚本 `init.hiby.set.dwc3.rt.sh` 做（`stop vendor.msm_irqbalance` + `echo 80 > /proc/irq/<dwc3>/smp_affinity` + `chrt -f -p <tid> 98`）后，**断续明显更严重**。

原因：杂音不是"中断不够及时"，而是"服务本身供不上数"。把 dwc3 中断钉死在一个核并给 FIFO 98，只会让缓冲排空更快暴露。**这条优化不要用来压杂音。**

（附：toybox `chrt` 语法是 `chrt -f -p PID PRIORITY`，PID 在前；写成 `chrt -f -p 98 PID` 会报 `PID > 99`。）

---

## 五、唯一能走通的路径（留档，供以后参考）

不想手拼 configfs 时，官方入口在 `/vendor/etc/usb_compositions.conf` 末尾：

```
audio,adb                                   0x32bb  0x0004  sauac2,adb
audio                                       0x32bb  0x0004  sauac2
```

设备上 `sys.usb.configfs=2`，由 `vendor.usbgadget-hal-1-1` 处理，走：

```
setprop sys.usb.config audio,adb
```

之后 `/dev/uac_sa` 出现（`crw------- root root 473,0`），再拉起服务并给属性：

```
setprop sys.audio.uac.format 3        # 32bit
setprop sys.audio.uac.sample_rate 48000
setprop sys.audio.uac.channels 2
setprop sys.audio.uac.sample_bit 32
setprop ctl.start usbaudio
```

出场固件默认**不暴露音频接口**：b.1 只挂 `function0 → ffs.adb`，`/dev/uac_sa` 不存在，`usbaudio` 未启动。

---

## 六、做不通的替代尝试

- `uac2.0` 标准通路：`tinycap` 能录 852–901KB 但数据恒为 `0x00`，Windows 反复 `read descriptors` 重枚举。内核里没有 `usb_f_uac2`，只有厂家 `usb_f_uac2_sa`。
- 自研"USB 声卡桥接" App 直接读 `/dev/uac_sa`：服务停掉后该设备读出来是 4096 字节全零，**只有 `usbaudio` 运行时才有数据流**；要接管得逆它的 ioctl 协议，收益不成立。
- 手工设 `sys.audio.uac.format=1 / sample_bit=16` 再起服务：会被服务覆盖成 `0/0`，服务随即起不来。
- 方向二（M500 当 host 接外接 DAC）：用户无外接 DAC 硬件，无法验证。

---

## 七、后续建议

1. 该功能线关闭，App、脚本、分享包内相关产物一并清理（设备上 `com.kingtaooooo.m500.usbdac` 已卸载）。
2. 需要"电脑播放、M500 出声"时，用 M500 本地播放本地文件；不要指望 USB 声卡模式。
3. 如果以后要再碰这条线，先确认固件是否修过 `usb_f_uac2_sa` 的 bind 稳定性与 `usbaudio` 的供数缓冲；否则结论不会变。
