#!/system/bin/sh
# 卸载本模块时清掉自己写的属性，避免残留脏数据。作者：KingTaooooo
RP=$(command -v resetprop 2>/dev/null)
[ -z "$RP" ] && [ -x /data/adb/magisk/resetprop ] && RP=/data/adb/magisk/resetprop
[ -n "$RP" ] && "$RP" --delete vendor.audio.hiby.hw.sample_rate 2>/dev/null
setprop debug.m500.sr ""
setprop debug.m500.srthread ""
setprop debug.m500.srmode ""
