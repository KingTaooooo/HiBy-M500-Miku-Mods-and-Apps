#!/system/bin/sh
# 待机取证探针：全程事件驱动，事件之间零唤醒，用来在拔线期间自动记下 suspend 增减
# 用法：nohup sh /data/local/tmp/idle_probe.sh >/dev/null 2>&1 &
LOG=/data/local/tmp/idle_probe.log
SS=/sys/power/suspend_stats
CHG=/sys/class/power_supply/mp2731-charger

st()   { cat $SS/success 2>/dev/null; }
fl()   { cat $SS/fail 2>/dev/null; }
lfd()  { cat $SS/last_failed_dev 2>/dev/null; }
cap()  { cat /sys/class/power_supply/cw2015/capacity 2>/dev/null; }
cur()  { cat $CHG/current_now 2>/dev/null; }
onl()  { cat $CHG/online 2>/dev/null; }
now()  { date '+%m-%d %H:%M:%S'; }
wake() { dumpsys power 2>/dev/null | grep -m1 -o 'mWakefulness=[A-Za-z]*'; }

wait_ev() { timeout 7200 logcat -b events -s battery_status 2>/dev/null | head -1 >/dev/null 2>&1; }

prev=$(onl)
echo "=== probe start $(now) online=$prev cap=$(cap) succ=$(st) fail=$(fl)" >> "$LOG"

while true; do
  wait_ev
  o=$(onl)
  [ "$o" = "$prev" ] && continue
  if [ "$o" = "0" ]; then
    echo "UNPLUG $(now) succ=$(st) fail=$(fl) cap=$(cap) $(wake)" >> "$LOG"
    t_unplug=$(date +%s)
    s_unplug=$(st); f_unplug=$(fl); c_unplug=$(cap)
  else
    echo "PLUG   $(now) succ=$(st) fail=$(fl) cap=$(cap) last_failed=$(lfd)" >> "$LOG"
    if [ -n "$t_unplug" ]; then
      t_now=$(date +%s)
      s_now=$(st); f_now=$(fl); c_now=$(cap)
      dur=$((t_now - t_unplug))
      echo "SPAN   ${dur}s  suspend_ok=$((s_now - s_unplug)) suspend_fail=$((f_now - f_unplug)) drop=$((c_unplug - c_now))%" >> "$LOG"
      unset t_unplug
    fi
  fi
  prev=$o
done
