#!/system/bin/sh
# M500 高清通道自动守卫 v2.3（插拔瞬间就掐流/切换，出声紧跟提示音）
# 作者：KingTaooooo
# 判定依据：settings global direct_support_app_list（= 应用信息页「高清音频通道」开关的存储）
# 插耳机：插上那一刻立刻判定并掐掉旧流；等系统提示音播完，再让 App 重新出流 → 直接落 44.1k 直通
# 拔耳机：拔下那一刻立刻判定并掐流，马上续播 → 落到 48k 混音，扬声器立即有声
# 模式A（扬声器允许直通、只在没声时救）：放文件 /data/adb/modules/m500_autodirect/no_speaker_mixer
# 平时只读 sysfs 的 h2w 一个数字，播放中不做任何检测
#
# v2.3 相对 v2.2：不再「整段等提示音播完才动手」。v2.2 要空等 8~11 秒，插上耳机半天没反应。
#   现在改成两段式：判定与掐流在事件后 0.3 秒内完成（用户能感觉到「插上就切了」），
#   插耳机方向上让 App 的出流时刻避开提示音窗口（提示音仍走 AudioOut_D 的 MIXER/192000 线程，
#   实测事件后 3~4 秒才响、持续 5~8 秒），避免出流撞上提示音而白重启一次。
#   拔耳机方向不等提示音，掐流后立刻续播，扬声器立刻有声。

MODDIR=${0%/*}
LOG="$MODDIR/autodirect.log"
PIDFILE="$MODDIR/daemon.pid"
SKIPFILE="$MODDIR/skip_list"
MODE_A_FLAG="$MODDIR/no_speaker_mixer"
H2W=/sys/class/switch/h2w/state
ERR_LIMIT=20
LOOP_SLEEP=0.3
TONE_RATE=192000
TONE_IDLE_MAX=12

[ -f "$PIDFILE" ] && kill -9 "$(cat "$PIDFILE")" 2>/dev/null
echo $$ > "$PIDFILE"

log() {
    echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"
}

if [ -f "$LOG" ]; then
    size=$(wc -c < "$LOG" 2>/dev/null)
    [ -n "$size" ] && [ "$size" -gt 65536 ] && mv -f "$LOG" "$LOG.1"
fi

hires_list() {
    settings get global direct_support_app_list 2>/dev/null \
        | grep -o '"packageName":"[^"]*"' \
        | sed 's/.*:"//; s/"$//' \
        | sed 's/:.*$//' \
        | sort -u
}

hires_on() {
    hires_list | grep -qx "$1"
}

is_skipped() {
    [ -f "$SKIPFILE" ] && grep -qx "$1" "$SKIPFILE"
}

track_pids() {
    if [ "$1" = "direct" ]; then
        dumpsys audio 2>/dev/null | grep 'state:started' | grep 'direct_flag=1'
    elif [ "$1" = "media" ]; then
        # 只认「在放媒体音频」的流，排除通知音、提示音、闹钟、通话等嘈杂来源
        dumpsys audio 2>/dev/null | grep 'state:started' | grep 'usage=USAGE_MEDIA'
    else
        dumpsys audio 2>/dev/null | grep 'state:started'
    fi | sed -n 's/.*u\/pid:[0-9][0-9]*\/\([0-9][0-9]*\).*/\1/p' | sort -u
}

