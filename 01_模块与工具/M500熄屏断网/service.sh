#!/system/bin/sh
# M500 熄屏断网省电 v5.4
# 作者：KingTaooooo
#
# 为什么做：M500 熄屏待机时 WiFi 与移动数据全程在线，实测一夜掉电 2.8%/小时
#   （qcom_rx_wakelock 两万余次唤醒、平均每 64 秒打断一次 suspend）。
#   飞傲、华为、realme、三星的通行做法都是"休眠默认不保持网络"，
#   而 M500 固件恰好是 wifi_sleep_policy=2（始终连接），本模块补上这一层。
#
# 行为：熄屏 DELAY 秒后断网，亮屏立即恢复，只恢复原本开着的那一路。
# 以下情况一律不动网络（保护优先于省电）：
#   1) 正在播放音频（PLAYING 与 BUFFERING 都算）
#   2) 刚停播不到 PLAY_GRACE 秒（切歌、缓冲间隙不断网）
#   3) 正在通话（mCallState=1/2）
#   4) HiByLink 手机遥控正连着（9012）、ADB over WiFi 正连着（5555）
#   5) 在共享网络：USB 共享 rndis0/usb0、蓝牙共享 bt-pan、热点 ap0/wlan1、投屏 p2p0
#   6) 最近还有活跃网络传输（NET_BUSY_KB 阈值，覆盖熄屏后台下载/备份）
#   7) 正在真充电（sys.m500.chg_online=1 且充电 IC 有实际充入电流；防假插电误判）
#   8) 距上次亮屏恢复不足 MIN_AWAKE 秒（防止频繁亮屏时反复开关更费电）
# v3.7：断网之后才起播（耳机按键/线控恢复播放）时，5 秒内把网要回来。
# v3.8：补通话、网络共享/投屏、活跃传输三项保护，扫描频率也降下来。
# v3.9：修 SELinux 拒绝读取背光（重启后策略重置，读 brightness 直接 Permission denied）。
#   开机靠模块 sepolicy.rule 持久生效，运行期再 --live 补一次；万一还读不到，
#   退回 dumpsys power 的 mWakefulness 判断，绝不把"读失败"当成"灭屏"。
# v4.0：修"亮屏后移动信号不恢复"。根因：熄屏写 global mobile_data 0 后，系统会把每张卡
#   自己的 mobile_data<N> 同步成 0（实测 mobile_data1=0），而恢复只写回 global 那一个键，
#   卡内键留在 0，于是全局看是"已开"、实际数据仍断着。现在断网前记录各卡键值，恢复时逐个写回。
# v4.1：查清"断数据"这一路在本机根本不生效 —— 写 global mobile_data 0 后 dumpsys connectivity
#   的 MOBILE 仍是 CONNECTED extra: ctnet，此时关 WiFi 再 ping 223.5.5.5 依然 2/2 通（28ms）；
#   svc data disable/enable 同样不拆 PDN。既然拦不住流量也省不了电，只会让卡内键残留 0，
#   就把 CUT_DATA 默认改成 0：熄屏只断 WiFi（这才是唯一真正省电的一路），
#   写开关那套逻辑保留但只在手动开 CUT_DATA=1 时执行。
# v4.3：单实例锁再加一层兜底。原来只校验 .lock/pid 里那一个 pid 是不是本模块，
#   一旦这个记录被覆盖或写失败，就查不到活实例，会 rm 锁目录再起一份，
#   变成两个守护同时断网/恢复、互相拆台。现在 pid 校验不通过时再扫一遍 /proc，
#   存在任何本模块 service.sh 实例就退出；MODDIR 也规范成绝对路径，相对路径启动同样能定位。
# v4.6：把"移动数据始终开启"关掉（mobile_data_always_on=0）。这是 ConnectivityService 的策略键，
#   和 v4.1 实测无效的 mobile_data 开关不是同一条路：为 1 时 WiFi 在线也要维持一条 ctnet PDN
#   （实测 network 100 MOBILE[LTE] CONNECTED extra: ctnet），为 0 后 10 秒内该 PDN 被拆，
#   只留 IMS PDN（通话/短信/运营商承载不受影响）。对照：努比亚同项为 0，小米保持 1，这里按待机功耗优先取 0。
# 周期开网：断网期间每 SYNC_INTERVAL 秒临时开网 SYNC_WINDOW 秒，让推送/同步跑一遍再断回去（0 关闭）。
# v4.7：修 v4.6 那条在开机时序上的失效。本守护起得比 SettingsProvider 就绪早，实测开机 4 分钟内
#   `settings get global mobile_data_always_on` 返回空，此时写 0 不生效，boot 完成后系统又把默认 1
#   写回来（日志留"读回 空"）。现在先等到能读到值再写、写后回读、失败最多重试 3 次；
#   另外每段熄屏再校验一次，防系统或三方应用改回 1（已为 0 时只读一次，开销可忽略）。
# v5.0：把"每 2 秒读一次背光"换成事件驱动、睡到有事才醒。原因：整机待机掉电里剩下能被我们
#   动的一路，就是这条轮询本身 —— 熄屏一夜约 1.4 万次 CPU 唤醒，其中绝大多数时候屏幕状态
#   根本没变（受限于 suspend，读一次 sysfs 就要把 CPU 从睡眠里拉出来一次）。两条事件路都试过，
#   结论钉在这里免得以后再走一遍：
#     ① busybox uevent 监听内核 netlink —— 背光 change 确实会上报（实测熄屏/亮屏各一条），
#       但 busybox 的 uevent 是"每条 notification fork 一次 PROG"，而本机 power_supply
#       每秒就有 2~6 条事件（实测 10 秒 60 条），fork 开销比 2 秒读一次背光还高，否决。
#     ② logcat -b events -s screen_toggled —— 采用，但只用来听"亮屏"这一个方向。
#       v4.7 注释里担心的"走管道会延迟回放缓冲区历史"已查明是 -T 参数问题：按
#       'MM-DD hh:mm:ss.mmm' 格式传就只输出该时刻之后的事件（实测启动后 4 秒内 0 行、
#       无任何回放）；传 epoch 秒反而无效并会静默回放全部历史，别用。
#       实测：亮屏那条（screen_toggled: 1）每次都能在 1 秒内到、并立刻把主进程从 nap 里叫醒；
#       熄屏那条（screen_toggled: 0）在 follow 模式下反复测都收不到（同一条换 logcat -d 读
#       缓冲区快照又明明在），所以熄屏方向不指望事件 —— 由亮屏态的低频对账 AWAKE_POLL 发现。
#       这样分工不影响效果：熄屏晚发现最多 AWAKE_POLL 秒（多等这几十秒不断网不损失什么），
#       而"亮屏必须马上有网"这一侧是即时的。
#   主循环因此改成"睡到有事才醒"：事件打断 nap 立即处置，另留低频对账兜底
#   （亮屏态 AWAKE_POLL 秒、熄屏断网态 IDLE_POLL 秒），事件通道哪天挂了也不会整夜不动作。
#   注意断网态仍保留 IDLE_POLL 级探测：断网之后才起播（耳机按键）没有可监听的系统事件，
#   只能靠这一档，所以它不能拉得太长，默认 10 秒（v3.7 的"起播几秒内要回网"靠它）。
# v5.1：修两处（2026-12-31 晨，用 12-30 夜整夜电池时间线查出，两条都有设备日志硬证据）：
#   ① 周期开网窗口失控：标称 60 秒的窗口实际跑了 40~57 分钟。窗口时长原来用 `nap 5` 数 12 次，
#      而 sleep 走的是不计挂起时间的时钟，深睡时被拉长成几分钟一轮。现在窗口起止都用
#      date +%s 差算，并给"播放中延长"设 SYNC_WINDOW_MAX 上限（默认 30 分钟），日志记实际秒数。
#      影响：后半夜 WiFi 整段在线，掉电从 120 分钟/1% 掉到 35 分钟/1%。
#   ② 断网态盲点：模块只认 CUT 标记，断网后不再看 WiFi 实际状态。05:33 断网后，06:00 起
#      电池历史里每 2 秒一条 "158 WLAN_CE_2" 硬唤醒，直到 07:00 亮屏 —— WiFi 被重新打开而模块不管。
#      现在断网态每 WIFI_RECHECK 秒（默认 60）回读 wifi_on，被打开就再关一次并记日志。
#   验证过 svc wifi disable 本身是生效的（wifi_on 1→0，ip link 里 wlan0 随之消失），
#   所以问题不在关闭命令，在"关了之后没人复核"。
# v5.2：关 WiFi 改成能自证。v5.1 的复核仍假设 svc 一定成功，实测量出它并没有：
#   12-31 07:06:24 记下"熄屏断网 wifi=1"，但 07:06-07:21 的电池历史里还有 499 次
#   "158 WLAN_CE_2" 硬唤醒（同一台机器、同一台电脑上在 adb shell 的 su 里执行同一条命令是成功的）。
#   现在 wifi_cut() 走两条路（svc wifi disable → cmd wifi set-wifi-enabled disabled），
#   最后以 settings 的 wifi_on 键回读为准；关不掉就写日志，不再假装断网成功。
# 参数：模块目录下 config 可覆盖，改完下一轮即生效，不用重启模块。

