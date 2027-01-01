#!/system/bin/sh
# M500 后台耗电管控（仿小米 PowerKeeper 判据）v2.0
# R1：灭屏状态下，第三方应用仍以高频采样持有传感器（设备指纹采集类 SDK 的典型行为）
# 处置分级：限制后台运行 -> 强制停止（最后一级需显式开启）
# 省电设计：只在灭屏时做检测；亮屏时只在有待恢复项时才查前台；检测周期默认 300 秒
# v1.3：开机固化 Doze（ROM 的 config_enableAutoPowerModes=false，重启后开关会回退）
# v1.4：四处修正
#   1) screen_off 原来只认背光节点，SELinux 拒读时恒判「亮屏」→ 熄屏后永不扫描，
#      模块静默失效。改为背光 → dumpsys power 兜底（5 秒缓存）；两路都拿不到时
#      仍按「亮屏」处理（这里故意和 net-sleep 相反：误判成灭屏会去限制前台应用，
#      误判成亮屏最多是不干活，宁可不动手）。自带 sepolicy.rule 开机放开只读。
#   2) restore_fg 只把 appops 恢复 allow，没把待机桶收回。
#   3) 计数原来无上限，同一应用会一路累加到 12/15/20 刷满日志。现在到阈值就清零重启一轮。
#   4) fg_pkg 不再用 grep -m1（提前关管道会让 dumpsys 报 Broken pipe，还把整份输出丢掉）。
# v1.5：删掉「待机桶」这一级处置。实测这台 ROM 的 `am set-standby-bucket` 是空转的——
#      working_set / frequent / rare / restricted / active 挨个设完读回全是 5，连设进
#      restricted 都不可验证；原来那级「待机桶设为 restricted」等于每次都写一行假日志。
#      现在两级都落在能读回验证的 appops 上：STEP1 限后台、STEP2 强制停止；
#      每次处置后读回 op 值再写日志，读不回就如实写「失败」。
# v1.6：补「白名单自愈」。v1.4 及更早把抖音设成过 RUN_ANY_IN_BACKGROUND ignore，
#      v1.5 只保证「不再限制白名单」，不会主动恢复旧账，于是抖音一直卡在 ignore
#      （2026-12-29 被自检 App 抓出来：白名单里但读回 ignore，熄屏照样断后台）。
#      现在启动时把白名单逐个读回，凡是被设成 ignore 的一律恢复 allow 并记日志，
#      读回确认后才算成，不再依赖「用户打开一次应用」这条不确定的路径。
# 作者：KingTaooooo

# v1.8：视频类不再永久豁免。B 站（数盟 SDK）实测在熄屏后台以 50Hz 持加速度计+磁力计，
#   让 ADSP 每秒 155 次中断、每次 suspend 都被 smp2p-sleepstate 打断；旧版把视频类写进
#   白名单，这条判据对它永远不生效。现在白名单只留纯音频，视频类用「正在播放就跳过」
#   兜底；ALLOW_KILL=1 + STEP2=3，三轮回仍在后台高频持有就强制停止。
#   配套两条防误伤：被限过的应用一旦正在播放就立刻撤销（restore_playing）；
#   单实例锁，手工重启不会跑出两个实例。

# v1.9：提前首轮处置。2026-12-30 在小米 2505APX7BC（HyperOS 4.0）实测同款数盟 SDK 行为：
#   B 站前台注册 8 个传感器、20ms（50Hz），锁屏（14:28:03）后 61 秒（14:29:04）就被
#   am_kill 掉三个进程，原因是 LockScreenClean（锁屏清理），appops 一直是 allow、也没走
#   sensorsControl。它的动作不是「限频」而是「锁屏后一分钟直接清掉」。
#   旧版把这事拖到 5 分钟首扫 + STEP1(2 轮)+STEP2(3 轮) ≈ 15 分钟，白耗 14 分钟电。
#   现在熄屏会话的第一轮先等 FIRST_DELAY 秒（默认 90），此后同一会话里每个应用第一次被点名
#   就一次到位（限后台 + 强制停止）；SEEN 记录本会话已处置的包，熄屏会话开始即清空。
#   不靠「观测到亮→灭转换」判定首轮：守护灭屏时睡 INTERVAL 秒，用户亮屏不足 300 秒的那次
#   转换根本观测不到，首轮就永远不触发（本条实测踩过）。FIRST_HIT_FAST=0 可退回 v1.8 分档。
#   判据本身不放宽：仍要「非前台、非白名单、没在播放、持 ≥10Hz 运动类传感器」。

