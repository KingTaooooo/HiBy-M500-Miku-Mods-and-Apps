#!/system/bin/sh
# M500 播放采样率采集 v1.10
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
# v1.6：修「背光读不到就整夜轮询」。背光节点 label 是 vendor_sysfs_graphics，
#       Magisk 域默认被 SELinux 拒（连 [ -r ] 都返回 false），原逻辑一路 return 1
#       判成「亮屏」，结果熄屏后仍然每 3~6 秒跑一次 dumpsys media.audio_flinger，
#       整夜不休眠。现在三路判定：背光节点 → dumpsys power 的 mWakefulness（5 秒缓存）
#       → 两路都拿不到时按「灭屏」处理（宁可停采样，也绝不整夜轮询）。
#       同时自带 sepolicy.rule，开机自动放开只读，重启不再失效。
# v1.7：MODDIR 改用 ${0%/*}，不再硬编码 /data/adb/modules/m500_audio_rate（官方要求）；
#       屏幕事件监听器的 read 变量本就不参与逻辑（只看有没有事件），加 shellcheck 豁免注释。
# 本脚本只读音频状态，不改任何音频参数。作者：KingTaooooo

MODDIR=${0%/*}
[ "$MODDIR" = "$0" ] && MODDIR=.
MODDIR=$(cd "$MODDIR" 2>/dev/null && pwd) || MODDIR=/data/adb/modules/m500_audio_rate
LOCK=$MODDIR/.running
PWR_TMP=/data/local/tmp/.m500_ar_pwr

# 单实例保护：重复启动直接退出
# v1.8：pid 文件不是唯一真相 —— 记录被覆盖或写失败时查不到活实例，会再起一份，
#   两份同时写 debug.m500.sr / 厂商采样率属性，闪屏且互相覆盖。pid 校验不通过时再扫 /proc 兜底。
# v1.10：判据改为"命令行整串完全相等"，并彻底删掉 cwd 兜底。v1.9 那版末尾正则匹配 +
#   cwd 兜底会把 Magisk 执行层的 shell（cwd 就是模块目录、命令行里有 service.sh）认成本模块实例，
#   结果开机后新实例直接 exit —— 模块目录在、日志像正常，实际采样早已停摆（静默失效）。
#   真实例的命令行恒整串等于  sh <绝对路径>（可带 busybox sh / /system/bin/sh 前缀）；
#   包装层 `sh -c "sh ..."` 归一化后整串不等，不会再被误认。
#   awk 里还必须同时排除 $2 == me：`_hit=$(ps|awk)` 的命令替换子 shell，命令行与守护进程
#   一字不差（Magisk 用 `busybox sh /路径` 起脚本），不排除就会把自家 fork 的子 shell
#   当成"已有实例"而 exit（实测命中 pid 正是这个子 shell，PPID=$$）。
_REAL="$MODDIR/service.sh"
_argv_of() { tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null; }
_is_mine() {
  case "$(_argv_of "$1")" in
    "sh $_REAL "|"busybox sh $_REAL "|"/system/bin/sh $_REAL ") return 0 ;;
  esac
  return 1
}
if [ -f "$LOCK" ]; then
  oldpid=$(cat "$LOCK" 2>/dev/null)
  [ "$oldpid" = "$$" ] && oldpid=
  if [ -n "$oldpid" ] && [ -d "/proc/$oldpid" ] && _is_mine "$oldpid"; then
    exit 0
  fi
  _hit=$(/system/bin/ps -A -o PID,PPID,ARGS 2>/dev/null | awk -v w="$MODDIR/service.sh" -v me="$$" '
    $1 ~ /^[0-9]+$/ && $1 != me && $2 != me {
      line = $0
      sub(/^[ \t]*[0-9]+[ \t]+[0-9]+[ \t]+/, "", line)
      if (line == "sh " w || line == "busybox sh " w || line == "/system/bin/sh " w) { print $1; exit }
    }')
  [ -n "$_hit" ] && exit 0
fi
echo $$ > "$LOCK" 2>/dev/null

RESETPROP=$(command -v resetprop 2>/dev/null)
if [ -z "$RESETPROP" ] && [ -x /data/adb/magisk/resetprop ]; then
  RESETPROP=/data/adb/magisk/resetprop
fi

last=""
lastthread=""
lastmode=""
PWR_T=0
PWR_S=""

# PowerManager 兜底：输出 Awake / Asleep / Dreaming / 空
pwr_state() {
  now=$(date +%s)
  if [ "$PWR_T" = "0" ] || [ $((now - PWR_T)) -ge 5 ]; then
    dumpsys power 2>/dev/null > "$PWR_TMP"
    PWR_S=$(sed -n 's/.*mWakefulness=\([A-Za-z]*\).*/\1/p' "$PWR_TMP" 2>/dev/null | head -1)
    rm -f "$PWR_TMP" 2>/dev/null
    PWR_T=$now
  fi
  echo "$PWR_S"
}

screen_off() {
  for f in /sys/class/backlight/panel0-backlight/brightness \
           /sys/class/leds/lcd-backlight/brightness; do
    if [ -r "$f" ]; then
      v=$(cat "$f" 2>/dev/null)
      [ -z "$v" ] && continue
      [ "$v" = "0" ] && return 0
      return 1
    fi
  done
  # 背光两路都不通（SELinux 拒绝或节点变化）：退回 PowerManager 状态
  case "$(pwr_state)" in
    Awake)   return 1 ;;
    Asleep|Dozing|Dreaming) return 0 ;;
    # 全拿不到：按灭屏处理。功能暂时不刷新，但绝不会整夜 3 秒一次 dumpsys
    *)       return 0 ;;
  esac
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
    # shellcheck disable=SC2034  # 只关心有没有事件，不读事件内容
    logcat -b events -s screen_toggled -T 1 2>/dev/null | while read -r ev; do
      kill -USR1 $$ 2>/dev/null
    done
    sleep 5
  done
}

trap ':' USR1
listen_screen &
LPID=$!
trap 'kill $LPID 2>/dev/null; rm -f "$LOCK" "$PWR_TMP" 2>/dev/null; exit 0' TERM INT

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
