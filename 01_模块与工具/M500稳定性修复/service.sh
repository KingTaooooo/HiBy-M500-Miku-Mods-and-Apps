#!/system/bin/sh
# M500 稳定性修复 v1.2
# 作者: KingTaooooo
# 作用: 开机后按配置逐项处理三类稳定性问题，全部为运行时可逆改动。
# v1.1：所有处置改为「设完读回再写日志」。原来只打一行「=ignore」，不管有没有
#       真的生效——实测 RUN_IN_BACKGROUND 是 legacy op，对 targetSdk>=28 的第三方
#       应用（抖音 targetSdk 34）设了也读回 default，日志等于谎报。抖音改用
#       RUN_ANY_IN_BACKGROUND（同一个应用上验证过能读回 ignore）。
# v1.2：① 写出状态文件 m500stab.state，自检从「文件在不在」升级为真正对账行为
#          （boot_ok / 每项开关与读回值 / 相机 provider 最终状态 / 更新时间）。
#        ② 与 m500_powerkeeper 的白名单做冲突检测：同一个包若在对方白名单里，
#          这里就不再给它设后台限制 —— 否则两个模块会互相拆台，一个设 ignore、
#          一个自愈回 allow，日志各说各话，谁也说不清最后是什么状态。

LOG=/data/local/tmp/m500stab.log
CFG=/data/local/tmp/m500stab.cfg
STATE=/data/local/tmp/m500stab.state
# selfcheck-allow: 读的是 powerkeeper 模块的配置，跨模块路径用不了 MODDIR
PK_CONF=/data/adb/modules/m500_powerkeeper/pk.conf

log() {
  echo "[$(date '+%m-%d %H:%M:%S')] $*" >> "$LOG"
}

# 首次运行时生成默认配置
if [ ! -f "$CFG" ]; then
  printf 'ota=1\nanr=1\ncamera=1\n' > "$CFG"
  chmod 644 "$CFG"
fi

# 读取开关（文件里是 KEY=VALUE 形式）
  # shellcheck disable=SC1090 # 开关文件路径运行时确定，故意动态 source
  [ -f "$CFG" ] && . "$CFG" 2>/dev/null

# 对方白名单（powerkeeper 里永不处理的应用）：本脚本不再对其下手，避免两个模块互拆
WL=""
[ -f "$PK_CONF" ] && WL=$(sed -n 's/^WHITELIST="\(.*\)"$/\1/p' "$PK_CONF" 2>/dev/null)
in_wl() {
  for w in $WL; do [ "$w" = "$1" ] && return 0; done
  return 1
}

# 状态初值，任何一步中断也留下可诊断的半成品
ota_sw=${ota:-1}; anr_sw=${anr:-1}; cam_sw=${camera:-1}
ota_op=none; anr_op=none; camera_state=unknown; boot_ok=0

# 等待开机完成，最多 180 秒
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ $i -lt 90 ]; do
  sleep 2
  i=$((i + 1))
done
[ "$(getprop sys.boot_completed)" = "1" ] && boot_ok=1
sleep 8

log "开机完成（boot_ok=$boot_ok，等了约 $((i * 2)) 秒），开始应用修复"

# ---------- 1. 系统更新 ----------
# 崩溃原因：未解锁时收到网络变化广播，去读凭据加密存储里的 SharedPreferences 抛异常
# 处理：掐掉后台隐式广播与后台拉起，前台手动打开仍可正常使用
if [ "$ota_sw" = "1" ]; then
  if in_wl com.hiby.update; then
    ota_op=skip_whitelist
    log "OTA: 在 powerkeeper 白名单里，跳过（避免两模块互拆）"
  else
    cmd appops set com.hiby.update RUN_IN_BACKGROUND ignore 2>/dev/null
    cmd appops set com.hiby.update RUN_ANY_IN_BACKGROUND ignore 2>/dev/null
    am force-stop com.hiby.update 2>/dev/null
    a1=$(cmd appops get com.hiby.update RUN_IN_BACKGROUND 2>/dev/null | tr -d '\n')
    a2=$(cmd appops get com.hiby.update RUN_ANY_IN_BACKGROUND 2>/dev/null | tr -d '\n')
    case "$a2" in
      *ignore*) ota_op=ignore ;;
      *)        ota_op=failed ;;
    esac
    log "OTA: 读回 RUN_IN_BACKGROUND=${a1:-读不到} RUN_ANY_IN_BACKGROUND=${a2:-读不到}（判定 $ota_op）并已停止进程"
  fi
