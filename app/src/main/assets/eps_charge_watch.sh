#!/system/bin/sh
# ============================================================
#  ExtremePowerSaver · 守护进程
#
#  功能一 · 插电自动退出超级省电
#           + 充电中处于超级省电且电量 > 77% → 退出超级省电（没在用手机时顺带息屏）
#  功能二 · 闲置息屏：连续 N 秒没有任何触屏 → 回桌面 + 息屏
#           （超级省电模式下不生效，由本脚本主动跳过）
#  功能三 · 息屏归位主屏：在桌面但不在第一页时息屏，N 秒后把桌面翻回主页面，
#           全程屏幕保持黑屏；N 秒内重新亮屏则保持原样
#  功能四 · 屏蔽 NFC 刷卡页（彩蛋）：刷门禁时不再弹出「请靠近读卡器」整页 UI，
#           卡模拟本身不受影响
#  功能五 · 飞行模式只断 SIM（兜底）：开飞行模式时把被系统关掉的 WiFi/蓝牙
#           按开之前的原状态恢复；与 Vector 的 system_server hook 互补
#  功能六 · 流量守护：没有可用 WiFi（未连接 / 连了但没网）时自动开飞行模式；
#           手动关飞行模式并让移动数据连上后给 120 秒，第一次 120 秒到点仍无网
#           再次开飞行模式；第二次手动放行后本轮不再自动开。每次手动打开移动数据
#           起累计满 20 MB 立即关闭移动数据（优先级最高）。连上有网 WiFi 只清零轮次，
#           不自动关飞行模式、不恢复 SIM。
#
#  由 App 安装到 /data/adb/service.d/ ，开机由 Magisk 以 root 启动
#  也可被 App 立即手动拉起
#
#  自毁：脚本不在 APK 里，卸载 App 带不走它。所以每次开机与运行期间
#        都会检查 App 还在不在（看 /data/app 的 APK 目录 + pm path）；
#        确认已卸载就还原 NFC 组件、杀掉自己的子进程、删掉自己。
#        （这就是「App 卸载了功能还在」的原因）
#
#  关键设计：
#  1) 启动后立刻 setsid 自我脱离到新 session，然后父进程退出。
#     Magisk 的 boot stage 会 wait 脚本结束，若一直阻塞会被连带回收，
#     所以必须「脱壳」成独立会话进程。
#  2) 稳态零额外开销：
#     - 充电检测只看 /sys/class/power_supply/*/online（内核 sysfs）
#     - 用 shell 内建 read 读数，不 fork 任何进程
#     - 只有「刚插上电」或「充电中每 10 秒」才调用 settings / content
#     - 不持有 wakelock，设备睡眠时循环随 CPU 一起挂起，不产生唤醒
#  3) 触屏检测用「阻塞读」而不是轮询：
#     - dd 阻塞在 /dev/input/eventN 上，有事件立刻返回，无事件一直睡在内核里
#     - 外层套 timeout N，N 秒内一次事件都没有才判定为空闲
#     - 全程零轮询、零 CPU 占用，比定时读 /proc/interrupts 靠谱得多
#       （后者依赖中断名，跨机型基本对不上）
# ============================================================

export PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:$PATH

# 脚本版本：App 侧会比对，不一致就自动重装覆盖（否则老脚本永远不升级）
EPS_SCRIPT_VERSION=23

PIDFILE=/data/local/tmp/eps_charge_watch.pid
IDLEPIDFILE=/data/local/tmp/eps_charge_watch.idle.pid
RESETPIDFILE=/data/local/tmp/eps_charge_watch.reset.pid
FLIGHTPIDFILE=/data/local/tmp/eps_charge_watch.flight.pid
TRAFFICPIDFILE=/data/local/tmp/eps_charge_watch.traffic.pid
TRAFFIC_STATE=/data/local/tmp/eps_charge_watch.traffic.state
SKIPFILE=/data/local/tmp/eps_charge_watch.reset.skip
LOG=/data/local/tmp/eps_charge_watch.log
CFG=/data/local/tmp/eps_charge_watch.cfg
URI=content://com.miui.powercenter.powersaver

# ---- NFC 刷卡页（小米智能卡）----
# 刷门禁时把整页「请靠近读卡器」顶到前台的就是这个 Activity。
# 它只负责界面，NFC 卡模拟走 SE 服务，所以 disable 它不影响刷卡。
# 代价：双击电源键唤起刷卡页用的是同一个 Activity，会一起失效。
NFC_COMP=com.miui.tsmclient/com.miui.tsmclient.ui.quick.DoubleClickActivity
# 标记「这个组件是本脚本关掉的」。只有带标记才敢在关掉功能/卸载时重新启用，
# 否则会覆盖用户自己通过别的方式做的设置。
NFC_MARK=/data/local/tmp/eps_charge_watch.nfc

# 应用包名与自身路径：用于「App 已卸载 → 自毁」
APP_PKG=com.example.extremepowersaver
SELF="$0"

# 「静默翻页」期间压背光的开关文件。存在 = 那个忙等循环继续把背光写成 0。
# 它必须比进程活得久一点：万一 watcher 被 kill，只要删掉这个文件，
# 循环下一轮就会自己退出，不会把屏幕永久按黑。
HOLDFILE=/data/local/tmp/eps_charge_watch.hold

# ---- 默认值：四个功能都开（App 会写 cfg 覆盖）----
ENABLE_CHARGE=1
ENABLE_IDLE=1
ENABLE_RESET=1
ENABLE_NFC=1
ENABLE_FLIGHT=1
ENABLE_TRAFFIC=1
IDLE_TIMEOUT=447

# ---- 流量守护参数 ----
# 无可用 WiFi 需连续确认多久才判定为「真的没网」，避免 WiFi 切换瞬断误开飞行模式
TRAFFIC_WIFI_GRACE=5
# 手动关飞行模式 + 移动数据连上网后，第一轮允许用网的秒数（到点仍无网则再次开飞行模式）
TRAFFIC_ROUND1_GRACE=120
# 每次手动打开移动数据后的流量硬上限：20 MiB（收 + 发）
TRAFFIC_QUOTA_BYTES=20971520

# 息屏后多少秒把桌面翻回主页面。7 秒是用户定的：
# 息屏后 7 秒内又亮屏，说明只是看一眼，保持原来的页面不动。
RESET_DELAY=7

# 归位方式：
#   1 = 静默翻页（默认）：不重建桌面，亮屏第一帧就是完整主屏
#   0 = 重建桌面：CLEAR_TASK 重建，亮屏后有约 0.6 秒只有壁纸、图标还没出来
RESET_SILENT=1

# 充电中「电量大到没必要再省电」的门槛，单位百分比。
# 大于这个值（严格大于）才自动退出超级省电，77 → 78% 起才会动手。
EXIT_BATTERY_PCT=77

if [ -r "$CFG" ]; then
    v=""
    v=$(sed -n 's/^charge=//p' "$CFG" 2>/dev/null | head -n1)
    [ -n "$v" ] && ENABLE_CHARGE=$v
    v=$(sed -n 's/^idle=//p' "$CFG" 2>/dev/null | head -n1)
    [ -n "$v" ] && ENABLE_IDLE=$v
    v=$(sed -n 's/^idle_timeout=//p' "$CFG" 2>/dev/null | head -n1)
    # 下限 5 秒：防止配置被误写成 0/1 导致瞬间反复息屏
    if [ -n "$v" ] && [ "$v" -ge 5 ] 2>/dev/null; then
        IDLE_TIMEOUT=$v
    fi
    v=$(sed -n 's/^exit_battery_pct=//p' "$CFG" 2>/dev/null | head -n1)
    # 卡在 1~99：写成 0 会「只要充电就退」，写成 100 等于功能失效
    if [ -n "$v" ] && [ "$v" -ge 1 ] 2>/dev/null && [ "$v" -le 99 ] 2>/dev/null; then
        EXIT_BATTERY_PCT=$v
    fi
    v=$(sed -n 's/^reset_home=//p' "$CFG" 2>/dev/null | head -n1)
    [ -n "$v" ] && ENABLE_RESET=$v
    v=$(sed -n 's/^reset_delay=//p' "$CFG" 2>/dev/null | head -n1)
    # 下限 2 秒：写成 0/1 会在你还没放下手机时就把页面翻走
    if [ -n "$v" ] && [ "$v" -ge 2 ] 2>/dev/null && [ "$v" -le 60 ] 2>/dev/null; then
        RESET_DELAY=$v
    fi
    v=$(sed -n 's/^reset_silent=//p' "$CFG" 2>/dev/null | head -n1)
    case "$v" in 0|1) RESET_SILENT=$v ;; esac
    v=$(sed -n 's/^nfc_block=//p' "$CFG" 2>/dev/null | head -n1)
    case "$v" in 0|1) ENABLE_NFC=$v ;; esac
    v=$(sed -n 's/^flight_keep=//p' "$CFG" 2>/dev/null | head -n1)
    case "$v" in 0|1) ENABLE_FLIGHT=$v ;; esac
    v=$(sed -n 's/^traffic=//p' "$CFG" 2>/dev/null | head -n1)
    case "$v" in 0|1) ENABLE_TRAFFIC=$v ;; esac