MODDIR=${0%/*}
CONF="$MODDIR/pk.conf"
LOG="$MODDIR/pk.log"
STATE="$MODDIR/pk.state"
MAP="$MODDIR/uidmap.txt"
DZTMP="$MODDIR/.dztmp"
GUARD="$MODDIR/pk_guard.state"
WINTMP="/data/local/tmp/.m500_pk_win"
PWR_TMP="/data/local/tmp/.m500_pk_pwr"
PLAY_TMP="/data/local/tmp/.m500_pk_play"

DRY_RUN=1
ALLOW_KILL=0
SENSOR_MS_MAX=100
INTERVAL=300
# v1.9：熄屏后多久做「首轮快速处置」（秒）。小米实测是锁屏后 61 秒清后台，这里取 90 秒留点余量
FIRST_DELAY=90
STEP1=2
STEP2=4
# v1.8：白名单只留「纯音频」应用（后台放歌是核心用途）。视频/短视频不再永久豁免，
#   改成「正在播放（PLAYING/BUFFERING）时跳过」，见 is_playing()。
WHITELIST="com.hiby.music com.netease.cloudmusic com.apple.android.music com.tencent.qqmusic com.kugou.android com.ximalaya.ting.android"
# 1=正在播放的包一律跳过（替代把视频类写进白名单）
PLAY_SKIP=1

# shellcheck disable=SC1090 # 配置路径在模块目录下运行时拼出，故意动态 source
[ -f "$CONF" ] && . "$CONF"

logl() { echo "$(date "+%m-%d %H:%M:%S") $*" >> "$LOG"; }

spin() {
  sz=$(wc -c < "$LOG" 2>/dev/null)
  [ -n "$sz" ] && [ "$sz" -gt 131072 ] && mv -f "$LOG" "$LOG.1"
}

PWR_T=0
PWR_S=""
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
  for f in /sys/class/backlight/panel0-backlight/brightness /sys/class/leds/lcd-backlight/brightness; do
    if [ -r "$f" ]; then
      v=$(cat "$f" 2>/dev/null)
      [ -z "$v" ] && continue
      [ "$v" = "0" ] && return 0
      return 1
    fi
  done
  case "$(pwr_state)" in
    Asleep|Dozing|Dreaming) return 0 ;;
    *)                      return 1 ;;
  esac
}

# 开机把 Doze 打开。系统配置里 config_enableAutoPowerModes=false，不执行就永远进不了 Doze
ensure_doze() {
  i=0
  while [ "$i" -lt 8 ]; do
    dumpsys deviceidle 2>/dev/null > "$DZTMP"
    if grep -q "mLightEnabled=true" "$DZTMP" 2>/dev/null && grep -q "mDeepEnabled=true" "$DZTMP" 2>/dev/null; then
      logl "Doze 已启用（浅睡+深睡）"
      rm -f "$DZTMP"
      return 0
    fi
    dumpsys deviceidle enable all 2>/dev/null
    i=$((i+1))
    sleep 3
  done
  logl "Doze 开启失败：重试 $i 次后仍为 false"
  rm -f "$DZTMP"
  return 1
}

# 开机把 Doze 常量按努比亚 Z80U 那组收紧（v2.0）。2026-12-30 现场对照：
#   M500 出厂 inactive_to=30m、idle_after_inactive_to=30m、sensing_to=4m、motion_inactive_to=10m，
#   Z80U 是 15s / 15s / 15s / 30s，于是熄屏十几秒就进深睡，而 M500 要等半小时。
#   写的是 device_config（存 /data/system，重启保留、system_server 监听到变化立刻重算常量）；
#   settings global device_idle_constants 那条本机实测重启会被重置，不能用。
#   只改「进入时机」与浅睡上限，深睡节奏（idle_to / max_idle_to / min_time_to_alarm）保持原样。
ensure_doze_constants() {
  [ "${DOZE_NUBIA:-1}" = "1" ] || { logl "Doze 常量：配置关闭（DOZE_NUBIA=0），按出厂节奏"; return 0; }
  ok=0
  total=0
  for kv in "inactive_to 15000" "idle_after_inactive_to 15000" "sensing_to 15000" \
            "locating_to 15000" "motion_inactive_to 30000" "light_max_idle_to 1800000" \
            "light_idle_increase_linearly true" "light_idle_linear_increase_factor_ms 300000"; do
    k=${kv%% *}
    v=${kv#* }
    total=$((total+1))
    cur=$(device_config get device_idle "$k" 2>/dev/null)
    if [ "$cur" != "$v" ]; then
      device_config put device_idle "$k" "$v" 2>/dev/null
      cur=$(device_config get device_idle "$k" 2>/dev/null)
    fi
    [ "$cur" = "$v" ] && ok=$((ok+1))
  done
  # 二次对账：键里有值不等于 DeviceIdleController 用上了，以 dumpsys 的生效值为准
  eff=0
  dumpsys deviceidle 2>/dev/null > "$DZTMP"
  if grep -q "inactive_to=+15s0ms" "$DZTMP" 2>/dev/null \
     && grep -q "idle_after_inactive_to=+15s0ms" "$DZTMP" 2>/dev/null \
     && grep -q "light_max_idle_to=+30m0s0ms" "$DZTMP" 2>/dev/null; then
    eff=1
  fi
  rm -f "$DZTMP" 2>/dev/null
  if [ "$ok" = "$total" ] && [ "$eff" = "1" ]; then
    logl "Doze 常量已按 Z80U 收紧：熄屏 15s 判不活跃、15s 后进深睡（读回 $ok/$total，dumpsys 生效确认）"
    return 0
  fi
  logl "Doze 常量未完全生效：读回 $ok/$total，dumpsys 生效=$eff（下次开机再试）"
  return 1
}

build_map() {
  : > "$MAP"
  cmd package list packages -U 2>/dev/null | sed -n "s/^package:\([^ ]*\) uid:\([0-9]*\)$/\2 \1/p" >> "$MAP"
}

pkg_of() {
  [ -s "$MAP" ] || build_map
  cat "$MAP" 2>/dev/null | awk -v u="$1" '$1==u {print $2; exit}'
}

in_list() {
  for w in $WHITELIST; do [ "$w" = "$1" ] && return 0; done
  return 1
}

fg_pkg() {
  dumpsys window 2>/dev/null > "$WINTMP"
  sed -n '/mCurrentFocus/p' "$WINTMP" 2>/dev/null \
    | sed -n 's/.* u0 \([a-zA-Z0-9_.]*\)\/.*/\1/p' | head -1
  rm -f "$WINTMP" 2>/dev/null
}

