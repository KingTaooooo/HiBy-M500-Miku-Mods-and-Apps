#!/system/bin/sh
# 导出充电器物理在线状态给系统/界面层（事件驱动版 v5.4）
# 历史：
#  v1 每 2 秒轮询；v2 事件驱动但事件先到、sysfs 后更新，读到旧值；
#  v3 事件后等 300ms 再读，拔线那一下仍读到旧值 1；
#  v4 加 0.1s 常驻轮询——及时性够了，但实测代价极大：
#     9 小时里轮询子进程吃掉 17 分钟 CPU，且每 100ms 一次唤醒让 CPU 无法进入 suspend
#     （/sys/power/suspend_stats: success 3856 / fail 12791，last_failed_dev=alarmtimer），
#     整夜待机掉电 41%（3100mAh 掉 1271mAh）。
#  v5 改为纯事件驱动：只在 battery_status 事件后连读三次（50/150/400ms）覆盖 sysfs 落定窗口，
#     事件之间零唤醒；兜底降到 60 秒一次。及时性不比 v4 差（首读 50ms vs 最坏 100ms），耗电可忽略。
# 作者：KingTaooooo

TS=/sys/class/power_supply/tcpm-source-psy-7-0022/online
CH=/sys/class/power_supply/mp2731-charger/online
CW=/sys/class/power_supply/cw2015/status

refresh() {
  v=$(cat "$TS" 2>/dev/null)
  [ -z "$v" ] && v=$(cat "$CH" 2>/dev/null)
  cur=$(getprop sys.m500.chg_online)
  case "$v" in
    1) [ "$cur" = "1" ] || setprop sys.m500.chg_online 1 ;;
    0) [ "$cur" = "0" ] || setprop sys.m500.chg_online 0 ;;
  esac
  # v5.4：把电池自己的充放电状态也导出去（sys.m500.batt_charging）。
  # 充电 IC 的 online 在插入/拔出瞬间会晚落定，电池状态翻得更干脆，
  # 框架侧用它判"到底在不在充"，不必等 tcpm 落定。
  s=$(cat "$CW" 2>/dev/null)
  case "$s" in
    Charging*|Full*) bc=1 ;;
    Discharging*|Not*) bc=0 ;;
    *) bc= ;;
  esac
  if [ -n "$bc" ]; then
    cb=$(getprop sys.m500.batt_charging)
    [ "$cb" = "$bc" ] || setprop sys.m500.batt_charging "$bc"
  fi
}

refresh

# 2) 事件驱动 + 短 burst
#    实测拔线瞬间 Type-C 状态切换要 1~2 分钟才落定（09:03:21 拔线，tcpm/charger 的 online
#    到 09:05:24 才翻 0），只在 400ms 内连读三次会全部读到旧值 1，属性滞后两分钟。
#    v5.2 改成 50ms→150ms→400ms→1.2s→3s 递增重试，一旦读到与事件前的值不同就提前收工，
#    仍然只在事件后醒来，事件之间零唤醒。
# v5.3：事件监听加重连。原来只起一次 logcat，一旦它断流（事件缓冲区被清、被系统回收、
#   读管道出错），事件驱动就永久失效，只剩 300 秒兜底在跑，插拔后属性最多滞后 5 分钟，
#   而进程还在、什么错都不报。现在 logcat 退出就 5 秒后重来；-T 1 只跟最近 1 秒，
#   避免重连时把缓冲区里的历史插拔当成本次事件重放。
(
  while true; do
    logcat -b events -s battery_status -T 1 2>/dev/null | while read -r line; do
      prev=$(getprop sys.m500.chg_online)
      for d in 0.05 0.15 0.4 1.2 3; do
        sleep "$d"
        refresh
        [ "$(getprop sys.m500.chg_online)" != "$prev" ] && break
      done
    done
    sleep 5
  done
) &

# 3) 兜底：300 秒一次，防事件丢失或 logcat 异常退出
#    60 秒兜底一晚仍有 540 次唤醒，会把 suspend 切成 60 秒一段；插拔属性只靠事件就够
while true; do
  sleep 300
  refresh
done
