#!/system/bin/sh
MODDIR=${0%/*}
rm -f "$MODDIR/autodirect.log" "$MODDIR/autodirect.log.1" "$MODDIR/daemon.pid" 2>/dev/null
exit 0