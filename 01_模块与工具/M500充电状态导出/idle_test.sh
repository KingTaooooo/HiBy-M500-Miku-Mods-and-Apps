#!/system/bin/sh
# 待机耗电短窗测量：拔线(online 1->0)记 T0，插线(0->1)记 T1，全程不产生周期性唤醒
LOG=/data/local/tmp/idle_test.log
TS=/sys/class/power_supply/tcpm-source-psy-7-0022/online

snap() {
  # shellcheck disable=SC2129 # 诊断脚本逐行追加，方便人直接看
  echo "== $1 $(date '+%m-%d %H:%M:%S')" >> $LOG
  echo "online=$(cat $TS 2>/dev/null)" >> $LOG
  echo "cap=$(cat /sys/class/power_supply/cw2015/capacity 2>/dev/null)" >> $LOG
  echo "succ=$(cat /sys/power/suspend_stats/success 2>/dev/null) fail=$(cat /sys/power/suspend_stats/fail 2>/dev/null)" >> $LOG
  echo "cpu=$(head -1 /proc/stat)" >> $LOG
  echo "uptime=$(cat /proc/uptime)" >> $LOG
}

: > $LOG
last=$(cat $TS 2>/dev/null)
snap "START(last=$last)"

# shellcheck disable=SC2034 # 只判断有没有事件，不读内容
logcat -b events -s battery_status 2>/dev/null | while read -r line; do
  sleep 0.3
  on=$(cat $TS 2>/dev/null)
  if [ "$on" != "$last" ]; then
    if [ "$on" = "0" ]; then snap "UNPLUG"; else snap "PLUG"; fi
    last=$on
  fi
done