fi

log() {
    echo "$(date '+%m-%d %H:%M:%S') $*" >> "$LOG"
}

# ---- 脱壳：由 Magisk / App 直接执行时，转入独立 session 后立即返回 ----
if [ "${EPS_DETACHED:-0}" != "1" ]; then
    EPS_DETACHED=1 setsid sh "$0" "$@" </dev/null >/dev/null 2>&1 &
    exit 0
fi

# ---- 单实例保护 ----
# 必须校验 pid 确实是本脚本，否则重启后 pid 被复用会导致
# 误判「已在运行」而不启动，甚至被 App 误杀无关进程
if [ -f "$PIDFILE" ]; then
    old=""
    read old < "$PIDFILE" 2>/dev/null
    if [ -n "$old" ] && kill -0 "$old" 2>/dev/null; then
        if tr '\0' ' ' < "/proc/$old/cmdline" 2>/dev/null | grep -q eps_charge_watch; then
            exit 0
        fi
    fi
fi
echo $$ > "$PIDFILE"

IDLE_PID=""
RESET_PID=""
FLIGHT_PID=""
TRAFFIC_PID=""

# 清掉上一条命留下的子进程（idle / reset 共用）。
#
# 为什么必须单独记它们的 pid：idle 子进程常年阻塞在 `timeout 447 dd` 里，
# 而 mksh 的 trap 要等当前前台命令结束才执行——给主进程发 TERM 时，
# 主进程 2 秒内就退了，子进程却会一直卡在这个 dd 上，最长要等满 447 秒
# 才看到 TERM。这期间它仍然有能力执行「回桌面+息屏」，
# 表现就是「已经关掉了/换过配置，还会莫名其妙黑屏」。
# 所以：子进程 pid 单独落盘，清理时一律 kill -9（SIGKILL 无法被延迟）。
kill_stale_child() {
    [ -f "$1" ] || return 0
    old=""
    read old < "$1" 2>/dev/null
    if [ -n "$old" ] && kill -0 "$old" 2>/dev/null; then
        if tr '\0' ' ' < "/proc/$old/cmdline" 2>/dev/null | grep -q eps_charge_watch; then
            kill -9 "$old" 2>/dev/null
            log "killed stale $2 watcher (pid $old)"
        fi
    fi
    rm -f "$1"
}
kill_stale_child "$IDLEPIDFILE" idle
kill_stale_child "$RESETPIDFILE" reset
kill_stale_child "$TRAFFICPIDFILE" traffic

# 上一条命可能正卡在静默翻页里。先撤掉背光压制开关，
# 那个忙等循环下一轮就会退出，把背光还给系统。
rm -f "$HOLDFILE"

# 杀一个 pid 连同它的直接子进程。
# idle 子壳常年卡在 `timeout 447 dd` 上，只杀壳会把这个 dd 留成孤儿
# （最长残留一整个超时周期），所以先按 /proc/<pid>/task/<pid>/children 收一遍。
kill_pid_tree() {
    [ -n "$1" ] || return 0
    for c in $(cat "/proc/$1/task/$1/children" 2>/dev/null); do
        kill -9 "$c" 2>/dev/null
    done
    kill -9 "$1" 2>/dev/null
}

# 只监听真实终止信号，不要用 EXIT。
# 原因：命令替换 $(date ...) / $(settings get ...) 会 fork 子 shell，
# 子 shell 继承 EXIT trap，退出时也会打一条「daemon exiting」，实测造成
# 「守护进程已死」的假象，严重误导排障。
cleanup() {
    log "daemon terminating (pid $$)"
    # 先撤掉背光压制开关：否则那个忙等循环会继续把亮度写成 0，
    # 表现出来就是「进程没了，屏幕却一直是黑的」。
    rm -f "$HOLDFILE"
    kill_pid_tree "$IDLE_PID"
    kill_pid_tree "$RESET_PID"
    kill_pid_tree "$FLIGHT_PID"
    kill_pid_tree "$TRAFFIC_PID"
    rm -f "$IDLEPIDFILE" "$RESETPIDFILE" "$FLIGHTPIDFILE" "$TRAFFICPIDFILE"
    exit 0
}
trap cleanup TERM INT HUP

log "watcher started (pid $$, cgroup=$(cat /proc/self/cgroup 2>/dev/null | tr "\n" " "))"

# 控制日志大小，避免长期写满 /data
trim_log() {
    if [ -f "$LOG" ]; then
        sz=$(wc -c < "$LOG" 2>/dev/null)
        if [ -n "$sz" ] && [ "$sz" -gt 65536 ]; then
            tail -n 200 "$LOG" > "$LOG.tmp" 2>/dev/null && mv "$LOG.tmp" "$LOG"
        fi
    fi
}

# 是否正在充电：任何一个电源 online=1 即视为插电
is_charging() {
    for f in \
        /sys/class/power_supply/usb/online \
        /sys/class/power_supply/ac/online \
        /sys/class/power_supply/wireless/online \
        /sys/class/power_supply/dc/online \
        /sys/class/power_supply/pc_port/online
    do
        [ -r "$f" ] || continue
        v=""
        read v < "$f" 2>/dev/null
        [ "$v" = "1" ] && return 0
    done
    # 兜底：battery/status 为 Charging 也算（部分机型 ac 节点名不同）
    if [ -r /sys/class/power_supply/battery/status ]; then
        st=""
        read st < /sys/class/power_supply/battery/status 2>/dev/null
        [ "$st" = "Charging" ] && return 0
    fi
    return 1
}

leave_super_power() {
    /system/bin/content call \
        --uri "$URI" \
        --method changeSuperPowerMode \
        --extra POWER_SUPERSAVE_MODE_OPEN:b:false \
        --extra POWER_SUPERSAVE_MODE_FROMUSER:b:true \
        >/dev/null 2>&1
}

# 是否正处于超级省电模式。
#
# 这里踩过一个坑：不能只看设置键。
# EXTREME_POWER_SAVE_MODE_OPEN 在小米11上恒为 1（就是那个没人监听的废弃键），
# 拿它判断会把「普通使用中」误判成「省电模式」——闲置息屏会被整段跳过、
# 充电逻辑每 10 秒白调一次退出命令。
#
# 实测小米11 MIUI14：
#   普通模式 → POWER_SAVE_MODE_OPEN=0，Activity 栈里 superpower 出现 0 次
#   省电模式 → POWER_SAVE_MODE_OPEN=1，Activity 栈里 superpower 出现 19~28 次
# 所以先用轻量的设置键，不中再查 Activity 栈兜底（跨机型不依赖键名）。
in_super_power() {
    v=$(/system/bin/settings get system POWER_SAVE_MODE_OPEN 2>/dev/null)
    [ "$v" = "1" ] && return 0
    # 兜底只认「真正处于前台的超级省电界面」，绝不能再 grep 整个 dumpsys。
    #
    # 踩过的坑：`dumpsys activity activities` 里有个 RotationHistory 小节，
    # 会把**曾经**打开过的 ActivityRecord 连同包名一起留在文本里：
    #   source=ActivityRecord{b1e51fb u0 com.miui.securitycenter/
    #          com.miui.superpower.SuperPowerProgressActivity} t11433}
    # 只要用户在 App 里进过一次超级省电（会短暂出现 SuperPowerProgressActivity），
    # 这行就永久留在 dump 里。之后 POWER_SAVE_MODE_OPEN 明明是 0，
    # grep 整个输出也照样命中 —— 函数恒为 true。
    # 后果：规则二每 70 秒误触发一次「退出超级省电 + 息屏」，正在刷视频也会被黑屏。
    #
    # 现在只看 topResumedActivity 那一行：
    #   真在省电 → com.miui.securityadd/com.miui.superpower.SuperPowerLauncherActivity
    #   已退出   → com.miui.home/.launcher.Launcher
    # 也就不会再被历史文本骗到。
    /system/bin/dumpsys activity activities 2>/dev/null \
        | grep -m1 'topResumedActivity' \
        | grep -qE 'com\.miui\.superpower|com\.miui\.securityadd'
    if [ $? -eq 0 ]; then
        return 0
    fi
    return 1
}

