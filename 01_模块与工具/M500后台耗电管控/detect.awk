# 从 dumpsys sensorservice 里找出：灭屏时仍以高频采样持有「运动类传感器」的第三方 uid
# 输入：dumpsys sensorservice 全文；-v maxms 采样周期阈值（毫秒）
#
# 本机（海贝 M500 / Android 14）实测格式：
#   1) 当前连接：以 "Connection Number:" 分段，段内有
#        "	 tv.danmaku.bili | WakeLockRefCount 0 | uid 10167 | cache size 0 ..."（uid 后空格）
#        "	 qma6100 Accelerometer Wakeup 0x0000000c | status: active | ..."
#   2) 事件行（Previous Registrations）：
#        "13:59:00 + 0x0000000c pid= 21845 uid= 10167 package=tv.danmaku.bili samplingPeriod=20000us ..."
#      （uid 后等号）采样周期只在这里。
#   Sensor List 段不带 active-count/selected，靠它算采样率不可行。
#
# 判据对齐 Android 官方档位（SENSOR_DELAY_*）：
#   NORMAL=200000us(5Hz)、UI≈60000~66667us(15Hz)、GAME=20000us(50Hz)、FASTEST=0us
#   → maxms=100 相当于「≥10Hz」，抓 GAME/UI 档，放过 NORMAL 档（计步、屏幕方向这类）
# 只认运动类传感器（加速度/陀螺/磁力/旋转/重力/线性加速度）：
#   计步、显著运动、静止检测、屏幕方向这些是 on-change/one-shot 事件型，
#   samplingPeriod 常写 0us，若一并算命中，健康类应用会被误伤。
# samplingPeriod=0us 出现在运动类传感器上意味着 FASTEST（不限速，最耗电），算命中。

# uid 取值：两种写法（"uid 10167" 与 "uid= 10167"）都要吃
function uidof(s,   t) {
  if (!match(s, /uid[^0-9]*[0-9]+/)) return 0
  t = substr(s, RSTART, RLENGTH); sub(/^[^0-9]*/, "", t)
  return t + 0
}

BEGIN { inconn = 0; MOTION = "Accelerometer|Gyroscope|Magnetometer|Rotation Vector|Gyroscope Uncalibrated|Gravity|Linear Acceleration" }
NR == 1 && $0 ~ /^Captured at:/ { next }

index($0, "Connection Number:") { inconn = 1; cur = 0; pkg = ""; next }

inconn && index($0, "|") && index($0, "uid") && !index($0, "0x") {
  cur = uidof($0)
  s = $0; sub(/^[ \t]+/, "", s); sub(/[ \t|].*/, "", s); pkg = s
  next
}

inconn && index($0, "status: active") {
  if (cur > 0) {
    live[cur] = 1
    livepkg[cur] = pkg
    if ($0 ~ MOTION) motion[cur] = 1
  }
  next
}

inconn && $0 ~ /^[0-9]+ (direct )?connections/ { inconn = 0 }

index($0, "samplingPeriod=") && index($0, "package=") {
  u = uidof($0)
  p = ""
  if (match($0, /package=[^ \t=]+/)) p = substr($0, RSTART + 8, RLENGTH - 8)
  per = 0
  if (match($0, /samplingPeriod=[0-9.]+us/)) per = substr($0, RSTART + 15, RLENGTH - 17) + 0
  if (u > 0 && p != "") { lastp[u] = p; lastper[u] = per }
}

END {
  for (u in live) {
    if (u + 0 < 10000) continue          # 系统 uid 不动
    if (!(u in motion)) continue         # 只处理运动类传感器
    if (!(u in lastper)) { print u; continue }   # 采样率查不到：按持有连接处理
    if (lastper[u] + 0 == 0) { print u; continue } # 0us＝FASTEST，最耗电
    if (lastper[u] + 0 <= maxms * 1000) print u
  }
}