# 计数自增。awk 读不到文件时 END 不执行，必须用 cat 管道喂空输入，否则首次写入会丢
bump() {
  c=$(cat "$STATE" 2>/dev/null | awk -v p="$1" '$1==p {print $2}')
  [ -z "$c" ] && c=0
  c=$((c+1))
  cat "$STATE" 2>/dev/null | awk -v p="$1" -v n="$c" '$1==p {found=1; print p, n; next} {print} END {if (!found) print p, n}' > "$STATE.tmp"
  mv -f "$STATE.tmp" "$STATE"
  echo "$c"
}

reset_pkg() {
  cat "$STATE" 2>/dev/null | awk -v p="$1" '$1!=p {print}' > "$STATE.tmp"
  mv -f "$STATE.tmp" "$STATE"
}

# 仅在本级阈值恰好达成时动作一次，之后不重复下发命令。
# 每一级都「设完读回再写日志」——这台 ROM 上有命令返回成功但实际没执行的情况
# （am set-standby-bucket 全线空转），不读回就等于谎报。
do_action() {
  pkg="$1"; cnt="$2"
  if [ "$STEP2" -gt 0 ] && [ "$cnt" -eq "$STEP2" ]; then
    if [ "$DRY_RUN" = "1" ]; then logl "[dry] 应强制停止 $pkg（第 $cnt 次）"; return; fi
    if [ "$ALLOW_KILL" != "1" ]; then
      logl "$pkg 已达强制停止阈值（第 $cnt 次），但 ALLOW_KILL=0，不执行"
      return
    fi
    am force-stop "$pkg" 2>/dev/null
    logl "强制停止 $pkg（第 $cnt 次）"
    reset_pkg "$pkg"
    return
  fi
  if [ "$STEP1" -gt 0 ] && [ "$cnt" -eq "$STEP1" ]; then
    if [ "$DRY_RUN" = "1" ]; then logl "[dry] 应限制后台运行 $pkg（第 $cnt 次）"; return; fi
    cmd appops set "$pkg" RUN_ANY_IN_BACKGROUND ignore 2>/dev/null
    got=$(cmd appops get "$pkg" RUN_ANY_IN_BACKGROUND 2>/dev/null | tr -d '\n')
    case "$got" in
      *ignore*) logl "限制后台运行 $pkg（第 $cnt 次，读回 ignore）" ;;
      *)        logl "限制后台运行 $pkg 未成功：读回 ${got:-空}（本机可能不接受该 op）" ;;
    esac
    return
  fi
}