# 前台是不是「用户自己的普通 App」（不是桌面、不是超级省电界面）。
# 用途：执行规则二时如果用户正开着抖音/浏览器，就别再补一发 SLEEP 把他屏幕关掉。
# 判定不了（息屏、字段缺失）一律当作「不在用」，保持原有行为。
user_in_app() {
    _f=$(/system/bin/dumpsys activity activities 2>/dev/null | grep -m1 'topResumedActivity')
    case "$_f" in
        *com.miui.home*|*com.miui.superpower*|*com.miui.securityadd*) return 1 ;;
        *com.example.extremepowersaver*) return 1 ;;
        # 只有确实解析出 "包名/类名" 才算用户真的开着某个 App
        */*) return 0 ;;
        *) return 1 ;;
    esac
}

# 当前电量（0~100）。结果写进 BATT_PCT；返回 1 = 一个节点都读不到。
#
# 用 shell 内建 read 直读 sysfs，不 fork 任何进程，也不去碰 dumpsys
# （dumpsys battery 要拉起一个 app_process，约 60ms，30 秒一次也没必要）。
battery_pct() {
    BATT_PCT=""
    for f in \
        /sys/class/power_supply/battery/capacity \
        /sys/class/power_supply/bms/capacity \
        /sys/class/power_supply/maxfg/capacity \
        /sys/class/power_supply/mtk-battery/capacity
    do
        [ -r "$f" ] || continue
        bv=""
        read -r bv < "$f" 2>/dev/null
        # 只接受纯数字：部分机型这里会出现 "N/A" 或空行
        case "$bv" in
            ''|*[!0-9]*) continue ;;
        esac
        if [ "$bv" -ge 0 ] && [ "$bv" -le 100 ]; then
            BATT_PCT=$bv
            return 0
        fi
    done
    return 1
}

# 充电中、仍处于超级省电、且电量已经超过门槛 → 退出超级省电 + 立刻息屏。
#
# 这是「插电即退出」之外的补充规则：插电那一刻已经退过一次，但如果之后
# 又进了超级省电（从系统设置手动进、或者插着电时用 App 进），
# 只要电量涨过 77%，就没必要继续省电了——直接退出，并把还亮着的屏幕关掉。
leave_when_battery_high() {
    log "charging + super power + battery ${BATT_PCT}% > ${EXIT_BATTERY_PCT}% -> leave"
    leave_super_power
    # 等 MIUI 把超级省电的桌面切回普通桌面：这期间发 SLEEP 会被转场吞掉，
    # 表现成「发了息屏键但屏幕还亮着」。
    sleep 1.5
    # 第二道保险：用户正开着普通 App（刷抖音、看网页）就不补息屏。
    # 正常路径下这里前台是桌面（刚退出省电），会照常息屏；
    # 万一判定再出偏差，也不会把正在看的屏幕黑掉。
    if user_in_app; then
        log "user is in an app -> keep screen on"
    else
        screen_off_now
    fi
    # 给系统一点时间落地，避免紧接着的复查读到退出前的旧状态
    sleep 8
}

# ---- 应用卸载自检 / 自毁 ----
#
# 为什么需要：脚本装在 /data/adb/service.d/，不属于 APK。卸载 App 之后
# 它还在，Magisk 每次开机照跑，表现就是「App 都卸了，回桌面+息屏还会冒出来」。
# （用户以为它在 Vector/Xposed 里，其实是这里。）
#
# 判定用 /data/app 里的 APK 目录，**不能**用 /data/data/<pkg>：
# 守护进程是 App 通过 su 拉起的，Magisk 默认让它继承 App 的 mount namespace，
# 而那个 namespace 里 App 自己的数据目录是 bind mount——卸载之后
# /proc/<daemon>/root/data/data/<pkg> 依然存在（实测），判据会永远为真。
# /data/app 的 APK 目录不受这个影响，卸载后两个 namespace 里都消失。
# 目录不在时再用 pm 确认一次（安装/更新的一瞬间可能刚好没有目录）。
# 两个坑，都踩过：
#   1. `pm list packages <pkg>` 在**未安装**时输出为空、退出码仍是 0（实测），
#      单看输出会把它当成「命令异常」，于是保守兜底成「还装着」，自毁永远不触发。
#      改用 `pm path`：未安装时退出码 1、无输出，能区分开。
#   2. 开机早期 pm 还没就绪，任何查询都会失败——先当作装着，交给主循环下一轮再判。
app_installed() {
    for d in /data/app/*/"$APP_PKG"-*; do
        [ -d "$d" ] && return 0
    done
    # pm 是否已经就绪（拿必然存在的 Shell 包试；未就绪时查不到任何东西）
    [ -n "$(pm path com.android.shell 2>/dev/null)" ] || return 0
    case "$(pm path "$APP_PKG" 2>/dev/null)" in
        *"package:"*) return 0 ;;
    esac
    return 1
}

self_destruct() {
    log "app ($APP_PKG) not installed -> restore nfc page and remove self"
    # 恢复 NFC 刷卡页：卸载了就该把系统还原成原样
    if [ -f "$NFC_MARK" ]; then
        pm enable --user 0 "$NFC_COMP" >/dev/null 2>&1
        rm -f "$NFC_MARK"
    fi
    rm -f "$HOLDFILE"
    # 必须在这里杀子进程，不能靠「退出主进程」——子壳是独立进程，
    # 主进程没了它们照样按原配置回桌面 + 息屏（实测：脚本删了功能还在）。
    kill_pid_tree "$IDLE_PID"
    kill_pid_tree "$RESET_PID"
    rm -f "$PIDFILE" "$IDLEPIDFILE" "$RESETPIDFILE" "$SKIPFILE" "$CFG" "$LOG"
    rm -f "$SELF"
    exit 0
}

# 每 60 秒一次的家务：NFC 屏蔽没落上就重试、应用卸载了就自毁。
#
# 关键：**只能从主 shell 调用**。函数跑在 `cmd &` 起的子壳里时，
# $$ 指向父 shell、IDLE_PID/RESET_PID 也还是 fork 那一刻的空值，
# 结果就是「脚本删掉了、pid 文件删掉了，但 idle/reset 子进程还在跑」——
# 功能照旧生效，正是这个功能要消灭的现象。
housekeeping() {
    if [ "$ENABLE_NFC" = "1" ] && [ ! -f "$NFC_MARK" ]; then
        apply_nfc_block
    fi
    if ! app_installed; then
        # 连续两次确认（间隔 5 秒），避免 App 正在覆盖安装时误判
        sleep 5
        app_installed || self_destruct
    fi
}

# ---- 功能四：屏蔽 NFC 刷卡页 ----
#
# 刷门禁 / 公交时，小米智能卡会把整页「请靠近读卡器」顶到前台。
# 这个界面是独立 Activity，关掉它不影响 NFC 卡模拟（走 SE 服务）。
# 只关带标记的：标记在 = 是本脚本关的，才敢在关闭功能/卸载时重新启用。
apply_nfc_block() {
    if [ "$ENABLE_NFC" = "1" ]; then
        [ -f "$NFC_MARK" ] && return 0
        if pm disable --user 0 "$NFC_COMP" >/dev/null 2>&1; then
            echo 1 > "$NFC_MARK"
            log "nfc swipe page blocked ($NFC_COMP)"
        else
            log "nfc swipe page block failed (component not found?)"
        fi
    else
        [ -f "$NFC_MARK" ] || return 0
        if pm enable --user 0 "$NFC_COMP" >/dev/null 2>&1; then
            rm -f "$NFC_MARK"
            log "nfc swipe page restored"
        fi
    fi
}

# ---- 功能二：闲置息屏 ----

# 找出真实的触屏 event 节点。
# 必须排除 uinput-* 这类虚拟注入设备（input 命令、自动化脚本走的是它），
# 否则用 adb 注入事件都会重置计时，等于监控失效。
find_touch_dev() {
    awk '
        /^N: Name=/ {
            n = tolower($0)
            if (n ~ /uinput/) hit = 0
            else if (n ~ /touch|fts|goodix|synaptics|nt36|gt9|ilitek|himax|sec_/) hit = 1
            else hit = 0
        }
        /^H: Handlers=/ && hit {
            if (match($0, /event[0-9]+/)) {
                print "/dev/input/" substr($0, RSTART, RLENGTH)
                exit
            }
        }
    ' /proc/bus/input/devices 2>/dev/null
}

# 屏幕是否真的亮着。
# 只认 Awake：Dozing 是 AOD/息屏显示，屏幕已经黑了，不需要再动。
screen_is_on() {
    /system/bin/dumpsys power 2>/dev/null | grep -q 'mWakefulness=Awake'
}

# 只息屏，不动桌面。给「充电中电量够了就退出超级省电」用：
# 那种场景下不需要回桌面（本来就在普通模式/超级省电的桌面上），
# 只需要把屏幕关掉。
# 返回 0 = 屏幕已经黑掉（本来就黑也算）。
screen_off_now() {
    if ! screen_is_on; then
        log "screen already off"
        return 0
    fi
    /system/bin/input keyevent 223         # KEYCODE_SLEEP
    c=0
    while [ "$c" -lt 8 ]; do
        screen_is_on || { log "screen off done"; return 0; }
        c=$((c + 1))
        sleep 0.06
    done
    # SLEEP 键偶尔被系统吞掉，补发一次再判
    /system/bin/input keyevent 223
    sleep 0.12
    if screen_is_on; then
        log "screen off failed, give up this round"
        return 1
    fi
    log "screen off done"
    return 0
}

