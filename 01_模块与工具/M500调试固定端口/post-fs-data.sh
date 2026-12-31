#!/system/bin/sh
# 开机把 adbd 的 TCP 端口固定成 5555，避免无线调试开关重启后失效
setprop service.adb.tcp.port 5555