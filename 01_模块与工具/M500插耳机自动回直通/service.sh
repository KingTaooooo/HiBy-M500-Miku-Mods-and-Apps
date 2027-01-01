#!/system/bin/sh
# M500 高清通道自动守卫 v3.3（插拔瞬间就掐流/切换，出声紧跟提示音）
# 作者：KingTaooooo
# v3.2 只修「暂停中拔耳机把播放自己带起来」：
#   根因是判定与续播都只看「有没有 started 的流」。HiBy 播放器暂停后仍会保留
#   started 的 AudioTrack（实测暂停状态下 deviceId:3 的流还是 state:started），
#   于是拔耳机那一刻被当成「正在放且占着直通」→ 掐流 + 发媒体键续播 →
#   用户明明停掉的播放自己响起来。现在插拔两个方向都先读 media_session 的
#   PlaybackState：只有真的 PLAYING(3) 才掐流续播，PAUSED 一律不动；
#   resume_pkg 的续播成功判定也改成看 PLAYING，不再看流状态。
# v3.0 只修「单实例」这一处，掐流/续播时序与 v2.9 完全一致：
#   原单实例只靠 daemon.pid 里一个 pid 判活，记录一陈旧（重启后进程早没了文件还在，
#   或被另一种启动方式的 pid 覆盖）就既不拦也不清，同一模块能并行跑两份守护，
#   插一次耳机被掐流两次、续播两次。实测就出现过：开机拉起 1936（绝对路径）
#   与手工拉起 12164（相对路径）同时监听 Telecom。现在启动先扫 /proc 清掉
#   本模块所有旧实例（cmdline 带本模块 service.sh，或 cwd 就是本模块目录）再接管，
#   谁最后启动谁生效；MODDIR 同时规范成绝对路径，相对路径启动也能定位自己。
# v2.9 只做「别静默失效」和「动作更快」，已验证的掐流/续播时序原样不动：
#   ① 授权列表 direct_support_app_list 加「就绪等待 + 本地缓存」。
#      原来的坑：Magisk 拉起本脚本时 system_server 往往还没起，settings get 返回空，
#      日志里就是「已获授高清通道的 App：」后面空一截，此后每次插耳机都判定
#      「没开高清通道 → 不动作」，进程还在、日志还在写，功能却全废。
#      现在：启动先等 settings 真的能读出非空值（最多 120 秒），读不到就沿用上次缓存，
#      并把结果写 guard.state 交给自检对账（hires_ok=1 才算判定依据可用）。
#   ② 一次 dumpsys audio 快照供多处复用。原来一次插拔要跑 2~3 次 dumpsys，
#      现在只跑一次，插上到切流的间隔更短。
#   ③ logcat 重连后立刻对齐一次 h2w，补上 5 秒盲区里发生的插拔。
# 判定依据：settings global direct_support_app_list（= 应用信息页「高清音频通道」开关的存储）
# 插耳机：插上那一刻立刻判定并掐掉旧流；等系统提示音播完，再让 App 重新出流 → 直接落 44.1k 直通
# 拔耳机：拔下那一刻立刻判定并掐流，马上续播 → 落到 48k 混音，扬声器立即有声
# 模式A（扬声器允许直通、只在没声时救）：放文件 /data/adb/modules/m500_autodirect/no_speaker_mixer
# 平时只读 sysfs 的 h2w 一个数字，播放中不做任何检测