# 桌面包名：从系统里问出来，不写死（写死遇到换桌面就整段失效）
home_pkg() {
    p=$(/system/bin/cmd package resolve-activity --brief \
        -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n1)
    echo "${p%%/*}"
}

# 非阻塞看一眼触屏上有没有新事件（我们自己发的按键不会产生触屏事件，
# 所以读到事件 = 用户在碰屏幕）。返回 0 表示「用户正在操作」。
#
# 为什么要这个：整套动作要跑 0.6~1.6 秒，这期间 dd 没在读触屏，
# 用户这时点亮屏幕、点开某个 App，事件全堆在内核 buffer 里没人处理，
# 动作照样一路执行到底 —— 表现就是「刚点开就啪一下黑屏」。
# 每一步之间插一次检查，一旦有人碰屏幕就整段放弃。
touch_seen() {
    timeout 0.01 dd if="$IDLE_DEV" bs=24 count=1 of=/dev/null 2>/dev/null
    [ $? -eq 0 ]
}

# 空闲到点后的动作：回桌面 → 回到默认主页面 → 息屏。
#
# 三个关键点（都是踩出来的）：
# 1) 不能一次把 HOME 和 SLEEP 一起发。键是发了，但桌面转场还没画完屏幕就黑了，
#    亮屏时看到的就是「卡一下」，而且落点还停在打开 App 的那一页。
# 2) MIUI 桌面第一次 HOME 只回「打开 App 的那一页」，要再按一次 HOME 才跳默认页。
# 3) 第二次 HOME 如果落在转场动画里会被直接吞掉（连发 keyevent 3 3 实测无效），
#    所以必须先确认前台已经切到桌面包名，再多留一点时间等窗口动画收尾。
#
# 实测耗时：约 0.7 秒（logcat: HOME 05.077 → 再 HOME 05.295 → goToSleep 05.659），远低于 2 秒要求。
# 返回 0 = 屏幕已经黑掉；返回 1 = 中途放弃或没黑成。
go_home_and_sleep() {
    # 超级省电模式下这个功能不生效（用户明确要求）
    if in_super_power; then
        log "idle ${IDLE_TIMEOUT}s but super power active -> skip"
        return 1
    fi
    if ! screen_is_on; then
        log "idle ${IDLE_TIMEOUT}s but screen already off -> skip"
        return 1
    fi

    # 桌面包名在 idle 循环启动时只解析一次，但那次可能是在超级省电模式下解析的：
    # 那时 HOME 会被解析成 com.miui.securityadd 的 SuperPowerLauncherActivity。
    # 退出超级省电后这个值就是错的，下面「等前台变成桌面」永远等不到，
    # 只能靠超时兜底，白白多花 0.6 秒。所以动作发生时重新解析一次（约 60ms，一次性开销）。
    HOME_PKG=$(home_pkg)
    [ -z "$HOME_PKG" ] && HOME_PKG=com.miui.home

    log "idle ${IDLE_TIMEOUT}s no touch -> home + sleep"

    # ① 回桌面
    /system/bin/input keyevent 3          # KEYCODE_HOME
    touch_seen && { log "abort: touch during action"; return 1; }

    # ② 等桌面真的接手（最多约 0.7 秒）
    n=0
    while [ "$n" -lt 12 ]; do
        if /system/bin/dumpsys activity activities 2>/dev/null \
            | grep -m1 'topResumedActivity' | grep -q "$HOME_PKG"; then
            break
        fi
        touch_seen && { log "abort: touch during action"; return 1; }
        n=$((n + 1))
        sleep 0.05
    done
    # 前台到位后再等窗口动画收尾，否则第二次 HOME 会被吞
    [ "$n" -ge 12 ] && log "home timeout: launcher not resumed in 0.7s, press home anyway"
    sleep 0.12
    touch_seen && { log "abort: touch during action"; return 1; }

    # ③ 再按一次 HOME → 跳回默认主页面
    /system/bin/input keyevent 3
    sleep 0.28
    touch_seen && { log "abort: touch during action"; return 1; }

    # 告诉「息屏归位」监视器：这次黑屏是主动归位过的，别再翻一次
    date +%s > "$SKIPFILE"

    # ④ 息屏，并确认真的黑掉了（SLEEP 键偶尔会被系统吞掉，
    #    不确认的话下一轮超时又会再发一次，表现成反复黑屏）
    if screen_is_on; then
        /system/bin/input keyevent 223     # KEYCODE_SLEEP
        c=0
        while [ "$c" -lt 8 ]; do
            screen_is_on || { log "home + sleep done"; return 0; }
            c=$((c + 1))
            sleep 0.06
        done
        log "sleep key swallowed -> retry"
        /system/bin/input keyevent 223
        sleep 0.12
        if screen_is_on; then
            log "sleep failed, give up this round"
            return 1
        fi
    fi
    log "home + sleep done"
    return 0
}

idle_watch() {
    dev=$(find_touch_dev)
    if [ -z "$dev" ]; then
        log "idle: no touch device found, feature disabled"
        return
    fi
    if [ ! -r "$dev" ]; then
        log "idle: $dev not readable, feature disabled"
        return
    fi
    IDLE_DEV=$dev
    HOME_PKG=$(home_pkg)
    [ -z "$HOME_PKG" ] && HOME_PKG=com.miui.home
    log "idle watcher started (dev=$dev, home=$HOME_PKG, timeout=${IDLE_TIMEOUT}s)"

    # 上一轮结束时屏幕是不是黑的。
    # 用来识别「刚刚才亮屏」：那种情况下不能再补一刀息屏，
    # 否则表现成「按电源键亮屏，还没碰就又黑了」。
    screen_was_off=0

    while true; do
        # 阻塞读，无事件时会一直挂在这里，直到 timeout 把它杀掉（rc=124）。
        #
        # count 必须写 1：dd 会一直读到凑满 count 个 block 才返回，
        # 而一次轻触只产生 6~12 个事件，用 count=64 会读不满、
        # 继续阻塞到超时，等于把正常操作误判成空闲。
        # 只读 1 个事件（24 字节）才能做到「一碰就返回」。
        #
        # 计时起点天然紧跟「最后一次触摸」：每读到一个事件就重新起 timeout，
        # 所以不会出现「还没到点就黑屏」（除非动作期间用户才碰屏幕，
        # 那种情况由 touch_seen 兜住）。
        timeout "$IDLE_TIMEOUT" dd if="$dev" bs=24 count=1 of=/dev/null 2>/dev/null
        rc=$?

        # 子 shell 里的 $$ 仍是主进程 pid。主进程被强杀（kill -9 跳过 trap）时
        # 这里会变成孤儿，如果不自检，它会继续替已经不存在的守护进程执
        # 行息屏动作——实测切换脚本版本时真的遇到过两个实例抢着息屏。
        if ! kill -0 $$ 2>/dev/null; then
            log "idle: parent (pid $$) gone, exiting"
            rm -f "$IDLEPIDFILE"
            return
        fi

        if [ "$rc" = "124" ]; then
            if ! screen_is_on; then
                # 屏幕本来就黑着：什么都不做。
                # 少了这一步，息屏之后每一轮超时都会再发一次 HOME+SLEEP：
                # 白烧两次 app_process，还会在你刚按下电源键的那一瞬间把你黑掉。
                screen_was_off=1
                log "idle ${IDLE_TIMEOUT}s but screen already off -> skip"
                continue
            fi
            if [ "$screen_was_off" = "1" ]; then
                # 刚亮屏（上一轮还是黑的），这一轮只用来重置计时
                screen_was_off=0
                log "idle ${IDLE_TIMEOUT}s but screen just woke -> restart timer"
                continue
            fi
            # 动作成功（屏幕已确认黑掉）才算「黑屏轮」；
            # 中途放弃（用户碰了屏幕）就当什么都没发生。
            if go_home_and_sleep; then
                screen_was_off=1
            fi
        else
            # 读到事件（rc=0）或设备异常（rc=1）。
            # 轻微节流：滑动时事件很密集，不节流会疯狂 fork。
            # 事件留在内核 buffer 里不会丢，下次读立刻就能拿到。
            screen_was_off=0
            sleep 0.15
        fi
    done
}

# ---- 功能三：息屏后归位主屏 ----
#
# 需求：在桌面、但不在第一页的时候息屏，N 秒后桌面自己翻回主页面；
# 全程屏幕保持黑屏，下次亮屏看到的就是主页面。N 秒内又亮屏则原样不动。
#
# 为什么不能用 HOME 键（实测结论）：
#   息屏后 WindowManager 的焦点窗口是 <none>、桌面任务 isSleeping=true，
#   InputDispatcher 会把注入的按键直接丢掉——`input keyevent 3` 发多少次，
#   亮屏后都还停在原来那一页。刚亮屏就发也不行（桌面还没 resumed）。
#
# 能用的办法是让桌面 Activity 走一次 CLEAR_TASK 重建：MIUI 桌面声明了
# stateNotNeeded，重建后自己回到默认页，而**进程不重启**（pid 不变、
# 图标缓存不丢、不闪白），亮屏时看不出任何痕迹。
#
# 代价是必须知道「屏幕什么时候黑的」：背光节点不支持 inotify，只能低频轮询。
#   亮屏时 1 秒一次；息屏后 4 秒一次；息屏后的倒计时用 200ms 粒度，
#   保证「7 秒内亮屏一定取消」。每次轮询只是一个内建 read，不 fork 进程。