# v1.9：首轮直落最强一级。走到这里说明判据已经确认「非前台、非白名单、没在播放、
#   灭屏 FIRST_DELAY 秒后仍以 ≥10Hz 持运动类传感器」——这种应用继续留在后台只会
#   每秒几十次唤醒 ADSP，一次到位比拖三轮回省十几分钟电。仍受 ALLOW_KILL 门控。
fast_action() {
  pkg="$1"
  if [ "$DRY_RUN" = "1" ]; then logl "[dry] 首轮应直接限制后台并强制停止 $pkg"; return; fi
  cmd appops set "$pkg" RUN_ANY_IN_BACKGROUND ignore 2>/dev/null
  got=$(cmd appops get "$pkg" RUN_ANY_IN_BACKGROUND 2>/dev/null | tr -d '\n')
  case "$got" in
    *ignore*) logl "首轮处置：限制后台 $pkg（读回 ignore）" ;;
    *)        logl "首轮处置：限制后台 $pkg 未成功，读回 ${got:-空}" ;;
  esac
  if [ "$ALLOW_KILL" = "1" ]; then
    am force-stop "$pkg" 2>/dev/null
    logl "首轮处置：强制停止 $pkg"
  else
    logl "首轮处置：$pkg 已达到强制停止条件，但 ALLOW_KILL=0，仅限后台"
  fi
  reset_pkg "$pkg"
}

# 撤销后台限制并清计数，读回确认后才写日志（why 用来区分是回到前台还是正在播放）
restore_pkg() {
  pkg="$1"; why="$2"
  [ -z "$pkg" ] && return
  [ -s "$STATE" ] || return
  grep -q "^$pkg " "$STATE" 2>/dev/null || return
  if [ "$DRY_RUN" = "1" ]; then logl "[dry] 应恢复 $pkg 的后台权限（$why）"; return; fi
  cmd appops set "$pkg" RUN_ANY_IN_BACKGROUND allow 2>/dev/null
  got=$(cmd appops get "$pkg" RUN_ANY_IN_BACKGROUND 2>/dev/null | tr -d '\n')
  # appops 把「allow」当默认值时会把这条记录删掉，读回是 "No operations.Default
  # mode: allow"；不归一化的话日志里看着像没恢复，误导排查。
  case "$got" in *"Default mode: allow"*) got="allow（默认）" ;; esac
  reset_pkg "$pkg"
  logl "恢复 $pkg 的后台权限（$why），读回 ${got:-空}"
}

# 用户打开应用即视为正常使用
restore_fg() {
  [ -n "$1" ] && restore_pkg "$1" "回到前台"
  return 0
}

# v1.8：被限过的应用只要正在出声音，立刻撤销限制。视频/短视频已不在白名单，
#   不能因为它熄屏时拉过传感器就一直禁着后台——用户熄屏听视频是正常用法。
restore_playing() {
  [ -s "$STATE" ] || return 0
  rm -f "$PLAY_TMP"
  # shellcheck disable=SC2013 # 包名不含空格，按词分割正是想要的
  for p in $(awk '{print $1}' "$STATE" 2>/dev/null | sort -u); do
    is_playing "$p" && restore_pkg "$p" "正在播放"
  done
}

# 白名单自愈：只挡「新的限制」不够，历史上已经设成 ignore 的旧账也要清。
# 不清的话，应用会一直带着 ignore 躺在白名单里，熄屏照样断后台，而且没有任何报错。
heal_whitelist() {
  n=0
  for w in $WHITELIST; do
    got=$(cmd appops get "$w" RUN_ANY_IN_BACKGROUND 2>/dev/null | tr -d '\n')
    case "$got" in
      *ignore*)
        if [ "$DRY_RUN" = "1" ]; then
          logl "[dry] 白名单 $w 处于 ignore，应恢复 allow"
        else
          cmd appops set "$w" RUN_ANY_IN_BACKGROUND allow 2>/dev/null
          back=$(cmd appops get "$w" RUN_ANY_IN_BACKGROUND 2>/dev/null | tr -d '\n')
          case "$back" in
            *allow*) logl "白名单自愈：$w 曾被限制后台，已恢复 allow（读回确认）" ;;
            *)       logl "白名单自愈：$w 恢复失败，读回 ${back:-空}" ;;
          esac
        fi
        n=$((n+1))
        ;;
    esac
  done
  [ "$n" -gt 0 ] || logl "白名单自愈：没有发现被限制的白名单应用"
  return 0
}