MODDIR=${0%/*}
[ "$MODDIR" = "$0" ] && MODDIR=.
MODDIR=$(cd "$MODDIR" 2>/dev/null && pwd) || MODDIR=/data/adb/modules/m500_autodirect
LOG="$MODDIR/autodirect.log"
PIDFILE="$MODDIR/daemon.pid"
SKIPFILE="$MODDIR/skip_list"
MODE_A_FLAG="$MODDIR/no_speaker_mixer"
HIRES_CACHE="$MODDIR/hires.cache"
GUARD_STATE="$MODDIR/guard.state"
H2W=/sys/class/switch/h2w/state
ERR_LIMIT=20
TONE_RATE=192000
TONE_IDLE_MAX=12
READY_TRIES=60
READY_STEP=2

log() {
    echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"
}

if [ -f "$LOG" ]; then
    size=$(wc -c < "$LOG" 2>/dev/null)
    [ -n "$size" ] && [ "$size" -gt 65536 ] && mv -f "$LOG" "$LOG.1"
fi

# ---- 单实例：接管式清理 ----
# v3.0：原来只靠 daemon.pid 里那一个 pid 判活再 kill。一旦这个记录陈旧
# （重启后进程早没了、文件还在，或被另一种启动方式覆盖），既不拦截也不清理，
# 同一模块就能并行跑两份守护：插一次耳机被掐流两次、续播两次。实测已发生：
# 开机拉起的 1936（绝对路径）与手工拉起的 12164（相对路径）同时存活。
# 现在直接扫 /proc：凡「cmdline 带本模块 service.sh」或「cwd 就是本模块目录」的
# 实例一律 kill 掉（含它 fork 出来的子 shell），只留当前这个。谁最后启动谁生效。
clean_others() {
    me=$$
    killed=""
    # v3.1：判据收紧 + 改成一次 ps 取候选（原来逐个读 /proc/cmdline 做包含匹配，
    #   一是开机时要 fork 上千次、卡十几秒，二是会把外层 `sh -c "sh /路径/service.sh"`
    #   的父进程（甚至 adb shell 会话）也当成实例杀掉，导致模块根本起不来）。
    #   现在要求：ARGS 行尾正好是本模块 service.sh、以 sh/busybox 开头、且 PPID=1
    #   （只认真正被拉起的守护主进程，不算它自己的 pipeline 子 shell）。
    cand=$(/system/bin/ps -A -o PID,ARGS 2>/dev/null \
        | awk -v p="$MODDIR/service.sh" -v me="$me" '$1 != me && $0 ~ ("(^|[ \t])(sh|busybox) " p "$") {print $1}')
    for pid in $cand; do
        [ "$pid" = "$me" ] && continue
        kill -9 "$pid" 2>/dev/null && killed="$killed $pid"
    done
    # 兜底：以相对路径（cwd=模块目录）启动的老实例，ps 的 ARGS 里没有绝对路径
    # shellcheck disable=SC2010 # /proc/<pid>/cwd 的链接目标只能从 ls -l 的文本里取，名字是纯数字，没有特殊字符
    rel=$(ls -l /proc/[0-9]*/cwd 2>/dev/null | grep -F "-> $MODDIR" \
        | sed -n 's#^.*/proc/\([0-9][0-9]*\)/cwd.*#\1#p')
    for pid in $rel; do
        [ "$pid" = "$me" ] && continue
        case " $killed " in *" $pid "*) continue ;; esac
        c=$(tr -d '\0' < "/proc/$pid/cmdline" 2>/dev/null)
        case "$c" in
            *service.sh*) kill -9 "$pid" 2>/dev/null && killed="$killed $pid" ;;
        esac
    done
    [ -n "$killed" ] && log "v3.3 接管：清理同模块旧实例$killed"
    [ -n "$killed" ] && sleep 0.3
    return 0
}
clean_others
echo $$ > "$PIDFILE"

HIRES_LIST=""
HIRES_SRC=none

# 拉一次授权列表：settings 读得出非空值就用它并写缓存；读不到就退回上次缓存
refresh_hires() {
    raw=$(timeout 5 settings get global direct_support_app_list 2>/dev/null)
    list=$(printf '%s' "$raw" 2>/dev/null \
        | grep -o '"packageName":"[^"]*"' 2>/dev/null \
        | sed 's/.*:"//; s/"$//' \
        | sed 's/:.*$//' \
        | sort -u)
    if [ -n "$list" ]; then
        HIRES_LIST=$list
        HIRES_SRC=settings
        printf '%s\n' "$list" > "$HIRES_CACHE" 2>/dev/null
    elif [ -s "$HIRES_CACHE" ]; then
        HIRES_LIST=$(cat "$HIRES_CACHE" 2>/dev/null)
        HIRES_SRC=cache
    else
        HIRES_LIST=""
        HIRES_SRC=none
    fi
    cnt=$(printf '%s\n' "$HIRES_LIST" 2>/dev/null | grep -c .)
    {
        echo "hires_ok=$([ -n "$HIRES_LIST" ] && echo 1 || echo 0)"
        echo "hires_count=$cnt"
        echo "hires_src=$HIRES_SRC"
        echo "updated=$(date '+%Y-%m-%d %H:%M:%S')"
    } > "$GUARD_STATE" 2>/dev/null
}