# 背光节点：0 = 灭（AOD 也是 0），非 0 = 亮
find_backlight() {
    for f in \
        /sys/class/backlight/panel0-backlight/brightness \
        /sys/class/backlight/*/brightness \
        /sys/class/leds/lcd-backlight/brightness
    do
        [ -r "$f" ] || continue
        echo "$f"
        return 0
    done
    return 1
}

backlight_on() {
    BL_ON=0
    _bv=""
    read -r _bv < "$BL_DEV" 2>/dev/null
    case "$_bv" in
        ''|*[!0-9]*) return 0 ;;
    esac
    [ "$_bv" -gt 0 ] && BL_ON=1
    return 0
}

# 让桌面翻回默认主页面。$1 = 桌面包名（可空）
#
# 两种实现，由 cfg 里的 reset_silent 决定：
#   1 = 静默翻页：不销毁桌面，靠「点亮显示 + 背光按 0」拿到焦点，再按 HOME 翻页。
#       桌面进程一直活着，用户亮屏第一帧就是完整主屏，没有空白过渡。
#   0 = 重建桌面：CLEAR_TASK 让 Activity 重建，屏幕全程不亮；但亮屏后要重新
#       inflate 一次工作区，实测约 0.6 秒只有壁纸、图标还没出来。
reset_launcher_page() {
    if [ "$RESET_SILENT" = "1" ]; then
        silent_home "$1"
    else
        rebuild_launcher
    fi
}

# 重建桌面：0x10008000 = FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK
rebuild_launcher() {
    _comp=$(/system/bin/cmd package resolve-activity --brief \
        -a android.intent.action.MAIN -c android.intent.category.HOME 2>/dev/null | tail -n1)
    case "$_comp" in
        */*) ;;
        *) _comp="com.miui.home/.launcher.Launcher" ;;
    esac
    /system/bin/am start -n "$_comp" -f 0x10008000 >/dev/null 2>&1
}

# 静默翻页：把显示点亮，但把面板背光一路按在 0（肉眼是黑的），
# 这样窗口才有焦点、HOME 才有人接；翻完立刻息屏。
#
# 为什么必须点亮显示：息屏时 mCurrentFocus=null、FocusedWindows=<none>，
# InputDispatcher 没有投递目标，注入的按键会被直接丢弃（见 README 6.2）。
# 而「显示 ON」不等于「看得见」——亮度由背光决定，压到 0 就一个光子都不发。
#
# 代价：显示会真的点亮约 2 秒。唤醒瞬间系统会按亮度设置写一次背光，
# 我们只能在一帧（约 16ms）后压回去，夜里贴脸看可能有一丝闪。
silent_home() {
    _hp="$1"
    [ -z "$_hp" ] && _hp=com.miui.home

    _bl=$(find_backlight)
    if [ -z "$_bl" ]; then
        log "silent: no backlight node -> fallback to rebuild"
        rebuild_launcher
        return 0
    fi
    _orig=""
    read _orig < "$_bl" 2>/dev/null
    case "$_orig" in ''|*[!0-9]*) _orig=0 ;; esac

    rm -f "$HOLDFILE"
    : > "$HOLDFILE"
    # 忙等、不 sleep：系统写入目标亮度后必须立刻盖回 0，
    # 中间隔一次 fork 就会漏出一帧。
    # 带上计数上限是保命的：万一这个 watcher 被 kill -9（来不及删开关文件），
    # 循环最多再跑一阵就自己停，不会把屏幕永久按黑。
    ( n=0; while [ -f "$HOLDFILE" ] && [ $n -lt 300000 ]; do
          echo 0 > "$_bl" 2>/dev/null; n=$((n+1)); done ) &
    _hold=$!

    /system/bin/input keyevent 224      # WAKEUP：只为拿焦点
    sleep 0.85

    # 锁屏 / 来电 / 其他界面下不按 HOME：按了也没用，还可能误触
    _focus=$(/system/bin/dumpsys window 2>/dev/null | grep -m1 mCurrentFocus)
    case "$_focus" in
        *"$_hp"*|*".launcher."*)
            # 已经在桌面上，按一次 HOME 就回默认页；
            # 补第二下是防止第一下被「唤醒转场」吞掉。
            /system/bin/input keyevent 3
            sleep 0.35
            /system/bin/input keyevent 3
            sleep 0.25
            ;;
        *)
            log "silent: focus=[$_focus] -> skip HOME"
            ;;
    esac

    # 这段大概要 2 秒。万一用户正好在这期间按了电源键（他以为屏幕还黑着），
    # 系统会把显示切回 OFF——这时绝不能再补一发 SLEEP，
    # 否则就是「用户按了一下，屏幕反而更黑了」。直接收工。
    if ! screen_is_on; then
        log "silent: user turned screen off during reset -> abort SLEEP"
        rm -f "$HOLDFILE"
        wait "$_hold" 2>/dev/null
        return 0
    fi

    /system/bin/input keyevent 223      # SLEEP
    sleep 0.25
    rm -f "$HOLDFILE"
    wait "$_hold" 2>/dev/null

    if screen_is_on; then
        # SLEEP 被吞了：屏幕还亮着而背光是 0，必须马上还给用户。
        # 否则就是「点亮了但一片黑」，比不归位严重得多。
        echo "$_orig" > "$_bl" 2>/dev/null
        log "silent: still awake after SLEEP -> brightness restored"
        return 1
    fi
    # 屏幕确实黑了：背光节点保持 0 才是正确状态。
    # 这里千万别把旧亮度写回去——灭屏时节点非 0 会让归位监视器
    # 把「黑屏」误判成「亮屏」，之后整个功能静默失效。
    return 0
}

# 刚息屏时调用一次：判断前景是不是桌面，是就开始倒计时
handle_screen_off() {
    # 息屏后 topResumedActivity 会立刻变空，只有 mFocusedApp 还留着
    # 「灭屏前最后拿到焦点的是谁」，所以只能看这个字段。
    _fl=$(/system/bin/dumpsys window 2>/dev/null | grep -m1 mFocusedApp)
    case "$_fl" in
        *com.miui.superpower*|*com.miui.securityadd*)
            log "screen off, super power launcher -> no reset"
            return
            ;;
    esac

    _home=$(home_pkg)
    [ -z "$_home" ] && _home=com.miui.home
    case "$_fl" in
        *"$_home"*) ;;
        *)
            log "screen off, not launcher -> no reset"
            return
            ;;
    esac

    # 闲置息屏刚刚自己归位过（已经按过两次 HOME），不用再重建一次
    if [ -f "$SKIPFILE" ]; then
        _st=""
        read _st < "$SKIPFILE" 2>/dev/null
        case "$_st" in
            ''|*[!0-9]*) ;;
            *)
                _now=$(date +%s)
                if [ $((_now - _st)) -le 20 ]; then
                    log "screen off right after idle sleep -> already on main page"
                    return
                fi
                ;;
        esac
    fi

    # 倒计时：期间只要背光重新亮起就整段放弃
    _t0=$(date +%s%3N)
    case "$_t0" in
        ''|*[!0-9]*) _t0="" ;;   # date 不支持毫秒时退回按次数计
    esac
    _n=0
    while true; do
        sleep 0.2
        backlight_on
        if [ "$BL_ON" = "1" ]; then
            log "screen back on within ${RESET_DELAY}s -> keep page"
            return
        fi
        _n=$((_n + 1))
        if [ -n "$_t0" ]; then
            _now=$(date +%s%3N)
            [ $((_now - _t0)) -ge $((RESET_DELAY * 1000)) ] && break
        else
            [ "$_n" -ge $((RESET_DELAY * 4)) ] && break
        fi
    done

    reset_launcher_page "$_home"
    if [ "$RESET_SILENT" = "1" ]; then
        log "screen off ${RESET_DELAY}s -> launcher back to main page (silent)"
    else
        log "screen off ${RESET_DELAY}s -> launcher back to main page (rebuild)"
    fi
}

screen_watch() {
    BL_DEV=$(find_backlight)
    if [ -z "$BL_DEV" ]; then
        log "reset: no backlight node -> feature disabled"
        return
    fi
    backlight_on
    was_on=$BL_ON
    log "reset watcher started (bl=$BL_DEV, delay=${RESET_DELAY}s, screen_on=$was_on)"

    while true; do
        if ! kill -0 $$ 2>/dev/null; then
            log "reset: parent (pid $$) gone, exiting"
            rm -f "$RESETPIDFILE"
            return
        fi

        backlight_on
        if [ "$BL_ON" = "1" ]; then
            was_on=1
            sleep 1
            continue
        fi
        if [ "$was_on" = "0" ]; then
            # 一直是黑的：慢慢等，别为了等亮屏把电耗掉
            sleep 4
            continue
        fi
        # 由亮转黑：这一轮才需要干活
        was_on=0
        handle_screen_off
    done
}

