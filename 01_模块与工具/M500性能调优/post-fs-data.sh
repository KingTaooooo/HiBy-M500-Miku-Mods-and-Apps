#!/system/bin/sh
# 启动早期阶段：属性必须在 zygote / SurfaceFlinger 起来之前注入
LOG=/data/local/tmp/m500_tweaks.log
exec 2>>$LOG
echo "===== $(date) post-fs-data v2 =====" >>$LOG

for kv in \
  dalvik.vm.heapstartsize=16m \
  dalvik.vm.heapsize=512m \
  dalvik.vm.heapgrowthlimit=192m \
  dalvik.vm.heapminfree=1m \
  dalvik.vm.heapmaxfree=16m ; do
  k=${kv%%=*}; v=${kv#*=}
  if resetprop -n "$k" "$v" 2>/dev/null; then
    echo "  ok  $k=$v" >>$LOG
  else
    echo "  ERR $k=$v" >>$LOG
  fi
done

for kv in \
  ro.hwui.texture_cache_size=48 \
  ro.hwui.layer_cache_size=32 \
  ro.hwui.path_cache_size=24 \
  ro.hwui.text_large_cache_width=1536 \
  ro.hwui.text_large_cache_height=768 ; do
  k=${kv%%=*}; v=${kv#*=}
  if resetprop -n "$k" "$v" 2>/dev/null; then
    echo "  ok  $k=$v" >>$LOG
  else
    echo "  ERR $k=$v" >>$LOG
  fi
done

# zram 压缩算法：此时系统尚未建 zram，disksize 为 0，可直接改算法
Z=/sys/block/zram0
if [ -f $Z/comp_algorithm ]; then
  CUR=$(cat $Z/comp_algorithm 2>/dev/null)
  case "$CUR" in
    *"[lz4]"*) echo "  ok  zram 已是 lz4" >>$LOG ;;
    *)
      DS=$(cat $Z/disksize 2>/dev/null)
      if [ -z "$DS" ] || [ "$DS" = "0" ]; then
        if echo lz4 > $Z/comp_algorithm 2>/dev/null; then
          echo "  ok  zram 未启用，算法置 lz4" >>$LOG
        else
          echo "  ERR 内核不支持 lz4" >>$LOG
        fi
      else
        echo "  skip zram 已启用，交给 service 阶段" >>$LOG
      fi
      ;;
  esac
else
  echo "  ERR 无 zram0" >>$LOG
fi