# 是否正在出音频：同一 media_session 块里 package= 与 state=PLAYING/BUFFERING 都在才算。
# 一次 dumpsys 抓一份整轮复用，PLAY_TMP 在每轮扫描前删掉刷新。
is_playing() {
  [ -s "$PLAY_TMP" ] || dumpsys media_session 2>/dev/null > "$PLAY_TMP"
  awk -v want="$1" '
    /package=/ { s=$0; sub(/.*package=/, "", s); sub(/[ \t].*/, "", s); p=s }
    /state=PLAYING|state=BUFFERING/ { if (p==want) f=1 }
    END { exit(f?0:1) }
  ' "$PLAY_TMP"
}

scan_once() {
  fast="${FIRST_SCAN:-0}"
  off=0; screen_off && off=1
  restore_playing
  if [ "$off" = "0" ] && [ "${PK_FORCE:-0}" != "1" ]; then
    [ -s "$STATE" ] && restore_fg "$(fg_pkg)"
    return
  fi
  rm -f "$PLAY_TMP"
  hits=$(dumpsys sensorservice 2>/dev/null | awk -v maxms="$SENSOR_MS_MAX" -f "$MODDIR/detect.awk" | sort -u)
  [ -z "$hits" ] && return
  fg=$(fg_pkg)
  for u in $hits; do
    [ "$u" -lt 10000 ] 2>/dev/null && continue
    pkg=$(pkg_of "$u")
    [ -z "$pkg" ] && continue
    [ "$pkg" = "$fg" ] && continue
    in_list "$pkg" && continue
    if [ "${PLAY_SKIP:-1}" = "1" ] && is_playing "$pkg"; then
      logl "跳过：$pkg 正在播放音频，不动"
      continue
    fi
    case "$pkg" in
      com.android.*|com.google.*|android|com.qualcomm.*|com.topjohnwu.magisk|com.omarea.vtools|me.piebridge.brevent) continue ;;
    esac
    # v1.9：本轮熄屏会话里第一次被点名就一步到位（FIRST_HIT_FAST=0 可退回 v1.8 的分档累计）。
    #   之所以不靠「观测到亮→灭转换」来判定首轮：守护在灭屏时睡 INTERVAL 秒，
    #   用户若亮屏时间很短（<300 秒）那一轮转换根本观测不到，首轮就永远不触发。
    f=0
    [ "$fast" = "1" ] && f=1
    if [ "${FIRST_HIT_FAST:-1}" = "1" ]; then
      case " $SEEN " in *" $pkg "*) : ;; *) f=1 ;; esac
    fi
    if [ "$f" = "1" ]; then
      SEEN="$SEEN $pkg"
      logl "首轮命中：$pkg（uid $u）熄屏后仍高频持有传感器，直接处置"
      fast_action "$pkg"
      continue
    fi
    cnt=$(bump "$pkg")
    logl "命中：$pkg（uid $u）灭屏仍高频持有传感器，累计 $cnt 次"
    do_action "$pkg" "$cnt"
    # 计数封顶：到 STEP2 之后清零重来，避免同一应用一路累加到十几二十次刷满日志
    [ "$STEP2" -gt 0 ] && [ "$cnt" -ge "$STEP2" ] && reset_pkg "$pkg"
  done
}

if [ "$1" = "once" ]; then
  # v1.9：once fast = 以「首轮快速处置」模式跑一轮，便于单测；once = 普通一轮
  [ "$2" = "fast" ] && FIRST_SCAN=1
  scan_once
  exit 0
fi

# v1.8：单实例锁。手工重启守护时旧实例可能还在（mksh 对 TERM 未必响应），
#   两个实例会各自累加计数、各自处置，动作与日志都翻倍。锁目录里记 pid，
#   读到的 pid 不是本模块的 service.sh 就当残留锁清掉重取，避免崩过一次再也起不来。
LOCK="$MODDIR/.pk.lock"
take_lock() {
  if mkdir "$LOCK" 2>/dev/null; then
    echo $$ > "$LOCK/pid"
    return 0
  fi
  op=$(cat "$LOCK/pid" 2>/dev/null)
  if [ -n "$op" ] && tr '\0' ' ' < "/proc/$op/cmdline" 2>/dev/null | grep -q "m500_powerkeeper/service.sh"; then
    return 1
  fi
  rm -rf "$LOCK" 2>/dev/null
  mkdir "$LOCK" 2>/dev/null || return 1
  echo $$ > "$LOCK/pid"
  return 0
}