# ---- 功能五：飞行模式只断 SIM（兜底） ----
#
# Vector 的 system_server hook 会在飞行模式消息到达时直接拦掉 WiFi/蓝牙关闭；
# 这个 watcher 是它没生效时的保险：
#   - 只在「飞行模式 0→1」的那一次，按飞行模式之前的 WiFi/蓝牙状态恢复；
#   - 如果开飞行模式前 WiFi/蓝牙本来是关的，就保持关，不会强行打开；
#   - 恢复窗口约 6 秒，之后用户自己关 WiFi/蓝牙不再被管。
#
# 用一次 settings list global 同时拿三个值，避免每轮 fork 三次。
flight_watch() {
    prev_air=""
    prev_wifi=""
    prev_bt=""
    edge_ticks=0

    while true; do
        air=""
        bt=""
        vals=$(/system/bin/settings list global 2>/dev/null)
        while IFS='=' read -r k v; do
            case "$k" in
                airplane_mode_on) air=$v ;;
                bluetooth_on) bt=$v ;;
            esac
        done <<EOF
$vals
EOF
        [ -z "$air" ] && air=0
        [ -z "$bt" ] && bt=0
        # MIUI 的 bluetooth_on 不是标准 0/1：实测蓝牙已开启时可能是 1 或 2，关闭时为 0。
        # 这里统一成 2=开、1=关，避免把“开”误判成“关”而漏掉恢复。
        case "$bt" in
            0|"") bt=1 ;;
            *) bt=2 ;;
        esac

        # 不能用 settings 的 wifi_on 判断真实状态：实测 WiFi 已连上时它仍可能是 1。
        # cmd wifi status 第一行 "Wifi is enabled/disabled" 才是当前真实开关。
        wifi_status=$(/system/bin/cmd wifi status 2>/dev/null)
        case "$wifi_status" in
            "Wifi is enabled"*) wifi=2 ;;
            *) wifi=1 ;;
        esac

        if [ "$air" = "1" ] && [ "$prev_air" != "1" ]; then
            edge_ticks=4
            log "airplane ON: wifi_before=$prev_wifi bt_before=$prev_bt -> keep radios"
        fi
        if [ "$air" != "1" ]; then
            edge_ticks=0
        fi

        if [ "$air" = "1" ] && [ "$edge_ticks" -gt 0 ]; then
            edge_ticks=$((edge_ticks - 1))
            if [ "$prev_wifi" = "2" ] && [ "$wifi" != "2" ]; then
                /system/bin/cmd wifi set-wifi-enabled enabled >/dev/null 2>&1
                log "airplane ON: restore WiFi (was on)"
            fi
            if [ "$prev_bt" = "2" ] && [ "$bt" != "2" ]; then
                /system/bin/cmd bluetooth_manager enable >/dev/null 2>&1
                log "airplane ON: restore Bluetooth (was on)"
            fi
        fi

        prev_air=$air
        prev_wifi=$wifi
        prev_bt=$bt
        sleep 2
    done
}

# ---- 功能六：流量守护 ----
#
# 规则（2026-12-23 与用户对齐的最终版）：
#   1. 没有「有互联网的 WiFi」（未连接，或连着但系统没验证通过）持续 5 秒：
#      自动打开飞行模式（只断 SIM；WiFi/蓝牙保持由功能五的 hook + 兜底负责）。
#   2. 用户手动关掉飞行模式并让移动数据真正连上网：
#      - 第 1 轮：从移动数据连上网那一刻起给 120 秒；到点仍无可用 WiFi → 再次自动开飞行模式；
#      - 第 2 轮：再次手动关飞行模式 + 移动数据连上网 → 本轮不再自动开飞行模式；
#      - 只有连上「有互联网的 WiFi」才把两轮计数清零；此时不自动关飞行模式、不恢复 SIM。
#   3. 20 MB 硬上限（优先级最高，任何一轮都生效）：
#      每次手动打开移动数据后从 0 开始累计（蜂窝接口收 + 发），满 20 MiB 立刻关闭移动数据；
#      用户手动重新打开后重新从 0 累计，再满 20 MB 再关。
#   4. 120 秒窗口内先触发 20 MB 只关移动数据，120 秒到点仍无可用 WiFi 照样开飞行模式。
#
# 状态机只依赖下面几个输入：飞行模式开关、移动数据开关、WiFi 是否已验证联网、
# 蜂窝是否已验证联网、蜂窝接口累计字节。测试时可替换命令路径（EPS_TG_* 环境变量）。

TG_SETTINGS="${EPS_TG_SETTINGS:-/system/bin/settings}"
TG_CMD="${EPS_TG_CMD:-/system/bin/cmd}"
TG_SVC="${EPS_TG_SVC:-/system/bin/svc}"
TG_DUMPSYS="${EPS_TG_DUMPSYS:-/system/bin/dumpsys}"
TG_NETDEV="${EPS_TG_NETDEV:-/proc/net/dev}"
TG_STATE="${EPS_TG_STATE:-$TRAFFIC_STATE}"
TG_BOOTID_FILE="${EPS_TG_BOOTID_FILE:-/proc/sys/kernel/random/boot_id}"

# 状态机变量（tg_state_load 会从 /data/local/tmp 恢复）
TG_HAS_STATE=0
TG_BOOT=""
TG_ROUND=0          # 本轮无 WiFi 周期里已经用掉几次手动放行：0 / 1 / 2
TG_EPISODE=0        # 是否处于「已确认无可用 WiFi」的周期
TG_UOFF=0           # 用户是否已经手动关掉这次自动打开的飞行模式（等待移动数据）
TG_DEADLINE=0       # 第一轮 120 秒宽限的截止时间（epoch 秒），0=没有倒计时
TG_BAD_SINCE=0      # WiFi 开始不可用的时间，用于 5 秒防抖
TG_USED=0           # 本次手动打开移动数据后累计的蜂窝字节
TG_SAVED_USED=0
TG_PREV_BYTES=0     # 上一次读到的蜂窝接口累计字节
TG_PREV_MOB=0       # 上一次观察到的移动数据开关
TG_LAST_AIR=0       # 上一次观察到的飞行模式
TG_AIR=0
TG_MOB=0
TG_WIFI_OK=0
TG_CELL_OK=0
TG_BYTES=0
TG_NOW=0
TG_DIRTY=0

tg_log() {
    log "traffic: $*"
}

tg_reset_state() {
    TG_ROUND=0
    TG_EPISODE=0
    TG_UOFF=0
    TG_DEADLINE=0
    TG_BAD_SINCE=0
    TG_USED=0
    TG_PREV_BYTES=0
    TG_PREV_MOB=0
    TG_LAST_AIR=0
}

tg_state_load() {
    cur_boot=$(cat "$TG_BOOTID_FILE" 2>/dev/null | tr -d '\r\n')
    TG_BOOT=${cur_boot:-unknown}
    TG_HAS_STATE=0
    tg_reset_state
    [ -r "$TG_STATE" ] || return 0
    s_boot=""
    s_round=""
    s_episode=""
    s_uoff=""
    s_deadline=""
    s_bad=""
    s_used=""
    s_prev_bytes=""
    s_prev_mob=""
    s_last_air=""
    while IFS='=' read -r k v; do
        case "$k" in
            boot) s_boot=$v ;;
            round) s_round=$v ;;
            episode) s_episode=$v ;;
            uoff) s_uoff=$v ;;
            deadline) s_deadline=$v ;;
            bad_since) s_bad=$v ;;
            used) s_used=$v ;;
            prev_bytes) s_prev_bytes=$v ;;
            prev_mob) s_prev_mob=$v ;;
            last_air) s_last_air=$v ;;
        esac
    done < "$TG_STATE"
    # 重启过手机就作废：轮次、20 MB 计数都重新开始
    if [ "$s_boot" != "$TG_BOOT" ]; then
        return 0
    fi
    TG_HAS_STATE=1
    case "$s_round" in 0|1|2) TG_ROUND=$s_round ;; esac
    case "$s_episode" in 0|1) TG_EPISODE=$s_episode ;; esac
    case "$s_uoff" in 0|1) TG_UOFF=$s_uoff ;; esac
    case "$s_used" in ''|*[!0-9]*) ;; *) TG_USED=$s_used ;; esac
    case "$s_prev_bytes" in ''|*[!0-9]*) ;; *) TG_PREV_BYTES=$s_prev_bytes ;; esac
    case "$s_prev_mob" in 0|1) TG_PREV_MOB=$s_prev_mob ;; esac
    case "$s_last_air" in 0|1) TG_LAST_AIR=$s_last_air ;; esac
    case "$s_deadline" in ''|*[!0-9]*) ;; *) TG_DEADLINE=$s_deadline ;; esac
    case "$s_bad" in ''|*[!0-9]*) ;; *) TG_BAD_SINCE=$s_bad ;; esac
    return 0
}

