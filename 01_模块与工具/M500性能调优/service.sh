#!/system/bin/sh
# late_start service：此时 /data 已挂载、系统参数已由 vendor 初始化完毕，
# 在这里覆盖才不会被开机脚本冲掉。守护放到后台，不阻塞 init。
# v3.2：apply_gov 里的路径变量统一加引号（原先 $c/scaling_governor 裸露，通配符展开后不可靠）。
LOG=/data/local/tmp/m500_tweaks.log

apply_vm() {
  echo 160  > /proc/sys/vm/swappiness              2>/dev/null
  echo 60   > /proc/sys/vm/vfs_cache_pressure       2>/dev/null
  echo 10   > /proc/sys/vm/dirty_ratio              2>/dev/null
  echo 5    > /proc/sys/vm/dirty_background_ratio   2>/dev/null
  echo 1500 > /proc/sys/vm/dirty_expire_centisecs   2>/dev/null
  echo 250  > /proc/sys/vm/dirty_writeback_centisecs 2>/dev/null
  echo 50   > /proc/sys/vm/watermark_scale_factor   2>/dev/null
  echo 32768 > /proc/sys/vm/min_free_kbytes         2>/dev/null
}

apply_io() {
  for b in mmcblk0 mmcblk1; do
    # eMMC 上 bfq 的调度开销量大且无收益，换轻量 mq-deadline
    echo mq-deadline > /sys/block/$b/queue/scheduler 2>/dev/null
    # 高通建议：顺序读用 512、纯随机用 128。本机有大文件顺序读（flac/OTA），取 512
    echo 512 > /sys/block/$b/queue/read_ahead_kb 2>/dev/null
  done
  echo 512 > /sys/block/dm-0/queue/read_ahead_kb 2>/dev/null
  echo 128 > /sys/block/mmcblk0/queue/nr_requests 2>/dev/null
}

apply_gov() {
  for c in /sys/devices/system/cpu/cpu[0-9]*/cpufreq; do
    [ -f "$c/scaling_governor" ] || continue
    [ "$(cat "$c/scaling_governor" 2>/dev/null)" = "schedutil" ] && continue
    echo schedutil > "$c/scaling_governor" 2>/dev/null
  done
}

(
  # 等系统真正起来，避开 vendor 收尾脚本
  i=0
  while [ $i -lt 40 ]; do
    [ "$(getprop sys.boot_completed)" = "1" ] && break
    sleep 3; i=$((i+1))
  done
  sleep 5

  apply_vm; apply_io; apply_gov
  {
    echo "===== $(date) service v3 首次应用 ====="
    echo "  governor : $(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null)/$(cat /sys/devices/system/cpu/cpu4/cpufreq/scaling_governor 2>/dev/null)"
    echo "  swappiness=$(cat /proc/sys/vm/swappiness) vfs=$(cat /proc/sys/vm/vfs_cache_pressure)"
    echo "  dirty=$(cat /proc/sys/vm/dirty_ratio)/$(cat /proc/sys/vm/dirty_background_ratio) wmsf=$(cat /proc/sys/vm/watermark_scale_factor) mfk=$(cat /proc/sys/vm/min_free_kbytes)"
    echo "  sched=$(cat /sys/block/mmcblk0/queue/scheduler | tr -d '\n') read_ahead=$(cat /sys/block/mmcblk0/queue/read_ahead_kb) nr_req=$(cat /sys/block/mmcblk0/queue/nr_requests)"
    echo "  data_mount=$(mount | grep ' /data ' | sed 's/.*(//;s/)$//')"
    echo "  zram=$(cat /sys/block/zram0/disksize 2>/dev/null) algo=$(cat /sys/block/zram0/comp_algorithm 2>/dev/null | tr -d '\n')"
    echo "  swap=$(cat /proc/swaps 2>/dev/null | tail -1)"
  } >>$LOG

  # 守护：每 300 秒校验一次，只在被改掉时重写，避免无谓写入
  # （v3.1 从 30 秒放宽到 300 秒：实测这套值一整天都不会被系统改回，
  #   30 秒一次等于待机时每小时 120 次无谓唤醒，把 suspend 切得稀碎）
  n=0
  while true; do
    sleep 300
    n=$((n+1))
    g=$(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null)
    [ "$g" != "schedutil" ] && { apply_gov; echo "  $(date) governor 被改回 $g，已重置" >>$LOG; }
    [ "$(cat /proc/sys/vm/swappiness)" != "160" ] && apply_vm
    if ! cat /sys/block/mmcblk0/queue/scheduler 2>/dev/null | grep -q "\[mq-deadline\]"; then
      apply_io; echo "  $(date) scheduler 被改回，已重置为 mq-deadline" >>$LOG
    fi
    [ "$(cat /sys/block/mmcblk0/queue/read_ahead_kb 2>/dev/null)" != "512" ] && apply_io
  done
) &

exit 0