pkg_of_pid() {
    [ -r "/proc/$1/cmdline" ] || return 1
    n=$(tr -d '\0' < "/proc/$1/cmdline" 2>/dev/null | cut -d: -f1)
    case "$n" in ""|*/*|*' '*|media|audioserver|system_server) return 1;; esac
    echo "$n"
}

playing_pkgs() {
    for pid in $(track_pids media); do
        pkg_of_pid "$pid"
    done | sort -u
}

direct_owner_pkgs() {
    for pid in $(track_pids direct); do
        pkg_of_pid "$pid"
    done | sort -u
}

direct_speaker_err() {
    dumpsys media.audio_flinger 2>/dev/null | awk '
        function flush() { if (d && st == "no" && spk && e != "") { got = 1; out = e } }
        /^Output thread/ { flush(); if (got) exit; d = ($0 ~ /\(DIRECT\)/); st = ""; spk = 0; e = ""; next }
        /^  Standby:/ { st = $2; next }
        /^  Output devices:/ { if ($0 ~ /SPEAKER/) spk = 1; next }
        /^  Timestamp stats:/ { if (match($0, /err=[0-9]+/)) e = substr($0, RSTART + 4, RLENGTH - 4); next }
        END { if (!got) flush(); if (got) print out }'
}

playback_mode() {
    echo "sr=$(getprop debug.m500.sr) mode=$(getprop debug.m500.srmode)"
}

# 192k 提示音线程现在是否正在出声
tone_active() {
    dumpsys media.audio_flinger 2>/dev/null | awk -v rate="$TONE_RATE" '
        /^Output thread/ { m = ($0 ~ /\(MIXER\)/ || $0 ~ /\(OFFLOAD\)/); st = ""; r = ""; next }
        /^  Standby:/ { st = $2; next }
        /^  Sample rate:/ { r = $3; if (m && r == rate && st == "no") { f = 1; exit } next }
        END { exit(f ? 0 : 1) }'
}

# 只在提示音确实正在播时才等它回待机；没在播就立刻返回
wait_tone_idle() {
    if ! tone_active; then
        return 0
    fi
    t0=$(date +%s)
    quiet=0
    log "提示音正在播，等它播完再让 App 出流"
    while :; do
        if tone_active; then
            quiet=0
        else
            quiet=$((quiet + 1))
        fi
        if [ "$quiet" -ge 2 ]; then
            log "提示音已播完（等了约 $(( $(date +%s) - t0 )) 秒）"
            return 0
        fi
        if [ $(( $(date +%s) - t0 )) -ge "$TONE_IDLE_MAX" ]; then
            log "等提示音超时（${TONE_IDLE_MAX} 秒），继续"
            return 0
        fi
        sleep 0.2
    done
}

kill_pkg() {
    for d in /proc/[0-9]*; do
        [ -r "$d/cmdline" ] || continue
        n=$(tr -d '\0' < "$d/cmdline" 2>/dev/null)
        case "$n" in
            "$1"|"$1":*) kill -9 "${d#/proc/}" 2>/dev/null ;;
        esac
    done
}

# 只负责续播（进程已被掐掉），不再杀
resume_pkg() {
    pkg=$1
    n=0
    while [ $n -lt 3 ]; do
        input keyevent 126
        sleep 2.5
        playing_pkgs | grep -qx "$pkg" && return 0
        n=$((n + 1))
    done
    log "媒体键没续上，拉起 $pkg 界面再按播放"
    monkey -p "$pkg" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
    sleep 2
    input keyevent 126
    sleep 2.5
    playing_pkgs | grep -qx "$pkg"
}

# 插耳机：只认「开了高清通道、正在放媒体音频、却没走直通」的 App
# 立刻掐流 → 等提示音播完 → 再续播（出流直接落直通）
on_plug() {
    log "检测到插入耳机（h2w=$1），立刻判定"
    pkgs=$(playing_pkgs)
    if [ -z "$pkgs" ]; then
        log "插入时没有 App 在放媒体音频，不动作"
        return
    fi
    log "插入时在放媒体音频的 App：$(echo $pkgs)"
    for pkg in $pkgs; do
        if is_skipped "$pkg"; then
            log "插入：$pkg 在 skip_list 里，跳过"
        elif ! hires_on "$pkg"; then
            log "插入：$pkg 没开高清通道 → 保持混音，不动作"
        elif direct_owner_pkgs | grep -qx "$pkg"; then
            log "插入：$pkg 已开高清通道且已在直通 → 不动作（$(playback_mode)）"
        else
            log "插入：$pkg 已开高清通道但没走直通（$(playback_mode)）→ 立刻掐流，提示音结束后续播拉直通"
            kill_pkg "$pkg"
            sleep 1.0
            cur=$(cat "$H2W" 2>/dev/null)
            if [ "$cur" = "0" ]; then
                log "等待期间又被拔掉了（h2w=0），本次不续播"
                return
            fi
            wait_tone_idle
            if resume_pkg "$pkg"; then
                sleep 2
                if direct_owner_pkgs | grep -qx "$pkg"; then
                    log "结果：$pkg 已回直通（$(playback_mode)）"
                else
                    log "结果：$pkg 重启后仍未直通（$(playback_mode)），需要人工看一眼"
                fi
            else
                log "结果：$pkg 没能续播"
            fi
        fi
    done
}

# 拔耳机：把还占着直通的 App 立刻掐掉并马上续播，落到混音，扬声器立即有声
on_unplug() {
    log "检测到拔出耳机，立刻判定"
    owners=$(direct_owner_pkgs)
    if [ -z "$owners" ]; then
        log "拔出后已是混音，扬声器有声，不动作"
        return
    fi
    if [ -f "$MODE_A_FLAG" ]; then
        err=$(direct_speaker_err)
        log "拔出后直通仍在（占用者：$(echo $owners)，err=${err:-无}），模式A：err 涨了才救"
        if [ -n "$err" ] && [ "$err" -ge "$ERR_LIMIT" ]; then
            log "静音自救：err=$err（实际没声），切混音"
        else
            return
        fi
    else
        log "拔出后直通仍在（占用者：$(echo $owners)），模式B：立刻切混音"
    fi
    for pkg in $owners; do
        if is_skipped "$pkg"; then
            log "切混音：$pkg 在 skip_list 里，跳过"
            continue
        fi
        kill_pkg "$pkg"
        sleep 0.8
        if resume_pkg "$pkg"; then
            sleep 2
            if direct_owner_pkgs | grep -qx "$pkg"; then
                log "切混音结果：$pkg 重启后仍在直通（$(playback_mode)），下一次插拔再看"
            else
                log "切混音结果：$pkg 已切到混音（$(playback_mode)），扬声器有声"
            fi
        else
            log "切混音结果：$pkg 没能续播"
        fi
    done
}

prev=$(cat "$H2W" 2>/dev/null)
if [ -f "$MODE_A_FLAG" ]; then
    log "守护启动 v2.3（插拔瞬间掐流，插耳机出声紧跟提示音），h2w=$prev，模式A（扬声器允许直通，只在没声时救）"
else
    log "守护启动 v2.3（插拔瞬间掐流，插耳机出声紧跟提示音），h2w=$prev，模式B（扬声器一律混音，耳机一律直通）"
fi
log "已获授高清通道的 App：$(hires_list | tr '\n' ' ')"

while true; do
    cur=$(cat "$H2W" 2>/dev/null)
    if [ -n "$cur" ] && [ -n "$prev" ] && [ "$cur" != "$prev" ]; then
        old=$prev
        prev=$cur
        if [ "$old" = "0" ] && [ "$cur" != "0" ]; then
            on_plug "$cur"
        elif [ "$old" != "0" ] && [ "$cur" = "0" ]; then
            on_unplug
        fi
        prev=$(cat "$H2W" 2>/dev/null)
    else
        prev=$cur
    fi
    sleep "$LOOP_SLEEP"
done
