#!/system/bin/sh
# M500 稳定性修复 v1.0 卸载还原脚本
# 把三项 appops 全部恢复成系统默认，不做任何残留改动

# 立即尝试还原一次
cmd appops set com.hiby.update RUN_IN_BACKGROUND default 2>/dev/null
cmd appops set com.hiby.update RUN_ANY_IN_BACKGROUND default 2>/dev/null
cmd appops set com.ss.android.ugc.aweme RUN_IN_BACKGROUND default 2>/dev/null

# 卸载往往发生在关机途中，再安排一次开机补还原
mkdir -p /data/adb/service.d
cat > /data/adb/service.d/m500stab_restore.sh <<'EOS'
#!/system/bin/sh
sleep 25
cmd appops set com.hiby.update RUN_IN_BACKGROUND default
cmd appops set com.hiby.update RUN_ANY_IN_BACKGROUND default
cmd appops set com.ss.android.ugc.aweme RUN_IN_BACKGROUND default
rm -f /data/adb/service.d/m500stab_restore.sh
EOS
chmod 755 /data/adb/service.d/m500stab_restore.sh
