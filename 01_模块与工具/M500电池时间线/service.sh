#!/system/bin/sh
# 电池事件时间线 v1.6
# 作者：KingTaooooo
# v1.3：锁文件改用 MODDIR=${0%/*} 定位，不再硬编码 /data/adb/modules/m500_battlog
#       （Magisk 官方要求用 MODDIR，模块 id 变更或目录搬迁后不会指向失效路径）。
#
# 设计要点
#  1) 只用 logcat -b events -s battery_status 做事件源：系统在"状态/插电类型/容量变化"时才写这条事件，
#     事件之间本进程完全睡眠，不会像 0.1s 轮询那样把 CPU 从 suspend 里拽出来（见 m500_chgstate 的历史教训）。
#  2) 事件到达后等 400ms 再读 sysfs：充电 IC 与 Type-C 控制器的 online 落定有几十毫秒到 1 秒的抖动窗口，
#     立刻读会拿到旧值。
#  3) 只写文本，单文件 256KB 轮转，长期挂着也不会无限长。

MODDIR=${0%/*}
[ "$MODDIR" = "$0" ] && MODDIR=.
MODDIR=$(cd "$MODDIR" 2>/dev/null && pwd) || MODDIR=/data/adb/modules/m500_battlog
DIR=/data/adb/m500logs
LOG="$DIR/电池时间线.log"
MAXSIZE=262144
LOCK="$MODDIR/.running"

# 单实例保护：手工启动过一次、开机又启动一次时，只留一份采集，避免同一事件写两行
# v1.4：pid 文件不是唯一真相 —— 记录被覆盖或写失败时查不到活实例，会再起一份，
#   两个采集器写同一个日志，同一次插拔写成两行。pid 校验不通过时再扫 /proc 兜底。
# v1.6：判据改为"命令行整串完全相等"，并彻底删掉 cwd 兜底。v1.5 的末尾正则 + cwd 兜底会把
#   Magisk 执行层的 shell（cwd 就是模块目录、命令行含 service.sh）认成本模块实例，开机后
#   新实例直接 exit —— 目录在、说明在，实际一条事件都不采（静默失效）。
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
trap 'rm -f "$LOCK"; exit 0' TERM INT

mkdir -p "$DIR" 2>/dev/null

[ -f "$LOG" ] || printf '# M500 电池事件时间线（插拔 / 充放电状态 / 容量变化；事件驱动，空闲零唤醒）\n# 字段：时间 事件 状态 health present plugged 容量 电压 温度 充电器在线 电流\n' > "$LOG"

status_cn() {
  case "$1" in
    1) echo "未知" ;;
    2) echo "充电中" ;;
    3) echo "放电" ;;
    4) echo "未充电" ;;
    5) echo "已充满" ;;
    *) echo "状态$1" ;;
  esac
}

plug_cn() {
  case "$1" in
    0) echo "未插" ;;
    1) echo "AC" ;;
    2) echo "USB" ;;
    3) echo "无线" ;;
    4) echo "底座" ;;
    *) echo "插电$1" ;;
  esac
}

rotate() {
  size=$(wc -c < "$LOG" 2>/dev/null)
  [ -z "$size" ] && return
  if [ "$size" -gt "$MAXSIZE" ]; then
    cp -f "$LOG" "$DIR/电池时间线.log.1" 2>/dev/null
    printf '# M500 电池事件时间线（已轮转，旧内容见 .log.1）\n' > "$LOG"
  fi
}

# 主循环：logcat 退出（缓冲满、被清理）就 5 秒后重来，不会因为一次断流永久失效
# -T 1：只从最近 1 秒开始跟，避免启动时把事件缓冲区里的历史插拔全部重放、写成当前时间的假记录
while true; do
  logcat -b events -s battery_status -T 1 2>/dev/null | while IFS= read -r line; do
    case "$line" in
      *battery_status:*) ;;
      *) continue ;;
    esac

    csv=$(echo "$line" | sed -n 's/.*\[\([^]]*\)\].*/\1/p')
    [ -z "$csv" ] && continue
    st=$(echo "$csv" | cut -d, -f1)
    he=$(echo "$csv" | cut -d, -f2)
    pr=$(echo "$csv" | cut -d, -f3)
    pl=$(echo "$csv" | cut -d, -f4)
    tech=$(echo "$csv" | cut -d, -f5)

    sleep 0.4

    online=$(cat /sys/class/power_supply/tcpm-source-psy-7-0022/online 2>/dev/null)
    [ -z "$online" ] && online=$(cat /sys/class/power_supply/mp2731-charger/online 2>/dev/null)
    [ -z "$online" ] && online="?"

    cap=$(cat /sys/class/power_supply/cw2015/capacity 2>/dev/null)
    [ -z "$cap" ] && cap="?"

    uvol=$(cat /sys/class/power_supply/cw2015/voltage_now 2>/dev/null)
    if [ -n "$uvol" ] && [ "$uvol" -gt 0 ] 2>/dev/null; then
      v=$(awk -v x="$uvol" 'BEGIN{printf "%.2f", x/1000000}')
    else
      v="?"
    fi

    utmp=$(cat /sys/class/power_supply/cw2015/temp 2>/dev/null)
    if [ -n "$utmp" ]; then
      t=$(awk -v x="$utmp" 'BEGIN{printf "%.1f", x/10}')
    else
      t="?"
    fi

    cur=$(cat /sys/class/power_supply/mp2731-charger/current_now 2>/dev/null)
    if [ -n "$cur" ]; then
      ma=$(awk -v x="$cur" 'BEGIN{printf "%.0f", x/1000}')
    else
      ma="?"
    fi

    ts=$(date '+%Y-%m-%d %H:%M:%S')

    # 事件标签：插拔看 plugged 字段，其余状态变化按状态描述
    if [ "$pl" = "0" ]; then
      ev="拔线"
    else
      ev="插线"
    fi

    echo "$ts $ev 状态=$(status_cn "$st")($st) health=$he present=$pr plugged=$(plug_cn "$pl")($pl) 容量=${cap}% 电压=${v}V 温度=${t}℃ 充电器在线=$online 电流=${ma}mA $tech" >> "$LOG"
    rotate
  done
  sleep 5
done