# 开机等 system_server 就绪：settings 能读出非空值就算好了（最多 READY_TRIES*READY_STEP 秒）
wait_ready() {
    n=0
    while [ "$n" -lt "$READY_TRIES" ]; do
        raw=$(timeout 5 settings get global direct_support_app_list 2>/dev/null)
        case "$raw" in
            ''|null) ;;
            *) READY_WAITED=$((n * READY_STEP)); return 0 ;;
        esac
        n=$((n + 1))
        sleep "$READY_STEP"
    done
    READY_WAITED=$((READY_TRIES * READY_STEP))
    return 1
}

hires_on() {
    [ -n "$HIRES_LIST" ] && printf '%s\n' "$HIRES_LIST" | grep -qx "$1"
}

is_skipped() {
    [ -f "$SKIPFILE" ] && grep -qx "$1" "$SKIPFILE"
}

# 一次 dumpsys audio，把「在放音的流」抓下来复用，避免一次插拔跑好几遍
A_SNAP=""
refresh_snap() {
    A_SNAP=$(dumpsys audio 2>/dev/null | grep 'state:started')
}

# 真正在「播放」的判定：media_session 的 PlaybackState 是否为 PLAYING(3)
# v3.2：不能用「有 started 的流」代替——HiBy 播放器暂停后仍保留 started 的 AudioTrack，
#   只按流判定会把「已暂停」当成「正在放」，掐流后再按播放键就把播放自己带起来了。
session_state() {
    dumpsys media_session 2>/dev/null | awk -v p="$1" '
        /package=/ { pkg = $0; sub(/.*package=/, "", pkg); sub(/[ \t]+$/, "", pkg); next }
        /state=PlaybackState/ {
            if (pkg == p) {
                hit = 1
                if ($0 ~ /state=PLAYING\(3\)/) print "playing"; else print "paused"
                exit
            }
        }
        END { if (pkg == p && !hit) print "unknown" }'
}

# 只把「确实暂停」的当暂停；读不到 session 记录算未知，交给调用处保留原行为
paused_or_stopped() {
    [ "$(session_state "$1")" = "paused" ]
}

pids_of() {
    case "$1" in
        media)
            printf '%s\n' "$A_SNAP" | grep 'usage=USAGE_MEDIA'
            ;;
        direct)
            printf '%s\n' "$A_SNAP" | grep 'direct_flag=1'
            ;;
        *)
            printf '%s\n' "$A_SNAP"
            ;;
    esac | sed -n 's/.*u\/pid:[0-9][0-9]*\/\([0-9][0-9]*\).*/\1/p' | sort -u
}

