package com.example.extremepowersaver

import android.content.Context
import android.provider.Settings

/**
 * v1.10 两个系统级功能的公共入口。
 *
 * App 只负责：
 *   1. 把开关状态写进 Settings.Global（Vector 模块里的 hook 读它）；
 *   2. 确保 Vector 已启用本模块，并把 android / com.milink.service 加进作用域；
 *   3. 按需重启小米妙享进程，让音频 hook 重新装载。
 *
 * 真正的拦截在 hook/EpsHook.kt 里，脚本只对飞行模式做兜底恢复。
 */
object EpsFeatures {

    /** 飞行模式只断 SIM；1 = 启用，0 = 交回系统默认行为 */
    const val GLOBAL_FLIGHT = "eps_flight_keep_radios"

    /** 全部音频走电视；1 = 启用，0 = 只捕获媒体音乐 */
    const val GLOBAL_AUDIO = "eps_audio_cast_all"

    /** 音频捕获规则：保留 USAGE_MEDIA 规则（1），跳过 UID 规则（1），补 GAME/UNKNOWN（1）。 */
    const val GLOBAL_AUDIO_KEEP_USAGE = "eps_audio_keep_usage"
    const val GLOBAL_AUDIO_SKIP_UID = "eps_audio_skip_uid"
    const val GLOBAL_AUDIO_EXTRA_USAGE = "eps_audio_extra_usage"
    const val GLOBAL_AUDIO_UIDS = "eps_audio_uids"

    const val MODULE_PKG = "com.example.extremepowersaver"

    private const val VECTOR_CLI = "/data/adb/lspd/cli"
    private const val SYSTEM_SCOPE = "system/0"
    private const val MILINK_SCOPE = "com.milink.service/0"

    data class ModuleState(
        val recognized: Boolean,
        val enabled: Boolean,
        val systemScoped: Boolean,
        val miLinkScoped: Boolean
    ) {
        val ready: Boolean get() = recognized && enabled && systemScoped && miLinkScoped
    }

    data class FlightState(val airplane: Boolean, val wifi: Boolean, val bluetooth: Boolean)

    /** 把两个开关写进全局设置，hook 每次触发时读取。需要 root。 */
    fun syncGlobals(ctx: Context): Boolean {
        val flight = if (Prefs.flightKeepRadios(ctx)) 1 else 0
        val audio = if (Prefs.audioCastAllApps(ctx)) 1 else 0
        // 全量音频不是“把几百个 UID 塞进一条规则”（AudioMix 会匹配不到任何播放器），
        // 而是只保留 usage 规则、丢掉 UID 规则，并补 GAME/UNKNOWN 两种常用 usage。
        val keepUsage = 1
        val skipUid = if (audio == 1) 1 else 0
        val extraUsage = if (audio == 1) 1 else 0
        val r = RootShell.run(
            "/system/bin/settings put global $GLOBAL_FLIGHT $flight; " +
                "/system/bin/settings put global $GLOBAL_AUDIO $audio; " +
                "/system/bin/settings put global $GLOBAL_AUDIO_KEEP_USAGE $keepUsage; " +
                "/system/bin/settings put global $GLOBAL_AUDIO_SKIP_UID $skipUid; " +
                "/system/bin/settings put global $GLOBAL_AUDIO_EXTRA_USAGE $extraUsage; " +
                "/system/bin/settings delete global $GLOBAL_AUDIO_UIDS >/dev/null 2>&1; " +
                "echo __EPS_OK__",
            20
        )
        return r.ok && r.output.contains("__EPS_OK__")
    }

    /** 读当前模块/作用域状态。只读，不修改。 */
    fun moduleState(): ModuleState {
        val modules = RootShell.run("$VECTOR_CLI modules ls --json 2>/dev/null", 20).output
        val idx = modules.indexOf("\"PACKAGE\": \"$MODULE_PKG\"")
        val recognized = idx >= 0
        val enabled = if (idx >= 0) {
            modules.substring(idx, minOf(modules.length, idx + 260))
                .contains("\"STATUS\": \"enabled\"")
        } else {
            false
        }

        val scope = if (recognized) {
            RootShell.run("$VECTOR_CLI scope ls $MODULE_PKG --json 2>/dev/null", 20).output
        } else {
            ""
        }
        return ModuleState(
            recognized = recognized,
            enabled = enabled,
            systemScoped = scope.contains("\"APP_PACKAGE\": \"system\""),
            miLinkScoped = scope.contains("\"APP_PACKAGE\": \"com.milink.service\"")
        )
    }

    /**
     * 确保模块已启用、作用域包含 system_server 和小米妙享。
     * 返回 (是否已完整, 给用户看的说明)。
     */
    fun ensureModule(): Pair<Boolean, String> {
        val before = moduleState()
        if (!before.recognized) {
            return false to "Vector 尚未识别本模块，请先在 Vector 模块列表里启用（新安装后可能需要重启一次）"
        }

        val cmd = StringBuilder()
        var changed = false
        if (!before.enabled) {
            cmd.append("$VECTOR_CLI modules enable $MODULE_PKG; ")
            changed = true
        }
        if (!before.systemScoped) {
            cmd.append("$VECTOR_CLI scope add $MODULE_PKG $SYSTEM_SCOPE; ")
            changed = true
        }
        if (!before.miLinkScoped) {
            cmd.append("$VECTOR_CLI scope add $MODULE_PKG $MILINK_SCOPE; ")
            changed = true
        }

        if (!changed) return true to "Vector 模块已启用，作用域完整"

        val r = RootShell.run(cmd.toString() + "echo __EPS_DONE__", 30)
        val after = moduleState()
        if (after.ready) {
            val rebootHint = if (!before.systemScoped) {
                "；system_server 侧需重启手机后生效（飞行模式兜底已由守护脚本接管）"
            } else {
                ""
            }
            return true to "已启用 Vector 模块并加入 system/MiLink 作用域$rebootHint"
        }
        return false to "Vector 配置未完全生效：${r.output.take(200)}"
    }

    /** 重启小米妙享，让新装的音频 hook 生效。会短暂断开电视连接。 */
    fun restartMiLink(): Boolean {
        val r = RootShell.run(
            "am force-stop com.milink.service; sleep 1; echo __EPS_OK__",
            20
        )
        return r.ok && r.output.contains("__EPS_OK__")
    }

    /**
     * 读飞行模式 / WiFi / 蓝牙的当前设置值。
     * MIUI 的 wifi_on：0=关闭、1=已启用（可能尚未连上）、2=已启用/已连接、3=已停用；
     * bluetooth_on：0=关闭，非 0=开启。不能只判断 ==2，否则“已启用但未连接”会误报为关。
     */
    fun readFlightState(ctx: Context): FlightState {
        val cr = ctx.contentResolver
        val wifiOn = Settings.Global.getInt(cr, "wifi_on", 0)
        val btOn = Settings.Global.getInt(cr, "bluetooth_on", 0)
        return FlightState(
            airplane = Settings.Global.getInt(cr, "airplane_mode_on", 0) == 1,
            wifi = wifiOn == 1 || wifiOn == 2,
            bluetooth = btOn != 0
        )
    }
}
