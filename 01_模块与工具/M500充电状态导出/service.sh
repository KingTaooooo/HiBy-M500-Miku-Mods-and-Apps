#!/system/bin/sh
# 导出充电器物理在线状态给系统/界面层（事件驱动版 v5.6）
# 历史：
#  v1 每 2 秒轮询；v2 事件驱动但事件先到、sysfs 后更新，读到旧值；
#  v3 事件后等 300ms 再读，拔线那一下仍读到旧值 1；
#  v4 加 0.1s 常驻轮询——及时性够了，但实测代价极大：
#     9 小时里轮询子进程吃掉 17 分钟 CPU，且每 100ms 一次唤醒让 CPU 无法进入 suspend
#     （/sys/power/suspend_stats: success 3856 / fail 12791，last_failed_dev=alarmtimer），
#     整夜待机掉电 41%（3100mAh 掉 1271mAh）。
#  v5 改为纯事件驱动：只在 battery_status 事件后连读三次（50/150/400ms）覆盖 sysfs 落定窗口，
#     事件之间零唤醒；兜底降到 60 秒一次。及时性不比 v4 差（首读 50ms vs 最坏 100ms），耗电可忽略。
#  v5.5 增加 VBUS 导出（sys.m500.vbus），给电池状态防抖模块分辨满电停充与真拔线。
# 作者：KingTaooooo

TS=/sys/class/power_supply/tcpm-source-psy-7-0022/online
CH=/sys/class/power_supply/mp2731-charger/online
CW=/sys/class/power_supply/cw2015/status
VB=/sys/class/power_supply/tcpm-source-psy-7-0022/voltage_now

# v5.5：把适配器 VBUS 电压导出成 sys.m500.vbus（1=有 5V 供电 0=无）。
# 满电停充时充电 IC 会关断，mp2731 的 online 与 HAL 的 plugged 会掉 0 十几秒，
# 但适配器的 5V 一直在；真拔线 VBUS 立刻掉到 0。框架侧靠它分辨"满电停充"与"真拔线"，
# 不再把每 55~60 秒一次的停充循环当成充电器插入、反复弹充电动画。
vbus_refresh() {
  vb=$(cat "$VB" 2>/dev/null)
  if [ -n "$vb" ]; then
    if [ "$vb" -ge 4000000 ]; then vb=1; else vb=0; fi
    pb=$(getprop sys.m500.vbus)
    [ "$pb" = "$vb" ] || setprop sys.m500.vbus "$vb"
  fi
}

# v5.7：把电池充放电状态单独成函数，供"插电每秒循环"复用。
# 原来它只在 refresh() 里刷新，而 refresh() 只在 battery_status 事件后或 300 秒兜底时跑：
# 开机时若 cw2015 报的不是 Charging/Full，之后又没有插拔事件，属性会一直停在 0，
# 直到下一轮兜底（最长 5 分钟），框架侧据此误判"没在充电"。
batt_refresh() {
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

refresh() {
  v=$(cat "$TS" 2>/dev/null)
  [ -z "$v" ] && v=$(cat "$CH" 2>/dev/null)
  cur=$(getprop sys.m500.chg_online)
  case "$v" in
    1) [ "$cur" = "1" ] || setprop sys.m500.chg_online 1 ;;
    0) [ "$cur" = "0" ] || setprop sys.m500.chg_online 0 ;;
  esac
  batt_refresh
  # v5.5：把适配器 VBUS 电压也导出去（sys.m500.vbus，1=有 5V 供电 0=无）。
  # 满电停充时充电 IC 会关断，mp2731 的 online 与 HAL 的 plugged 会掉 0 十几秒，
  # 但适配器的 5V 一直在；真拔线 VBUS 立刻掉到 0。框架侧靠它分辨"满电停充"与"真拔线"，
  # 不再把每 55~60 秒一次的停充循环当成插电器插入、反复弹充电动画。
  vbus_refresh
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
    # shellcheck disable=SC2034 # 只判断有没有事件，不读内容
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

# 4) v5.6：插着电时每秒刷新一次 VBUS。
#    满电停充期间 HAL 的 plugged 会掉 0 十几秒，框架侧靠 vbus 判"是不是真拔了"，
#    而拔线当下就得把 vbus 刷成 0——只靠 battery_status 事件不够（框架侧按住 plugged 时
#    事件本来就少）。插着电时每秒一次唤醒不影响续航；拔线后 tcpm 的 online 立刻掉 0，
#    本循环随即退回 10 秒一次，不拖累待机。
(
  while true; do
    if [ "$(cat "$TS" 2>/dev/null)" = "1" ]; then
      vbus_refresh
      # v5.7：插着电时顺手同步电池充放电状态，每秒一次。
      # 这样"充电中/已充满 ⇄ 放电"的翻转不用等 battery_status 事件或 300 秒兜底，
      # 属性与 cw2015/status 最多差 1 秒；空闲不插电时这段不执行，不拖累待机。
      batt_refresh
      sleep 1
    else
      sleep 10
    fi
  done
) &