tg_state_save() {
    tg_tmp="$TG_STATE.tmp"
    {
        printf 'boot=%s\n' "$TG_BOOT"
        printf 'round=%s\n' "$TG_ROUND"
        printf 'episode=%s\n' "$TG_EPISODE"
        printf 'uoff=%s\n' "$TG_UOFF"
        printf 'deadline=%s\n' "$TG_DEADLINE"
        printf 'bad_since=%s\n' "$TG_BAD_SINCE"
        printf 'used=%s\n' "$TG_USED"
        printf 'prev_bytes=%s\n' "$TG_PREV_BYTES"
        printf 'prev_mob=%s\n' "$TG_PREV_MOB"
        printf 'last_air=%s\n' "$TG_LAST_AIR"
    } > "$tg_tmp" 2>/dev/null && mv "$tg_tmp" "$TG_STATE" 2>/dev/null
    TG_SAVED_USED=$TG_USED
    TG_DIRTY=0
}

tg_read_settings() {
    tg_vals=$("$TG_SETTINGS" list global 2>/dev/null)
    tg_air=0
    tg_mob=0
    while IFS='=' read -r k v; do
        case "$k" in
            airplane_mode_on)
                [ "$v" = "1" ] && tg_air=1
                ;;
            mobile_data|mobile_data0|mobile_data1)
                [ "$v" = "1" ] && tg_mob=1
                ;;
        esac
    done <<EOF
$tg_vals
EOF
    TG_AIR=$tg_air
    TG_MOB=$tg_mob
}

# 从 dumpsys connectivity 里只看 NetworkAgentInfo 行：
#   ni{WIFI CONNECTED ...} + Transport WIFI + Capabilities 含 VALIDATED → 有互联网的 WiFi
#   ni{CELLULAR CONNECTED ...} + Transport CELLULAR + VALIDATED → 移动数据真正连上网
# 只读系统已有状态，不做任何主动探测（不会额外消耗流量）。
tg_read_connectivity() {
    tg_dump=$("$TG_DUMPSYS" connectivity 2>/dev/null)
    tg_wifi=0
    tg_cell=0
    while IFS= read -r line; do
        case "$line" in
            *NetworkAgentInfo*Capabilities:*) ;;
            *) continue ;;
        esac
        tg_caps=${line#*Capabilities: }
        tg_caps=${tg_caps%% *}
        case "&$tg_caps&" in
            *"&VALIDATED&"*) ;;
            *) continue ;;
        esac
        case "$line" in
            *"ni{WIFI CONNECTED"*"Transports: WIFI"*) tg_wifi=1 ;;
            *"ni{CELLULAR CONNECTED"*"Transports: CELLULAR"*) tg_cell=1 ;;
        esac
    done <<EOF
$tg_dump
EOF
    TG_WIFI_OK=$tg_wifi
    TG_CELL_OK=$tg_cell
}

# 读蜂窝接口累计字节（收 + 发）。用 shell 内建 read / set 解析，不 fork awk
tg_read_net_bytes() {
    TG_BYTES=0
    [ -r "$TG_NETDEV" ] || return 0
    while IFS= read -r tg_line; do
        case "$tg_line" in
            *:*) ;;
            *) continue ;;
        esac
        tg_if=${tg_line%%:*}
        set -- $tg_if
        tg_if=${1:-}
        case "$tg_if" in
            rmnet_data*|ccmni*|pdp*) ;;
            *) continue ;;
        esac
        tg_rest=${tg_line#*:}
        set -- $tg_rest
        tg_rx=${1:-0}
        tg_tx=${9:-0}
        case "$tg_rx" in ''|*[!0-9]*) tg_rx=0 ;; esac
        case "$tg_tx" in ''|*[!0-9]*) tg_tx=0 ;; esac
        TG_BYTES=$((TG_BYTES + tg_rx + tg_tx))
    done < "$TG_NETDEV"
}

tg_airplane_on() {
    "$TG_CMD" connectivity airplane-mode enable >/dev/null 2>&1
    tg_log "airplane ON ($1) rc=$?"
}

tg_mobile_data_off() {
    "$TG_SVC" data disable >/dev/null 2>&1
    tg_log "mobile data OFF ($1) rc=$?"
}

# 20 MB 硬上限：只累计本次手动打开移动数据后的字节；到点立刻关数据。
# 不管现在有没有 WiFi、第几轮、是否在 120 秒宽限里，只要移动数据在走流量就管。
tg_quota_tick() {
    [ "$TG_MOB" = "1" ] || return 0
    tg_read_net_bytes
    tg_delta=0
    if [ "$TG_BYTES" -ge "$TG_PREV_BYTES" ]; then
        tg_delta=$((TG_BYTES - TG_PREV_BYTES))
    else
        # 基带重置导致接口计数从头开始：把当前值当作新的一段
        tg_delta=$TG_BYTES
    fi
    TG_PREV_BYTES=$TG_BYTES
    if [ "$tg_delta" -gt 0 ]; then
        TG_USED=$((TG_USED + tg_delta))
    fi
    if [ "$TG_USED" -ge "$TRAFFIC_QUOTA_BYTES" ]; then
        tg_log "20MB quota reached (used=$TG_USED, limit=$TRAFFIC_QUOTA_BYTES)"
        tg_mobile_data_off "20MB quota"
        TG_MOB=0
        TG_PREV_MOB=0
        TG_USED=$TRAFFIC_QUOTA_BYTES
        tg_state_save
    fi
}

# 轮次 / 自动飞行模式状态机（每 2 秒跑一次即可，精度足够）
# 调用前先更新好 TG_AIR / TG_MOB / TG_WIFI_OK / TG_CELL_OK / TG_NOW。
tg_step() {
    TG_DIRTY=0

    # ---- 移动数据 0→1：新一轮 20 MB 计数从 0 开始 ----
    if [ "$TG_MOB" = "1" ]; then
        if [ "$TG_PREV_MOB" != "1" ]; then
            TG_USED=0
            tg_read_net_bytes
            TG_PREV_BYTES=$TG_BYTES
            TG_DIRTY=1
            tg_log "mobile data enabled -> 20MB counter reset (base=$TG_PREV_BYTES)"
        fi
        TG_PREV_MOB=1
    else
        TG_PREV_MOB=0
    fi

    # ---- 连上「有互联网的 WiFi」：只清零两轮状态，不碰飞行模式 ----
    if [ "$TG_WIFI_OK" = "1" ]; then
        if [ "$TG_EPISODE" = "1" ] || [ "$TG_ROUND" != "0" ] || [ "$TG_UOFF" != "0" ] || [ "$TG_DEADLINE" != "0" ]; then
            tg_log "working WiFi -> reset rounds (airplane stays $( [ "$TG_AIR" = "1" ] && echo ON || echo OFF ))"
            TG_DIRTY=1
        fi
        TG_EPISODE=0
        TG_ROUND=0
        TG_UOFF=0
        TG_DEADLINE=0
        TG_BAD_SINCE=0
        TG_LAST_AIR=$TG_AIR
        return 0
    fi

    # ---- 没有可用 WiFi ----
    if [ "$TG_EPISODE" != "1" ]; then
        if [ "$TG_BAD_SINCE" = "0" ]; then
            TG_BAD_SINCE=$TG_NOW
            tg_log "no working WiFi -> confirm ${TRAFFIC_WIFI_GRACE}s"
            TG_DIRTY=1
        fi
        if [ $((TG_NOW - TG_BAD_SINCE)) -lt "$TRAFFIC_WIFI_GRACE" ]; then
            TG_LAST_AIR=$TG_AIR
            return 0
        fi
        TG_EPISODE=1
        TG_ROUND=0
        TG_UOFF=0
        TG_DEADLINE=0
        tg_log "no working WiFi confirmed -> traffic guard episode"
        if [ "$TG_AIR" != "1" ]; then
            tg_airplane_on "no working WiFi"
            TG_AIR=1
        fi
        TG_LAST_AIR=$TG_AIR
        TG_DIRTY=1
        return 0
    fi

    # 本周期内：看用户有没有手动关掉飞行模式（1→0）或重新打开（0→1）
    if [ "$TG_LAST_AIR" = "1" ] && [ "$TG_AIR" = "0" ]; then
        TG_UOFF=1
        TG_DEADLINE=0
        tg_log "user turned airplane OFF -> wait for mobile data online (round=$TG_ROUND)"
        TG_DIRTY=1
    elif [ "$TG_LAST_AIR" = "0" ] && [ "$TG_AIR" = "1" ]; then
        TG_UOFF=0
        TG_DEADLINE=0
        tg_log "airplane ON -> guard active (round=$TG_ROUND)"
        TG_DIRTY=1
    fi

    # 自动开的飞行模式被系统/别的东西关掉了（不是用户操作）：补开
    if [ "$TG_UOFF" != "1" ] && [ "$TG_AIR" != "1" ]; then
        tg_airplane_on "re-assert"
        TG_AIR=1
        TG_DIRTY=1
    fi

    # 用户已手动关飞行模式：等移动数据真正连上网才进入倒计时 / 第二轮
    if [ "$TG_UOFF" = "1" ] && [ "$TG_AIR" = "0" ] && [ "$TG_MOB" = "1" ] && [ "$TG_CELL_OK" = "1" ]; then
        if [ "$TG_ROUND" = "0" ] && [ "$TG_DEADLINE" = "0" ]; then
            TG_ROUND=1
            TG_DEADLINE=$((TG_NOW + TRAFFIC_ROUND1_GRACE))
            tg_log "round 1: mobile data online -> ${TRAFFIC_ROUND1_GRACE}s grace (deadline=$TG_DEADLINE)"
            TG_DIRTY=1
        elif [ "$TG_ROUND" = "1" ] && [ "$TG_DEADLINE" = "0" ]; then
            TG_ROUND=2
            tg_log "round 2: mobile data online -> no more auto airplane until working WiFi returns"
            TG_DIRTY=1
        fi
    fi

    # 第一轮 120 秒到点：仍无可用 WiFi → 再次开飞行模式
    if [ "$TG_DEADLINE" -gt 0 ] && [ "$TG_NOW" -ge "$TG_DEADLINE" ] && [ "$TG_UOFF" = "1" ]; then
        tg_log "round 1: ${TRAFFIC_ROUND1_GRACE}s grace expired -> airplane ON again"
        tg_airplane_on "round1 grace expired"
        TG_AIR=1
        TG_UOFF=0
        TG_DEADLINE=0
        TG_DIRTY=1
    fi

    TG_LAST_AIR=$TG_AIR
    return 0
}

