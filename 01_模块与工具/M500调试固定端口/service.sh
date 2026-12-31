#!/system/bin/sh
# adbd 固定 TCP 5555 的自愈守护 v1.1
# 作者：KingTaooooo
#
# 为什么需要守护：
#   post-fs-data 只在开机那一刻 setprop 一次。之后出现下面任一情况，5555 就静默消失——
#   属性看着对、电脑 connect 直接被拒，界面上没有任何报错：
#     1) init 重启 adbd（USB 配置切换、system_server 重启、开发者选项被碰过）；
#     2) 有人执行 setprop service.adb.tcp.port -1（关无线调试的常用命令）；
#     3) adbd 起来时属性还没落地，只监听了 USB。
# 做法：60 秒一次极轻量自检（两次 getprop + 一次 pidof + 读 /proc/net/tcp 的 LISTEN 位），
#   一切正常时零写盘、零 logcat、零 dumpsys；只有异常才动作并记一行日志。
# 判据：5555 的 LISTEN 在 /proc/net/tcp{,6} 里是 "...:15B3 ... 0A"（0A=LISTEN），
#   ESTABLISHED 是 01。只认 0A，避免把"连接残影"当成端口在听。

MODDIR=${0%/*}
LOG="$MODDIR/adbtcp.log"
LOCK="$MODDIR/.running"

# 单实例保护：判据为命令行整串完全相等 + 排除父进程与它 fork 的命令替换子 shell，
# 不做 cwd 兜底（cwd 会把 Magisk 执行层 shell 认成本实例，见 magisk-daemon-single-instance.md）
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

log() { echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"; }
[ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null)" -gt 65536 ] && mv -f "$LOG" "$LOG.1"

listening() {
  for f in /proc/net/tcp /proc/net/tcp6; do
    [ -r "$f" ] || continue
    awk 'NR>1 && $4=="0A" { n=split($2,a,":"); if (a[n]=="15b3"||a[n]=="15B3") { hit=1; exit } } END { exit hit?0:1 }' "$f" && return 0
  done
  return 1
}

# 开机先补一次属性：post-fs-data 万一没跑到，也不至于整机没有 5555
[ "$(getprop service.adb.tcp.port)" = "5555" ] || setprop service.adb.tcp.port 5555
if listening; then
  log "启动 v1.1（5555 已在监听）"
else
  log "启动 v1.1（5555 未监听，重启 adbd）"
  stop adbd 2>/dev/null; sleep 1; start adbd 2>/dev/null
fi

while true; do
  sleep 60
  # 一轮内把两件事都处理掉：只改属性不会让正在跑的 adbd 重新监听，
  # 必须紧接着确认端口；上一版在这里 continue 会白等一轮（实测多花 60 秒）。
  p=$(getprop service.adb.tcp.port)
  if [ "$p" != "5555" ]; then
    setprop service.adb.tcp.port 5555
    log "属性被改成 ${p:--}，已重置 5555"
  fi
  if ! pidof adbd >/dev/null 2>&1; then
    start adbd 2>/dev/null
    log "adbd 不在，已 start adbd"
    continue
  fi
  if ! listening; then
    setprop service.adb.tcp.port 5555
    stop adbd 2>/dev/null
    sleep 1
    start adbd 2>/dev/null
    log "5555 未监听（属性对但端口没听），已重启 adbd"
  fi
done