fi

# ---------- 2. 抖音 ----------
# 崩溃原因：账号同步服务在后台执行超时（200 秒上限），集中在后台被隐式广播拉起时
# 处理：只限制后台隐式广播，前台使用与在手进程的播放不受影响
if [ "$anr_sw" = "1" ]; then
  if in_wl com.ss.android.ugc.aweme; then
    anr_op=skip_whitelist
    log "抖音: 在 powerkeeper 白名单里（永不限制后台），跳过本项；如确需限制，先把抖音从 pk.conf 的 WHITELIST 移除"
  else
    # RUN_IN_BACKGROUND 是 legacy op，对 targetSdk>=28 的第三方应用不再生效
    # （抖音 targetSdk=34，设完读回仍是 default，等于没做）。改用 RUN_ANY_IN_BACKGROUND。
    cmd appops set com.ss.android.ugc.aweme RUN_ANY_IN_BACKGROUND ignore 2>/dev/null
    cmd appops set com.ss.android.ugc.aweme RUN_IN_BACKGROUND ignore 2>/dev/null
    a=$(cmd appops get com.ss.android.ugc.aweme RUN_ANY_IN_BACKGROUND 2>/dev/null | tr -d '\n')
    case "$a" in
      *ignore*) anr_op=ignore ;;
      *)        anr_op=failed ;;
    esac
    log "抖音: 读回 RUN_ANY_IN_BACKGROUND=${a:-读不到}（判定 $anr_op；legacy RUN_IN_BACKGROUND 对 targetSdk 34 无效）"
  fi
fi

# ---------- 3. 相机 ----------
# 崩溃原因：多个相机应用交替抢占导致 HAL 关闭超时，连续恢复失败后主动 abort 自杀
# 处理：开机检查相机 provider，不在运行就拉起，拉不起就重启服务
if [ "$cam_sw" = "1" ]; then
  st=$(getprop init.svc.vendor.camera-provider-2-4)
  if [ "$st" != "running" ]; then
    log "相机 provider 状态=$st，尝试启动"
    setprop ctl.start vendor.camera-provider-2-4 2>/dev/null
    sleep 3
    st=$(getprop init.svc.vendor.camera-provider-2-4)
    if [ "$st" != "running" ]; then
      log "启动未成功，改为重启服务"
      setprop ctl.restart vendor.camera-provider-2-4 2>/dev/null
      sleep 3
      st=$(getprop init.svc.vendor.camera-provider-2-4)
    fi
    log "相机 provider 最终状态=$st"
  else
    log "相机 provider 正常"
  fi
  camera_state=${st:-unknown}
else
  camera_state=disabled
fi

printf 'boot_ok=%s\nota_sw=%s\nota_op=%s\nanr_sw=%s\nanr_op=%s\ncamera_sw=%s\ncamera=%s\nwhitelist_src=%s\nupdated=%s\n' \
  "$boot_ok" "$ota_sw" "$ota_op" "$anr_sw" "$anr_op" "$cam_sw" "$camera_state" \
  "${WL:+pk.conf}" "$(date '+%Y-%m-%d %H:%M:%S')" > "$STATE"
chmod 644 "$STATE" 2>/dev/null

log "修复应用完毕（状态已写入 $STATE）"
