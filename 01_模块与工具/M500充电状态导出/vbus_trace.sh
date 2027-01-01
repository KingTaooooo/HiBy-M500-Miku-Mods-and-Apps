#!/system/bin/sh
# M500 供电丢失现场记录（事件驱动，仅 battery_status 事件后快照一次，空闲零唤醒）
TS=/sys/class/power_supply/tcpm-source-psy-7-0022/online
CH=/sys/class/power_supply/mp2731-charger
LOG=/data/local/tmp/vbus_trace.log
last=""

snap() {
  on=$(cat $TS 2>/dev/null); [ -z "$on" ] && on=$(cat $CH/online 2>/dev/null)
  cur=$(cat $CH/current_now 2>/dev/null)
  st=$(cat $CH/status 2>/dev/null)
  cap=$(cat /sys/class/power_supply/cw2015/capacity 2>/dev/null)
  echo "$(date '+%m-%d %H:%M:%S') on=$on cur=$cur st=$st cap=$cap" >> $LOG
  if [ -n "$last" ] && [ "$on" != "$last" ]; then
    echo "---- online $last -> $on : dmesg tail ----" >> $LOG
    dmesg 2>/dev/null | tail -40 >> $LOG
  fi
  last=$on
}

snap
# shellcheck disable=SC2034 # 只判断有没有事件，不读内容
logcat -b events -s battery_status 2>/dev/null | while read -r line; do
  sleep 0.3
  snap
done