if ! take_lock; then
  logl "已有实例在跑（pid $(cat "$LOCK/pid" 2>/dev/null)），本次启动退出"
  exit 0
fi
trap 'rm -rf "$LOCK"' EXIT

# 关闭息屏显示（AOD）。ROM 的 SystemUI DozeService 在熄屏后会持 dream:doze 的
# DOZE_WAKE_LOCK，实测能一直持 35 分钟不放，内核一次 suspend 都不尝试，
# 纯电池待机电流约 137mA（100% 掉到 59%）。deviceidle 的 Doze 要保留，那是省电的，
# 这里只关显示层的 ambient / 屏显 doze。
ensure_no_aod() {
  i=0
  while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 60 ]; do
    i=$((i+1))
    sleep 2
  done
  # v1.7：原来 put 完就直接写"已关闭"，不读回、不重试。settings put 在 system_server
  #   刚起来那几秒会静默失败（命令返回成功但值没落库），AOD 于是重新打开，
  #   待机电流回到 137mA 那档，而日志永远说"已关闭"——典型的谎报式失效。
  #   现在四项逐个写、逐个读回，不一致就整轮重试（最多 6 轮 × 3 秒），
  #   结果写进 pk_guard.state 交给自检对账（aod_ok=1 才算真的关掉了）。
  retry=0
  aod_ok=0
  aod_checked="0/4"
  while [ "$retry" -lt 6 ]; do
    ok=0
    for kv in "global ambient_enabled 0" "global ambient_low_bit_enabled 0" \
              "secure doze_enabled 0" "secure doze_always_on 0"; do
      ns=${kv%% *}
      rest=${kv#* }
      key=${rest%% *}
      want=${rest#* }
      settings put "$ns" "$key" "$want" 2>/dev/null
      got=$(settings get "$ns" "$key" 2>/dev/null)
      [ "$got" = "$want" ] && ok=$((ok+1))
    done
    aod_checked="$ok/4"
    if [ "$ok" = "4" ]; then
      aod_ok=1
      break
    fi
    retry=$((retry+1))
    [ "$retry" -lt 6 ] && sleep 3
  done
  if [ "$aod_ok" = "1" ]; then
    logl "已关闭息屏显示（ambient/doze 屏显）读回确认 $aod_checked，保留 deviceidle Doze"
  else
    logl "关闭息屏显示失败：读回 $aod_checked（重试 $retry 轮），下次开机再试"
  fi
  printf 'doze_ok=%s\naod_ok=%s\naod_checked=%s\nupdated=%s\n' \
    "${DOZE_OK:-0}" "$aod_ok" "$aod_checked" "$(date '+%Y-%m-%d %H:%M:%S')" > "$GUARD"
}

DOZE_OK=0
ensure_doze && DOZE_OK=1
ensure_no_aod
DZ_CONST_OK=0
ensure_doze_constants && DZ_CONST_OK=1
echo "doze_const_ok=$DZ_CONST_OK" >> "$GUARD"
heal_whitelist
logl "服务启动：dry_run=$DRY_RUN allow_kill=$ALLOW_KILL 传感器阈值=${SENSOR_MS_MAX}ms 扫描间隔=${INTERVAL}s 首轮宽限=${FIRST_DELAY}s 首见即处置=${FIRST_HIT_FAST:-1}"
[ -s "$MAP" ] || build_map
# v1.9：进入熄屏会话的第一轮先等 FIRST_DELAY 秒（最小宽限：刚熄屏别急着动手），
#   之后同一会话内每个应用第一次被点名即 fast_action 一步到位。SEEN 记录本会话已处置的包，
#   熄屏会话开始时清空，重新算。
FIRST_SCAN=0
SEEN=""
PREV_OFF=-1
while true; do
  off=0; screen_off && off=1
  if [ "$off" = "1" ] && [ "$PREV_OFF" != "1" ]; then
    SEEN=""
    logl "熄屏：${FIRST_DELAY}s 后做首轮检测（首见即处置）"
    sleep "${FIRST_DELAY:-90}"
  fi
  PREV_OFF=$off
  scan_once
  spin
  if [ "$off" = "1" ]; then sleep "$INTERVAL"; else sleep 60; fi
done
