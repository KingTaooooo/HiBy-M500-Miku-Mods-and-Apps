#!/system/bin/sh
# M500 播放采样率采集 v1.5
# 写入 debug.m500.sr      : 当前输出采样率，如 44.1k / 48k / 96k / 192k
#      debug.m500.srthread: 输出线程名，如 AudioOut_85
#      debug.m500.srmode  : direct=直通（DIRECT 通道） / mixer=混音（MIXER 通道）
# 写入 vendor.audio.hiby.hw.sample_rate : 原始 Hz（如 44100），供海贝官方状态栏控件
#      hibybar.SamplingText 显示；该属性没在 property_contexts 里声明，只能用 resetprop 写。
# 取值规则：优先采信 DIRECT 线程；没有活跃 DIRECT 时才取采样率最高的活跃 MIXER 线程。
# v1.3：额外把 Hz 写进厂商属性，让桌面状态栏用官方控件显示采样率。
# v1.4：熄屏不再每 10 秒轮询，改为阻塞等 screen_toggled 事件。
# v1.5：修 v1.4 的进程泄漏——原来每次等待都起一个 `timeout 86400 logcat | head -1`，
#       head 收到事件就退出，但 logcat 卡在 poll() 里不写数据、收不到 EPIPE，
#       一直挂到 24 小时超时才死；熄屏几次就叠出十几个常驻 logcat。
#       现在整脚本只起一个常驻 logcat 监听器，事件到来时给主进程发 USR1，
#       主进程靠 `wait` 被打断立刻醒来：熄屏零周期唤醒、零进程堆积。
#       同时加单实例锁，避免服务被重复启动后两个循环互相覆盖属性。
# 本脚本只读音频状态，不改任何音频参数。作者：KingTaooooo

MODDIR=/data/adb/modules/m500_audio_rate
LOCK=$MODDIR/.running

# 单实例保护：重复启动直接退出
if [ -f "$LOCK" ]; then
  oldpid=$(cat "$LOCK" 2>/dev/null)
  if [ -n "$oldpid" ] && [ -d "/proc/$oldpid" ] && grep -q "audio_rate" "/proc/$oldpid/cmdline" 2>/dev/null; then
    exit 0
  fi
fi
echo $$ > "$LOCK" 2>/dev/null

RESETPROP=$(command -v resetprop 2>/dev/null)
if [ -z "$RESETPROP" ] && [ -x /data/adb/magisk/resetprop ]; then
  RESETPROP=/data/adb/magisk/resetprop
fi

last=""
lastthread=""
lastmode=""

screen_off() {
  for f in /sys/class/backlight/panel0-backlight/brightness \
           /sys/class/leds/lcd-backlight/brightness; do
    if [ -r "$f" ]; then
      v=$(cat "$f" 2>/dev/null)
      [ "$v" = "0" ] && return 0
      return 1
    fi
  done
  return 1
}

# 采样一次并写属性；返回 0 表示有活跃输出
sample_once() {
  out=$(dumpsys media.audio_flinger 2>/dev/null | awk '
    /^Output thread/ {
      st = ""; rate = "";
      name = $0;
      sub(/.*name /, "", name);
      sub(/,.*/, "", name);
      if ($0 ~ /\(DIRECT\)/) type = "DIRECT";
      else if ($0 ~ /\(MIXER\)/) type = "MIXER";
      else if ($0 ~ /\(OFFLOAD\)/) type = "OFFLOAD";
      else if ($0 ~ /\(MMAP\)/) type = "MMAP";
      else type = "OTHER";
      next
    }
    /^  Standby:/ { st = $2; next }
    /^  Sample rate:/ {
      rate = $3;
      if (st == "no" && rate + 0 > 0) print rate "\t" name "\t" type;
      next
    }
  ')

  best=0
  bestname=""
  besttype=""
  bestk=-1
  if [ -n "$out" ]; then
    while IFS="	" read -r r n t; do
      [ -z "$r" ] && continue
      k=0
      [ "$t" = "DIRECT" ] && k=1
      if [ "$k" -gt "$bestk" ] || { [ "$k" -eq "$bestk" ] && [ "$r" -gt "$best" ]; }; then
        bestk=$k
        best=$r
        bestname=$n
        besttype=$t
      fi
    done <<EOF
$out
EOF
  fi

  if [ "$best" -gt 0 ] 2>/dev/null; then
    label=$(awk -v r="$best" 'BEGIN { if (r % 1000 == 0) printf "%dk", r / 1000; else printf "%.1fk", r / 1000 }')
    mode="mixer"
    [ "$besttype" = "DIRECT" ] && mode="direct"
    if [ "$label" != "$last" ] || [ "$bestname" != "$lastthread" ] || [ "$mode" != "$lastmode" ]; then
      setprop debug.m500.sr "$label"
      setprop debug.m500.srthread "$bestname"
      setprop debug.m500.srmode "$mode"
      [ -n "$RESETPROP" ] && "$RESETPROP" vendor.audio.hiby.hw.sample_rate "$best"
      last="$label"
      lastthread="$bestname"
      lastmode="$mode"
    fi
    return 0
  fi

  if [ -n "$last" ] || [ -n "$lastthread" ] || [ -n "$lastmode" ]; then
    setprop debug.m500.sr ""
    setprop debug.m500.srthread ""
    setprop debug.m500.srmode ""
    [ -n "$RESETPROP" ] && "$RESETPROP" --delete vendor.audio.hiby.hw.sample_rate
    last=""
    lastthread=""
    lastmode=""
  fi
  return 1
}

# 常驻监听器：整条 logcat 只起一次，有事件就把主进程的 wait 打断。
# logcat 断流 5 秒后自动重连。
listen_screen() {
  while true; do
    # -T 1：只从最近 1 秒开始跟，避免启动时把缓冲区里的历史事件全部重放
    logcat -b events -s screen_toggled -T 1 2>/dev/null | while read -r ev; do
      kill -USR1 $$ 2>/dev/null
    done
    sleep 5
  done
}

trap ':' USR1
listen_screen &
LPID=$!
trap 'kill $LPID 2>/dev/null; rm -f "$LOCK"; exit 0' TERM INT

while true; do
  if screen_off; then
    # 熄屏：300 秒兜底一次（防监听器异常），正常情况由 USR1 立即打断，不做周期唤醒
    sleep 300 &
    spid=$!
    wait $spid 2>/dev/null
    kill $spid 2>/dev/null
    # screen_toggled 事件比背光节点翻转早几十到几百毫秒，醒来后连查几秒，
    # 避免"看到屏幕还没亮又睡回去、然后一直等下一个事件"（v1.5 的实测坑）
    i=0
    while [ "$i" -lt 12 ]; do
      screen_off || break
      sleep 0.5
      i=$((i+1))
    done
    continue
  fi

  if sample_once; then
    sleep 3
  else
    sleep 6
  fi
done