traffic_watch() {
    tg_state_load
    tg_read_settings
    tg_read_connectivity
    tg_read_net_bytes
    if [ "$TG_HAS_STATE" = "1" ]; then
        # 同一开机周期内重启守护：保留轮次和 20 MB 已用量；字节基准沿用存档
        tg_log "state restored round=$TG_ROUND episode=$TG_EPISODE used=$TG_USED prev_mob=$TG_PREV_MOB"
    else
        TG_PREV_MOB=$TG_MOB
        TG_PREV_BYTES=$TG_BYTES
        TG_LAST_AIR=$TG_AIR
        TG_USED=0
    fi
    TG_SAVED_USED=$TG_USED
    tg_state_save
    tg_log "watcher started (traffic guard, quota=${TRAFFIC_QUOTA_BYTES}B, round1=${TRAFFIC_ROUND1_GRACE}s)"

    heavy_in=0
    while true; do
        # 移动数据开着时每 0.25 秒看一次字节数：满 20 MB 立刻关
        if [ "$TG_MOB" = "1" ]; then
            tg_quota_tick
        fi
        heavy_in=$((heavy_in + 1))
        if [ "$heavy_in" -ge 8 ]; then
            heavy_in=0
            tg_read_settings
            tg_read_connectivity
            TG_NOW=$(date +%s)
            tg_step
            if [ "$TG_DIRTY" = "1" ]; then
                tg_state_save
            elif [ "$TG_USED" != "$TG_SAVED_USED" ]; then
                tg_state_save
            fi
        fi
        # 轮询节奏：移动数据开着或没有 WiFi 时 0.25s 一 tick（2 秒一次完整状态检查）
        # 其余空闲时放慢到 2 秒一 tick，省电。
        if [ "$TG_MOB" = "1" ] || [ "$TG_WIFI_OK" != "1" ]; then
            sleep 0.25
        else
            sleep 2
            heavy_in=8
        fi
    done
}

# ---- 功能一：充电自动退出 ----
charge_loop() {
    prev=""
    tick=0
    hk=0
    # 连续多少次复查确认「还老老实实待在超级省电里」。
    # 用来避免「刚手动进了超级省电就被这条规则踢出来 + 立刻黑屏」。
    sp_seen=0

    while true; do
        if is_charging; then
            online=1
        else
            online=0
        fi

        if [ "$online" = "1" ]; then
            if [ "$prev" != "1" ]; then
                # 插电瞬间：不查任何设置键，直接尝试退出一次。
                # 这是跨机型/跨 MIUI 版本最可靠的路径——不依赖 POWER_SAVE_MODE_OPEN
                # 这类实现细节；不在省电状态时调用是无害空操作。
                # 注意这里不看电量：插电即退是原来的行为，保持不变。
                log "power connected -> try leave (unconditional)"
                leave_super_power
                prev=1
                tick=0
                sp_seen=0
                # 等 MIUI 切换动画结束，避免紧接着的复查误判
                sleep 12
                trim_log
                continue
            elif [ "$tick" -ge 15 ]; then
                # 充电中每 30 秒复查（tick 每 2 秒 +1）。
                # 先查是否在超级省电：设置键便宜，Activity 栈约 50ms，
                # 30 秒一次没必要更密。
                tick=0
                if in_super_power; then
                    sp_seen=$((sp_seen + 1))
                    if battery_pct && [ "$BATT_PCT" -gt "$EXIT_BATTERY_PCT" ]; then
                        # 至少连续两次复查都还在超级省电（≈60 秒）才动手。
                        # 少了这一步，插着电点开 App 刚进入超级省电，
                        # 下一秒就被踢出去并黑屏，像是坏了。
                        if [ "$sp_seen" -ge 2 ]; then
                            leave_when_battery_high
                            sp_seen=0
                            trim_log
                            continue
                        fi
                    elif [ "$sp_seen" = "1" ] && [ -n "$BATT_PCT" ]; then
                        # 只在首次确认时记一行，避免低电量充一整晚刷满日志
                        log "charging in super power, battery ${BATT_PCT}% <= ${EXIT_BATTERY_PCT}% -> keep staying"
                    fi
                else
                    sp_seen=0
                fi
            fi
            tick=$((tick + 1))
        else
            tick=0
            prev=0
            sp_seen=0
        fi

        # 家务计数：每 30 轮（≈60 秒）查一次应用还在不在、NFC 屏蔽有没有被系统改回去。
        # 用轮数而不是 `date +%s`，避免每 2 秒 fork 一次。
        hk=$((hk + 1))
        if [ "$hk" -ge 30 ]; then
            hk=0
            housekeeping
        fi

        sleep 2
    done
}

# ---- 启动 ----

# 应用已经被卸载：还原 NFC 组件、删掉脚本自己，不留任何尾巴。
# 每次开机 Magisk 都会执行本脚本，所以这一句就是「卸载后不再复活」的闸门。
app_installed || self_destruct

if [ "$ENABLE_CHARGE" != "1" ] && [ "$ENABLE_IDLE" != "1" ] && \
   [ "$ENABLE_RESET" != "1" ] && [ "$ENABLE_NFC" != "1" ] && \
   [ "$ENABLE_FLIGHT" != "1" ] && [ "$ENABLE_TRAFFIC" != "1" ]; then
    log "all features disabled, exiting"
    rm -f "$PIDFILE"
    exit 0
fi

# 先把 NFC 刷卡页处理掉。pm 在开机早期可能还没就绪，失败也不要紧：
# 主循环每 60 秒会重试，直到标记落上为止。
apply_nfc_block

log "features: charge=$ENABLE_CHARGE idle=$ENABLE_IDLE timeout=${IDLE_TIMEOUT}s exit_pct=${EXIT_BATTERY_PCT}% reset=$ENABLE_RESET/${RESET_DELAY}s silent=$RESET_SILENT nfc_block=$ENABLE_NFC flight_keep=$ENABLE_FLIGHT traffic_guard=$ENABLE_TRAFFIC"

if [ "$ENABLE_FLIGHT" = "1" ]; then
    flight_watch &
    FLIGHT_PID=$!
    echo $FLIGHT_PID > "$FLIGHTPIDFILE"
fi

if [ "$ENABLE_TRAFFIC" = "1" ]; then
    traffic_watch &
    TRAFFIC_PID=$!
    echo $TRAFFIC_PID > "$TRAFFICPIDFILE"
fi

if [ "$ENABLE_IDLE" = "1" ]; then
    idle_watch &
    IDLE_PID=$!
    echo $IDLE_PID > "$IDLEPIDFILE"
fi

if [ "$ENABLE_RESET" = "1" ]; then
    screen_watch &
    RESET_PID=$!
    echo $RESET_PID > "$RESETPIDFILE"
fi

if [ "$ENABLE_CHARGE" = "1" ]; then
    charge_loop
else
    # 不跑充电循环：主进程不空转，每 60 秒做一次家务（NFC 重试 + 卸载检查），
    # 其余时间全阻塞在 sleep 上。
    while true; do
        sleep 60
        housekeeping
    done
fi