pkg_of_pid() {
    [ -r "/proc/$1/cmdline" ] || return 1
    n=$(tr -d '\0' < "/proc/$1/cmdline" 2>/dev/null | cut -d: -f1)
    case "$n" in ""|*/*|*' '*|media|audioserver|system_server) return 1;; esac
    echo "$n"
}

playing_pkgs() {
    for pid in $(pids_of media); do
        pkg_of_pid "$pid"
    done | sort -u
}

direct_owner_pkgs() {
    for pid in $(pids_of direct); do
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
        [ "$(session_state "$pkg")" = "playing" ] && return 0
        n=$((n + 1))
    done
    log "媒体键没续上，拉起 $pkg 界面再按播放"
    monkey -p "$pkg" -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
    sleep 2
    input keyevent 126
    sleep 2.5
    [ "$(session_state "$pkg")" = "playing" ]
}

# 插耳机：只认「开了高清通道、正在放媒体音频、却没走直通」的 App
# 立刻掐流 → 等提示音播完 → 再续播（出流直接落直通）
on_plug() {
    log "检测到插入耳机（h2w=$1），立刻判定"
    refresh_hires
    refresh_snap
    pkgs=$(playing_pkgs)
    if [ -z "$pkgs" ]; then
        log "插入时没有 App 在放媒体音频，不动作"
        return
    fi
    log "插入时在放媒体音频的 App：$(echo "$pkgs" | tr '\n' ' ')（授权列表 $HIRES_SRC/${#HIRES_LIST} 字符）"
    for pkg in $pkgs; do
        if paused_or_stopped "$pkg"; then
            log "插入：$pkg 只剩残留的 started 流、实际已暂停 → 不动作"
            continue
        fi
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
                refresh_snap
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
    refresh_snap
    owners=$(direct_owner_pkgs)
    if [ -z "$owners" ]; then
        log "拔出后已是混音，扬声器有声，不动作"
        return
    fi
    if [ -f "$MODE_A_FLAG" ]; then
        err=$(direct_speaker_err)
        log "拔出后直通仍在（占用者：$(echo "$owners" | tr '\n' ' ')，err=${err:-无}），模式A：err 涨了才救"
        if [ -n "$err" ] && [ "$err" -ge "$ERR_LIMIT" ]; then
            log "静音自救：err=$err（实际没声），切混音"
        else
            return
        fi
    else
        log "拔出后直通仍在（占用者：$(echo "$owners" | tr '\n' ' ')），模式B：立刻切混音"
    fi
    for pkg in $owners; do
        if is_skipped "$pkg"; then
            log "切混音：$pkg 在 skip_list 里，跳过"
            continue
        fi
        if paused_or_stopped "$pkg"; then
            log "切混音：$pkg 处于暂停状态（只剩残留的直通流，没有出声）→ 不掐流、不续播"
            continue
        fi
        kill_pkg "$pkg"
        sleep 0.8
        if resume_pkg "$pkg"; then
            sleep 2
            refresh_snap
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

handle_switch() {
    while :; do
        cur=$(cat "$H2W" 2>/dev/null)
        [ -z "$cur" ] && return
        [ "$cur" = "$prev" ] && return
        old=$prev
        prev=$cur
        if [ "$old" = "0" ] && [ "$cur" != "0" ]; then
            on_plug "$cur"
        elif [ "$old" != "0" ] && [ "$cur" = "0" ]; then
            on_unplug
        fi
    done
}

prev=$(cat "$H2W" 2>/dev/null)
if [ -f "$MODE_A_FLAG" ]; then
    log "守护启动 v3.3（插拔瞬间掐流，插耳机出声紧跟提示音），h2w=$prev，模式A（扬声器允许直通，只在没声时救）"
else
    log "守护启动 v3.3（插拔瞬间掐流，插耳机出声紧跟提示音），h2w=$prev，模式B（扬声器一律混音，耳机一律直通）"
fi

if wait_ready; then
    log "settings 已就绪（等了约 ${READY_WAITED} 秒）"
else
    log "等 settings 超时（${READY_WAITED} 秒），先用缓存兜着"
fi
refresh_hires
log "已获授高清通道的 App（来源 $HIRES_SRC，$(printf '%s\n' "$HIRES_LIST" | grep -c .) 个）：$(printf '%s\n' "$HIRES_LIST" | tr '\n' ' ')"

# v2.7：这个设备的 /dev/input/event4 读不到 SW 事件（被 EventHub 独占），
# 改用 Telecom 的耳机路由日志作为事件源：每次插拔必打
#   "Wired headset connected" / "Wired headset disconnected"
# 仍然零轮询；日志流由 logd 唤醒，不产生周期唤醒。
JACK_DEV=$(getevent -pl 2>/dev/null | awk '/^add device/ {dev=$NF} /SW_HEADPHONE_INSERT/ {print dev; exit}')
[ -z "$JACK_DEV" ] && JACK_DEV=/dev/input/event4

log "v3.3 事件驱动（Telecom 耳机日志触发），不再轮询，h2w=$prev"

while true; do
    logcat -b system -s Telecom 2>/dev/null | while read -r line; do
        case "$line" in
            *"Wired headset connected"*|*"Wired headset disconnected"*)
                sleep 0.2
                refresh_hires
                handle_switch
                ;;
        esac
    done
    log "Telecom 日志监听中断，5 秒后重连"
    sleep 5
    # 重连时对齐一次：补上这 5 秒盲区里发生的插拔
    refresh_hires
    handle_switch
done