MODDIR=${0%/*}
[ "$MODDIR" = "$0" ] && MODDIR=.
MODDIR=$(cd "$MODDIR" 2>/dev/null && pwd) || MODDIR=/data/adb/modules/m500_netsleep
LOG=$MODDIR/netsleep.log
CUT=$MODDIR/.cut
SAVED=$MODDIR/.saved
SAVEDSUB=$MODDIR/.saved.simkeys
STAMP=$MODDIR/.lastawake

# 默认参数（config 可覆盖），每次熄灭判断前重新读取
load_config() {
    DELAY=90
    CUT_DATA=0                  # v4.1：本机实测写 mobile_data 0 后 PDN 不拆、关 WiFi 仍 ping 通，
                                #   即拦不住流量也不省电，还会让卡内键残留 0，故默认只断 WiFi
    MIN_AWAKE=300
    IGNORE_CHARGING=0           # 1 = 插着电也断网（默认插电不断，插电本来就不进 Doze）
    KEEP_PORTS="2334 15b3"      # 9012 HiByLink、5555 ADB（/proc/net 小写 hex）
    SYNC_INTERVAL=900           # 第一个开网窗口在熄屏多久后（0 = 不做周期开网）
    SYNC_WINDOW=60              # 每次开网窗口持续多少秒
    SYNC_GROW=1                 # 1 = 间隔按 15m→30m→1h→2h→4h 梯次拉长（同 Doze）；0 = 固定 SYNC_INTERVAL
    SYNC_MAX=14400              # 梯次拉长的上限（秒），默认 4 小时
    SYNC_WINDOW_MAX=1800        # v5.1：窗口内有播放时允许延长到的总时长上限（秒），默认 30 分钟
    WIFI_RECHECK=60             # v5.1：断网态回读 WiFi 开关的间隔（秒），发现被重新打开就再关一次
    PLAY_GRACE=60               # 停播后宽限秒数：对齐 AOSP Light Doze 维护窗口最小预算 1 分钟
    PLAY_PROBE=10               # dumpsys 类探测的节流间隔（秒）；单次数百毫秒，2 秒一次会打断 CPU 休眠
    NET_BUSY_KB=512             # 1 分钟内 wlan0 收发超过这个量(KB)视为活跃传输（128k 音频流约 960KB/分，推送心跳 <50KB/分）
    NET_IDLE=120                # 最后一次活跃传输后多少秒才允许断网
    ALWAYS_ON_OFF=1             # v4.7：1 = 把 global mobile_data_always_on 置 0（WiFi 在线时不保活蜂窝 ctnet PDN），0 = 不动
    EVENT_MODE=1                # v5.0：1 = 用 logcat screen_toggled 事件驱动（睡到有事才醒）；0 = 回退 v4.7 的 2 秒读背光轮询
    AWAKE_POLL=60               # 亮屏态的对账间隔（秒）。亮着屏本来就在耗电，这里只防事件丢失，不必更密
    IDLE_POLL=10                # 熄屏断网态的探测间隔（秒）：断网后起播没有可监听的系统事件，只能靠这一档
    # shellcheck disable=SC1091 # 配置在模块目录下，路径运行时拼出，故意动态 source
    [ -f "$MODDIR/config" ] && . "$MODDIR/config"
    # 事件通道没起来（EV_ON=0，例如 logcat 不可用）就退回 2 秒轮询，保证功能不残
    if [ "$EV_ON" != "1" ]; then
        AWAKE_POLL=2
        IDLE_POLL=2
    fi
}

# SELinux：Magisk 域默认读不了 vendor_sysfs_graphics 的背光节点（重启后策略会重置成默认，
# 实测重启后 cat brightness 直接 Permission denied）。模块根目录的 sepolicy.rule 负责开机持久生效，
# 这里再补一次 --live，保证当天/当次运行也生效，不必重启设备。
if [ -x /data/adb/magisk/magiskpolicy ]; then
    /data/adb/magisk/magiskpolicy --live "allow magisk vendor_sysfs_graphics file { read open getattr }" 2>/dev/null
fi
_scts=0
_sc=0

log() {
    echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"
    s=$(wc -c < "$LOG" 2>/dev/null)
    [ -n "$s" ] && [ "$s" -gt 32768 ] 2>/dev/null && mv -f "$LOG" "$LOG.1"
}

# 单实例保护（mkdir 是原子的）
# v4.2：不能只判 /proc/<pid> 存在 —— PID 会被系统复用。重启后 .lock/pid 里写的是上一次
#   运行时的 pid，那个号很可能已经被别的进程占了，于是新实例误判"已有守护在跑"，
#   静默 exit 0，整台机器就没有熄屏断网了（自检报"目录在但守护没起来"）。
# v4.5：判据统一改成"命令行整串完全相等"，并彻底删掉 cwd 兜底与 cmdline 包含匹配——
#   这两条正是开机后守护起不来的元凶：Magisk 执行 service.sh 时，执行层 shell 的 cwd 就是
#   模块目录、命令行里也含 service.sh，被当成"已有实例"→ 新实例 exit 0；模块目录在、
#   日志停在上次开机，实际整台机器没有熄屏断网（静默失效）。
#   真实例命令行恒整串等于  sh <绝对路径>（可带 busybox sh / /system/bin/sh 前缀）。
#   awk 里还必须同时排除 $2 == me：`_hit=$(ps|awk)` 的命令替换子 shell，命令行与守护进程
#   一字不差（Magisk 用 `busybox sh /路径` 起脚本），不排除就会把自家 fork 的子 shell
#   当成"已有实例"而 exit（实测命中 pid 正是这个子 shell，PPID=$$）。
_REAL="$MODDIR/service.sh"
_argv_of() { tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null; }
_is_mine() {
    case "$(_argv_of "$1")" in
        "sh $_REAL "|"busybox sh $_REAL "|"/system/bin/sh $_REAL ") return 0 ;;
    esac
    return 1
}
LOCKDIR=$MODDIR/.lock
if ! mkdir "$LOCKDIR" 2>/dev/null; then
    oldpid=$(cat "$LOCKDIR/pid" 2>/dev/null)
    [ "$oldpid" = "$$" ] && oldpid=
    alive=0
    if [ -n "$oldpid" ] && [ -d "/proc/$oldpid" ] && _is_mine "$oldpid"; then
        alive=1
    fi
    # pid 文件不能代表唯一真相——它被覆盖过/写失败过，就查不到活实例，会 rm 掉锁目录再起
    # 新实例，出现两个守护同时断网与恢复（互相拆台）。这里用一次 ps 复核，判据与上面一致。
    if [ "$alive" = "0" ]; then
        _hit=$(/system/bin/ps -A -o PID,PPID,ARGS 2>/dev/null | awk -v w="$_REAL" -v me="$$" '
            $1 ~ /^[0-9]+$/ && $1 != me && $2 != me {
                line = $0
                sub(/^[ \t]*[0-9]+[ \t]+[0-9]+[ \t]+/, "", line)
                if (line == "sh " w || line == "busybox sh " w || line == "/system/bin/sh " w) { print $1; exit }
            }')
        [ -n "$_hit" ] && alive=1
    fi
    [ "$alive" = "1" ] && exit 0
    rm -rf "$LOCKDIR"
    mkdir "$LOCKDIR" 2>/dev/null || exit 0
fi
echo $$ > "$LOCKDIR/pid"

# ---------- 事件通道（v5.0） ----------
# 常驻一个 logcat 只在亮灭时出数据；FIFO 读用 shell 内建 read，不额外 fork。
# logcat 死了由内层 while 结束 → sleep 3 → 重新拉起；整个子 shell 死了由 ev_check 重启。
EV_FIFO=$MODDIR/.ev.fifo
EV_PID=
EV_ON=0
_ev=0
trap '_ev=1' USR1

ev_start() {
    [ "$EVENT_MODE" = "1" ] || return 0
    ev_stop
    ev_kill_fifo
    [ -p "$EV_FIFO" ] || mkfifo "$EV_FIFO" 2>/dev/null || return 0
    (
        trap 'kill $LOGPID 2>/dev/null; exit 0' TERM INT
        LOGPID=
        # 认住启动时那一个主进程：pid 文件被改成别的实例、或那个 pid 已经没了，都立刻退。
        _main=$(cat "$LOCKDIR/pid" 2>/dev/null)
        while :; do
            # 主进程没了就自己退出：不然主进程被 kill -9 之后（EXIT trap 不执行），
            # 这个子 shell 会成孤儿、每 3 秒重新拉一个 logcat，还和下一个实例抢同一个 FIFO。
            _op=$(cat "$LOCKDIR/pid" 2>/dev/null)
            [ "$_op" = "$_main" ] || exit 0
            [ -n "$_main" ] && kill -0 "$_main" 2>/dev/null || exit 0
            # -T 必须用 'MM-DD hh:mm:ss.mmm' 格式：只输出该时刻之后的事件，避免把缓冲区里
            # 上一条亮屏事件当成本次亮屏（那会导致"刚亮过屏"永真、整夜不断网）。
            _t=$(date '+%m-%d %H:%M:%S.000')
            logcat -b events -s screen_toggled -T "$_t" > "$EV_FIFO" 2>/dev/null &
            LOGPID=$!
            # 读端必须用 exec 常开：写成 `while read; done < $FIFO` 时每轮迭代都会重开一次
            # FIFO，logcat 那边会收到 EPIPE 直接退出（实测只能拿到第一条事件）。
            exec 9< "$EV_FIFO"
            while IFS= read -r _l <&9; do
                # 用 pid 文件发信号，不用 $$：子 shell 里 $$ 的语义各 shell 不一致（实测
                # 在本机这套组合下打不到主进程），pid 文件是唯一可靠的收件人地址。
                _mp=$(cat "$LOCKDIR/pid" 2>/dev/null)
                [ -n "$_mp" ] && kill -USR1 "$_mp" 2>/dev/null
            done
            exec 9<&-
            kill $LOGPID 2>/dev/null
            wait $LOGPID 2>/dev/null
            sleep 3
        done
    ) &
    EV_PID=$!
    sleep 1
    if kill -0 "$EV_PID" 2>/dev/null; then
        EV_ON=1
    else
        EV_ON=0
        EV_PID=
        log "事件通道没起来，退回 2 秒轮询"
    fi
}

ev_stop() {
    # 先杀子 shell 手里的 logcat，再杀子 shell 本身：只 kill 子 shell 的话，logcat 会成孤儿
    # 继续挂在同一个 FIFO 上抢事件（实测见过两个 logcat 同时读，谁抢到算谁的，事件就丢了）。
    if [ -n "$EV_PID" ]; then
        for _c in $(/system/bin/ps -A -o PID,PPID 2>/dev/null | awk -v pp="$EV_PID" '$2 == pp {print $1}'); do
            kill "$_c" 2>/dev/null
        done
        kill "$EV_PID" 2>/dev/null
    fi
    EV_PID=
    EV_ON=0
}

# 清掉上一轮遗留的事件监听（异常退出/被杀后留下的孤儿 logcat）。只认"-T MM-DD hh:mm:ss.000"
# 这种正确格式的 screen_toggled 监听：那只能是我们自己起的（别的模块那几个是 -T 1 的无效写法）。
ev_cleanup() {
    for p in $(/system/bin/ps -A -o PID,ARGS 2>/dev/null | awk '/screen_toggled -T [0-9][0-9]-/ && !/awk/ {print $1}'); do
        kill "$p" 2>/dev/null
    done
}

# 把任何还抓着事件 FIFO 的进程全杀掉（读端和写端都算）。这是最后一道保险：只要有一份
# 上一轮的通道没死干净，两个读端就会抢同一个 FIFO，事件谁抢到算谁的 —— 实测踩过这个坑，
# 表现是"亮屏后要等兜底轮询才恢复"。用 busybox fuser 找（原生扫 /proc，毫秒级）；
# 别用 `ls -l /proc/*/fd` 再 awk —— 实测在开机后进程多的时候要跑一两分钟，把启动拖死。
ev_kill_fifo() {
    [ -p "$EV_FIFO" ] || return 0
    _bb=/debug_ramdisk/.magisk/busybox/busybox
    [ -x "$_bb" ] || return 0
    "$_bb" fuser -k "$EV_FIFO" >/dev/null 2>&1
    sleep 1
}

ev_check() {
    [ "$EV_ON" = "1" ] || return 0
    kill -0 "$EV_PID" 2>/dev/null && return 0
    log "事件通道已退出，重启"
    ev_start
}

# 睡到被事件打断，或睡满 _d 秒。事件驱动的核心：全程只有一个 sleep 子进程在等，
# 屏幕状态不变就一次都不醒（这是把待机唤醒从每分钟 30 次降下来的那一处）。
nap() {
    _d=$1
    case "$_d" in ''|*[!0-9]*) _d=2 ;; esac
    [ "$_d" -le 0 ] && { _ev=0; return 0; }
    if [ "$_ev" = "1" ]; then
        _ev=0
        return 0
    fi
    if [ "$EV_ON" != "1" ]; then
        sleep "$_d"
        return 0
    fi
    sleep "$_d" &
    _sp=$!
    wait $_sp 2>/dev/null
    kill $_sp 2>/dev/null
    wait $_sp 2>/dev/null
    # 被事件打断时打一个标记：亮屏那一瞬间背光还是 0（面板还没抬起来，实测读到 0），
    # 直接判断会当成"还在熄屏"又睡回去。主循环看到这个标记先补 1 秒再判断。
    [ "$_ev" = "1" ] && _just=1
    _ev=0
}

# ---------- 状态探测 ----------

brightness() {
    # 用内建 read 读，不再 fork 一个 cat：这条路径在熄屏态每 IDLE_POLL 秒走一次，
    # 省掉 fork/exec 就是每次省十几毫秒的 CPU 醒着时间。
    _b=
    IFS= read -r _b < /sys/class/backlight/panel0-backlight/brightness 2>/dev/null && printf '%s' "$_b"
}

screen_on() {
    v=$(brightness)
    if [ -n "$v" ]; then
        [ "$v" != "0" ] && return 0
        return 1
    fi
    # 读不到背光（SELinux 拦了 vendor_sysfs_graphics）时退回 PowerManager 状态兜底，
    # 5 秒缓存一次，避免每轮都跑 dumpsys power。绝不能在这里默认成"灭屏"，
    # 否则用户亮着屏用也会被当成熄屏，5 分钟后突然断网。
    _sn=$(date +%s)
    if [ $((_sn - _scts)) -ge 5 ] 2>/dev/null; then
        _scts=$_sn
        if timeout 5 dumpsys power 2>/dev/null | grep -qm1 -e "mWakefulness=Awake" -e "mWakefulness=Dreaming"; then
            _sc=1
        else
            _sc=0
        fi
    fi
    [ "$_sc" = "1" ] && return 0
    return 1
}

charging() {
    # 只看真供电：M500 有"假插电"（dumpsys 报 powered=true 但实际没插线）现象。
    # 厂商 prop 只是必要条件，还要充电 IC 有真实充入电流才算数；
    # 否则一次假插电会让这整夜都不动作，等于白装。
    [ "$IGNORE_CHARGING" = "1" ] && return 1
    [ "$(getprop sys.m500.chg_online 2>/dev/null)" = "1" ] || return 1
    st=$(cat /sys/class/power_supply/cw2015/status 2>/dev/null)
    [ "$st" = "Full" ] && return 0
    cur=$(cat /sys/class/power_supply/mp2731-charger/current_now 2>/dev/null)
    [ -n "$cur" ] || return 0
    [ "$cur" -ge 30000 ] 2>/dev/null && return 0
    return 1
}

playing() {
    # PLAYING=3，BUFFERING=6（切歌/缓冲也算在播，否则间隙会被判定为"没在播"而断网）。
    # 加 timeout：dumpsys 写管道被 grep 提前关掉时会报 Broken pipe 并挂住调用方。
    timeout 5 dumpsys media_session 2>/dev/null | grep -qm1 -e "state=PLAYING(3" -e "state=BUFFERING(6"
}

call_active() {
    # 通话中不断网：M500 插卡能打电话，熄屏贴耳时屏幕是灭的，别把正在通话的网络掐了
    timeout 4 dumpsys telephony.registry 2>/dev/null | grep -qm1 -e "mCallState=1" -e "mCallState=2"
}

# 在共享网络或投屏时不断网：这些接口一旦 UP 就说明有别的设备在用这台机器的网
#   rndis0/usb0 = USB 网络共享，bt-pan = 蓝牙共享，ap0/wlan1 = 热点，p2p0/p2p-wlan0-0 = WiFi Direct/投屏
sharing() {
    ip -o link show 2>/dev/null | awk -v names=" ap0 wlan1 rndis0 usb0 bt-pan p2p0 p2p-wlan0-0 " '
        {
            n = $2
            sub(/[@:].*/, "", n)
            if (index(names, " " n " ") > 0 && $0 !~ /state DOWN/) f = 1
        }
        END { exit f ? 0 : 1 }'
}

# 有局域网设备把服务连走了（HiByLink 手机遥控 / WiFi ADB）时不动网，
# 否则灭屏一断，手机端遥控就掉线，体验比省那点电重要
port_busy() {
    est=$(
        for f in /proc/net/tcp /proc/net/tcp6; do
            [ -r "$f" ] && awk 'NR>1 && $4=="01"{print $2}' "$f" 2>/dev/null
        done | tr '[:upper:]' '[:lower:]'
    )
    [ -z "$est" ] && return 1
    for p in $KEEP_PORTS; do
        pl=$(echo "$p" | tr '[:upper:]' '[:lower:]')
        echo "$est" | grep -q ":$pl\$" && return 0
    done
    return 1
}

# wlan0 累计收发字节，用来判断"后台还有大流量在跑"（下载、备份、投屏）
net_bytes() {
    awk '$1 == "wlan0:" { print $2 + $10; exit }' /proc/net/dev 2>/dev/null
}

recent_awake() {
    [ -f "$STAMP" ] || return 1
    t=$(cat "$STAMP" 2>/dev/null)
    [ -n "$t" ] || return 1
    now=$(date +%s)
    [ $((now - t)) -lt "$MIN_AWAKE" ]
}

wifi_on() {
    # 用 settings 里的开关状态判断：dumpsys wifi 输出很大，grep -q 提前关管道会把它挂住
    [ "$(settings get global wifi_on 2>/dev/null)" = "1" ]
}

data_on() {
    [ "$(settings get global mobile_data 2>/dev/null)" = "1" ]
}

# v4.6：关掉"移动数据始终开启"。M500 出厂是 1（AOSP 默认），WiFi 在线时 modem 仍要维持
#   一条 ctnet PDN（实测 network 100 MOBILE[LTE] CONNECTED extra: ctnet），熄屏后这条 PDN
#   的保活与心跳是一条多余唤醒路径。置 0 后实测 10 秒内 ctnet 被拆，只剩 IMS（通话不受影响）。
always_on_off() {
    [ "$ALWAYS_ON_OFF" = "1" ] || return 0
    # 开机时这个守护比 SettingsProvider 就绪得早：实测开机 4 分钟内读该键返回空，
    # 此时写 0 也不生效，而 boot 完成后系统会把默认 1 写回来（日志留"读回 空"就是这一条）。
    # 所以先等到能读到值（最多 120 秒），再写、写后回读，失败最多重试 3 次。
    _i=0
    cur=
    while [ "$_i" -lt 24 ]; do
        cur=$(settings get global mobile_data_always_on 2>/dev/null)
        [ -n "$cur" ] && break
        sleep 5
        _i=$((_i + 1))
    done
    [ "$cur" = "0" ] && return 0
    _try=0
    v=
    while [ "$_try" -lt 3 ]; do
        settings put global mobile_data_always_on 0 2>/dev/null
        sleep 2
        v=$(settings get global mobile_data_always_on 2>/dev/null)
        [ "$v" = "0" ] && break
        _try=$((_try + 1))
    done
    if [ "$v" = "0" ]; then
        log "蜂窝始终开启：${cur:-空} -> 0（WiFi 在线时不再保活 ctnet PDN）"
    else
        log "蜂窝始终开启：写入未生效（读回 ${v:-空}，重试 ${_try} 次）"
    fi
}

# 刷新探测缓存：开关类（读 sysfs / proc / ip）每轮都查，走 dumpsys 的两项按给定间隔节流。
# dumpsys 单次几百毫秒，跑得太密会不断打断 CPU 休眠，反而费电。
refresh_probe() {
    _pi=${1:-$PLAY_PROBE}
    _pn=$(date +%s)
    charging && H_CHARGE=1 || H_CHARGE=0
    port_busy && H_PORT=1 || H_PORT=0
    sharing && H_SHARE=1 || H_SHARE=0
    if [ $((_pn - last_hprobe)) -ge "$_pi" ]; then
        last_hprobe=$_pn
        if playing; then
            H_PLAY=1
            last_play=$_pn
        else
            H_PLAY=0
        fi
        call_active && H_CALL=1 || H_CALL=0
    fi
    # 活跃传输：把两次采样之间的增量折算成"每分钟 KB"再比阈值
    _gap=$((_pn - last_netsamp))
    [ "$_gap" -le 0 ] && _gap=1
    _cur=$(net_bytes)
    if [ -n "$_cur" ] && [ -n "$last_bytes" ] && [ "$_cur" -ge "$last_bytes" ] 2>/dev/null; then
        # shellcheck disable=SC2017 # 分步整数是故意的：先 /1024 去掉字节尾数，再 *60/_gap 得 KB/min
        _kb=$(( (_cur - last_bytes) / 1024 * 60 / _gap ))
        [ "$_kb" -ge "$NET_BUSY_KB" ] 2>/dev/null && last_net_active=$_pn
    fi
    [ -n "$_cur" ] && last_bytes=$_cur
    last_netsamp=$_pn
}

# ---------- 断网 / 恢复 ----------

# v5.3：关 WiFi 必须能自证。实测 12-31 07:06:24 记"熄屏断网 wifi=1"之后，07:06-07:21 这 15 分钟
#   电池历史里仍有 499 次 "158 WLAN_CE_2" 硬唤醒 —— svc wifi disable 在当前执行环境里没生效，
#   进程却无从得知，整夜都以为网已断（同一台机器在 adb shell 的 su 下执行是同一条命令，成功）。
#   同日 08:24:32 用 cmd wifi 关掉后，adb over WiFi 立刻掉线（真断了）；08:28:37 亮屏恢复时
#   用 svc wifi enable 又没把网要回来（wifi_on 回读仍为 0）——svc 双向都靠不住。
#   所以两个方向都改成 cmd wifi 优先、svc 兜底，并以 settings 的 wifi_on 键回读为准。
wifi_cut() {
    /system/bin/cmd wifi set-wifi-enabled disabled 2>/dev/null
    if [ "$(/system/bin/settings get global wifi_on 2>/dev/null)" = "1" ]; then
        /system/bin/svc wifi disable 2>/dev/null
    fi
    [ "$(/system/bin/settings get global wifi_on 2>/dev/null)" = "1" ] && return 1
    return 0
}

wifi_back() {
    /system/bin/cmd wifi set-wifi-enabled enabled 2>/dev/null
    if [ "$(/system/bin/settings get global wifi_on 2>/dev/null)" = "0" ]; then
        /system/bin/svc wifi enable 2>/dev/null
    fi
    [ "$(/system/bin/settings get global wifi_on 2>/dev/null)" = "0" ] && return 1
    return 0
}

cut_net() {
    w=0; d=0
    wifi_on && w=1
    [ "$CUT_DATA" = "1" ] && data_on && d=1
    if [ "$w" = "0" ] && [ "$d" = "0" ]; then
        return 0
    fi
    echo "$w$d" > "$SAVED"
    if [ "$w" = "1" ]; then
        wifi_cut || log "熄屏断网：WiFi 关闭未生效（wifi_on 回读仍为 1，svc 与 cmd 都没关掉）"
    fi
    if [ "$d" = "1" ]; then
        # v4.1 实测（2026-12-29）：这台机器上写 global mobile_data 0 之后
        #   ① dumpsys connectivity 的 MOBILE 通道仍是 CONNECTED extra: ctnet（PDN 不拆）；
        #   ② 此时再关 WiFi，ping 223.5.5.5 仍是 2/2 通、28ms。
        #   也就是说写开关拦不住流量、省不了电，只会让每张卡自己的 mobile_data<N>
        #   残留成 0（第一次"亮屏后移动信号不恢复"的来源）。所以 CUT_DATA 默认 0。
        #   若有人手动打开 CUT_DATA=1，仍按下面这套"记录→写 0→按记录写回"的流程走，
        #   保证卡内键不会残留 0。
        settings list global 2>/dev/null | awk -F= '/^mobile_data[0-9]+=/{print $1}' > "$SAVEDSUB.keys"
        : > "$SAVEDSUB"
        # shellcheck disable=SC2013 # keys 文件每行一个不含空格的键名，按词分割正是想要的
        for k in $(cat "$SAVEDSUB.keys" 2>/dev/null); do
            echo "$k=$(settings get global "$k")" >> "$SAVEDSUB"
            settings put global "$k" 0 2>/dev/null
        done
        settings put global mobile_data 0 2>/dev/null
    fi
    touch "$CUT"
    log "熄屏断网 wifi=$w data=$d"
}

restore_net() {
    [ -f "$CUT" ] || return 0
    s=$(cat "$SAVED" 2>/dev/null)
    if [ -z "$s" ]; then
        rm -f "$CUT"
        return 0
    fi
    w=$(echo "$s" | cut -c1)
    d=$(echo "$s" | cut -c2)
    _wmsg=
    if [ "$w" = "1" ]; then
        wifi_back || _wmsg="（WiFi 未能恢复，wifi_on 回读仍为 0）"
    fi
    _bad=0
    if [ "$d" = "1" ]; then
        settings put global mobile_data 1 2>/dev/null
        # 按断网前的记录把每张卡写回去；断网后才出现的键（断网前不存在，原值不可知）
        # 按默认开处理。用户断网期间手动改过的，以记录为准、以现场为准都记日志。
        for k in $(settings list global 2>/dev/null | awk -F= '/^mobile_data[0-9]+=/{print $1}'); do
            v=$(grep -m1 "^$k=" "$SAVEDSUB" 2>/dev/null | cut -d= -f2-)
            [ -z "$v" ] && v=1
            settings put global "$k" "$v" 2>/dev/null
            [ "$(settings get global "$k")" = "0" ] && _bad=$((_bad + 1))
        done
    fi
    rm -f "$SAVEDSUB" "$SAVEDSUB.keys"
    rm -f "$CUT"
    _msg="恢复 wifi=$w data=$d${_wmsg}"
    [ "$_bad" -gt 0 ] 2>/dev/null && _msg="$_msg（卡内数据键仍有 ${_bad} 个为 0）"
    log "${1:-亮屏}$_msg"
}

guard() {
    [ -f "$MODDIR/off" ] && { log "off 存在，跳过"; return 1; }
    [ -f "$MODDIR/keepnet" ] && { log "keepnet 存在，跳过"; return 1; }
    refresh_probe "${1:-$PLAY_PROBE}"
    [ "$H_CHARGE" = "1" ] && { log "充电中，跳过"; return 1; }
    [ "$H_PLAY" = "1" ] && { log "播放中，跳过"; return 1; }
    if [ "$PLAY_GRACE" -gt 0 ] 2>/dev/null && [ "$last_play" -gt 0 ] 2>/dev/null; then
        if [ $(($(date +%s) - last_play)) -lt "$PLAY_GRACE" ]; then
            log "刚停播 ${PLAY_GRACE}s 内，跳过"
            return 1
        fi
    fi
    [ "$H_CALL" = "1" ] && { log "通话中，跳过"; return 1; }
    [ "$H_PORT" = "1" ] && { log "HiByLink/ADB 连着，跳过"; return 1; }
    [ "$H_SHARE" = "1" ] && { log "在共享网络/投屏，跳过"; return 1; }
    if [ "$NET_IDLE" -gt 0 ] 2>/dev/null && [ "$last_net_active" -gt 0 ] 2>/dev/null; then
        if [ $(($(date +%s) - last_net_active)) -lt "$NET_IDLE" ]; then
            log "网络仍有活跃传输，跳过"
            return 1
        fi
    fi
    recent_awake && { log "刚亮过屏，跳过"; return 1; }
    return 0
}

# 熄屏断网期间临时开网 SYNC_WINDOW 秒，让推送/同步跑一遍，然后重新断网。
# 窗口内一旦亮屏就交回主循环按正常流程恢复，不再重新断网。
# v5.1 修：窗口时长改用实时时钟（date +%s）算，不再用 `nap 5` 数 12 次。
#   原因：nap 里的 sleep 走的是不计挂起时间的时钟，设备深睡时"5 秒"会被拉成几分钟；
#   实测标称 60 秒的窗口跑成了 40~57 分钟（12-31 夜 01:21→02:13、02:44→03:24、04:35→05:33），
#   整段 WiFi 在线，把后半夜掉电从 67 分钟/1% 拖到 35 分钟/1%。
#   同时给"播放中延长"加总时长上限 SYNC_WINDOW_MAX，避免会话卡在 BUFFERING 时把窗口拖成整夜。
open_window() {
    keep=$(cat "$SAVED" 2>/dev/null)
    log "周期开网：开 ${SYNC_WINDOW}s"
    restore_net "周期开网"
    _w0=$(date +%s)
    _wlim=$SYNC_WINDOW
    while :; do
        _now=$(date +%s)
        _el=$((_now - _w0))
        [ "$_el" -ge "$_wlim" ] && break
        _rem=$((_wlim - _el))
        [ "$_rem" -gt 5 ] && _rem=5
        [ "$_rem" -lt 1 ] && _rem=1
        nap "$_rem"
        if screen_on; then
            log "周期开网：窗口内亮屏，转入正常恢复"
            return 0
        fi
        if playing; then
            if [ "$_wlim" -lt "$SYNC_WINDOW_MAX" ] 2>/dev/null; then
                _wlim=$SYNC_WINDOW_MAX
                log "周期开网：检测到播放，窗口最多延长到 ${SYNC_WINDOW_MAX}s"
            fi
        fi
    done
    [ -n "$keep" ] && echo "$keep" > "$SAVED"
    _actual=$(($(date +%s) - _w0))
    if guard 1; then
        log "周期开网：窗口结束（实际 ${_actual}s），重新断网"
        cut_net
    else
        log "周期开网：窗口结束（实际 ${_actual}s），保护项生效，保持联网"
    fi
}

trap 'ev_stop; rm -rf "$LOCKDIR"' EXIT
trap 'exit 0' TERM INT
# 开机自愈：上次断网后没等到亮屏（异常重启/进程被杀）先把网络恢复
if [ -f "$CUT" ]; then
    restore_net
    log "开机自愈：上次断网未恢复，已先恢复"
fi

# 顺序有讲究：ev_start 要读 EVENT_MODE，所以先 load_config；事件通道起来后再 load_config
# 算一次，让 AWAKE_POLL/IDLE_POLL 按"事件通道到底开没开"取到正确值（没开就退回 2 秒轮询）。
load_config
always_on_off
ev_cleanup
ev_start
load_config

log "启动 v5.4（事件驱动：熄屏 ${DELAY}s 断网 / 亮屏即恢复 / 断网起播 ${IDLE_POLL}s 内要回网络 / 播放·通话·遥控·共享·活跃传输·充电·热点 全不停）事件通道=$([ "$EV_ON" = "1" ] && echo 开 || echo 关)"

# ---------- 主循环：睡到被事件打断或到点对账，状态切换就地处理 ----------
off_ts=0
last_sync=0
gap=0
last_hprobe=0
last_netsamp=0
last_bytes=
last_play=0
last_net_active=0
last_wchk=0
H_CHARGE=0
H_PLAY=0
H_CALL=0
H_PORT=0
H_SHARE=0
_just=0

while true; do
    if [ "$_just" = "1" ]; then
        _just=0
        sleep 1
    fi
    ev_check
    if screen_on; then
        if [ "$off_ts" != "0" ]; then
            restore_net
            date +%s > "$STAMP"
            off_ts=0
            last_sync=0
            gap=0
            last_hprobe=0
            last_play=0
            H_PLAY=0
            H_CALL=0
        fi
        nap "$AWAKE_POLL"
        continue
    fi
    load_config
    now=$(date +%s)
    if [ "$off_ts" = "0" ]; then
        off_ts=$now
        last_sync=$now
        gap=$SYNC_INTERVAL
        # v4.7：每段熄屏再校验一次，防止系统或三方应用把它改回 1（已是 0 时只读一次就返回）
        always_on_off
        now=$(date +%s)
    fi
    if [ $((now - off_ts)) -lt "$DELAY" ]; then
        # 熄屏等待期：一次睡到 DELAY 到点（事件可打断），不再每 2 秒醒一次
        _rem=$((off_ts + DELAY - now))
        [ "$_rem" -lt 1 ] && _rem=1
        nap "$_rem"
        continue
    fi
    if [ -f "$CUT" ]; then
        # 已断网：先看是不是有人开始播了（熄屏听歌、耳机按键起播、线控恢复）。
        # 断网后起播没有系统事件可监听，只能靠这一档探测，所以间隔不能太长。
        refresh_probe "$IDLE_POLL"
        if [ "$H_PLAY" = "1" ]; then
            log "断网中检测到播放，恢复网络"
            restore_net "播放"
            last_sync=$now
            nap "$IDLE_POLL"
            continue
        fi
        if [ "$H_CALL" = "1" ]; then
            log "断网中检测到通话，恢复网络"
            restore_net "通话"
            last_sync=$now
            nap "$IDLE_POLL"
            continue
        fi
        # v5.1：断网态复核 WiFi 开关。模块原来只认 CUT 标记，断网后不再看 WiFi 实际状态，
        #   一旦被系统或三方应用重新打开，整段都不管。12-31 夜 05:33 断网后，06:00 起出现
        #   每 2 秒一次 "158 WLAN_CE_2" 硬唤醒直到 07:00 亮屏，就是这个盲点。
        _saved_w=$(cat "$SAVED" 2>/dev/null | cut -c1)
        if [ "$_saved_w" = "1" ] && [ $((now - last_wchk)) -ge "$WIFI_RECHECK" ] 2>/dev/null; then
            last_wchk=$now
            if wifi_on; then
                log "断网态：WiFi 被重新打开，重新关闭"
                wifi_cut || log "断网态：重新关闭仍未生效"
            fi
        fi
        # 其余时间只在到点时开一个同步窗口
        [ "$gap" -gt 0 ] 2>/dev/null || gap=$SYNC_INTERVAL
        if [ "$SYNC_INTERVAL" -gt 0 ] && [ $((now - last_sync)) -ge "$gap" ]; then
            open_window
            last_sync=$(date +%s)
            if [ "$SYNC_GROW" = "1" ]; then
                gap=$((gap * 2))
                [ "$gap" -gt "$SYNC_MAX" ] && gap=$SYNC_MAX
            fi
        fi
        nap "$IDLE_POLL"
        continue
    fi
    # 还没断网（时间没到 / 有阻碍）：判定一次是否该断，然后按 60 秒的节奏再看。
    # 这一档不该用 IDLE_POLL 的 10 秒 —— 网还在，没什么急事；用 10 秒只会每 10 秒
    # 跑一遍 guard（里面是 dumpsys），还会每 10 秒写一条"跳过"日志。
    guard && cut_net
    last_sync=$(date +%s)
    nap "$AWAKE_POLL"
done
