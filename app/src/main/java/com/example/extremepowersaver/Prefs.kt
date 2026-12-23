package com.example.extremepowersaver

import android.content.Context

/**
 * 命令与配置存储。
 */
object Prefs {
    private const val SP = "eps_prefs"
    private const val KEY_COMMAND = "command"
    private const val KEY_SHOW_TOAST = "show_toast"
    private const val KEY_AUTO_EXIT_ON_CHARGE = "auto_exit_on_charge"
    private const val KEY_IDLE_SCREEN_OFF = "idle_screen_off"
    private const val KEY_RESET_HOME = "reset_home_on_screen_off"
    private const val KEY_RESET_SILENT = "reset_home_silent"
    private const val KEY_NFC_BLOCK = "nfc_block_swipe_page"
    private const val KEY_FLIGHT_KEEP_RADIOS = "flight_keep_radios"
    private const val KEY_AUDIO_CAST_ALL = "audio_cast_all_apps"
    private const val KEY_TRAFFIC_GUARD = "traffic_guard"

    /** 闲置多久判定为「没人在用」，单位秒。447 = 7 分 27 秒。改这里就能调整时长。 */
    const val IDLE_TIMEOUT_SEC = 447

    /**
     * 息屏后多久把桌面翻回主页面，单位秒。
     *
     * 7 秒：息屏后 7 秒内又亮屏，说明只是看一眼，保持原页面不动；
     * 超过 7 秒，就在黑屏状态下把桌面重建回第一页，下次亮屏直接看到主屏。
     */
    const val RESET_HOME_DELAY_SEC = 7

    /**
     * 充电中「电量大到没必要再省电」的门槛，单位百分比。
     *
     * 充电状态 + 仍处于超级省电 + 电量 **大于** 这个值 → 自动退出超级省电并立刻息屏。
     * 写 77 就是 78% 起才会动手（严格大于）。改这里就能调整门槛。
     */
    const val EXIT_BATTERY_PCT = 77

    /** 默认命令：进入超级省电（已在小米11 / MIUI14 / Android13 实测可用） */
    const val DEFAULT_ENTER =
        "/system/bin/content call --uri content://com.miui.powercenter.powersaver " +
            "--method changeSuperPowerMode " +
            "--extra POWER_SUPERSAVE_MODE_OPEN:b:true " +
            "--extra POWER_SUPERSAVE_MODE_FROMUSER:b:true"

    /** 退出超级省电 */
    const val DEFAULT_EXIT =
        "/system/bin/content call --uri content://com.miui.powercenter.powersaver " +
            "--method changeSuperPowerMode " +
            "--extra POWER_SUPERSAVE_MODE_OPEN:b:false " +
            "--extra POWER_SUPERSAVE_MODE_FROMUSER:b:true"

    fun command(ctx: Context): String =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getString(KEY_COMMAND, DEFAULT_ENTER)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_ENTER

    fun setCommand(ctx: Context, cmd: String) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putString(KEY_COMMAND, cmd).apply()
    }

    fun showToast(ctx: Context): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOW_TOAST, true)

    fun setShowToast(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHOW_TOAST, v).apply()
    }

    /**
     * 是否启用「插上充电就自动退出超级省电」。
     *
     * 默认 true：这个 App 的用途本身就是「进入省电 + 插电自动退出」，
     * 若默认关闭，全新安装的设备会出现「能进省电但插电不退出」的假故障
     * （守护脚本压根没装）。用户可在设置页显式关闭，关闭后不再自动安装。
     */
    fun autoExitOnCharge(ctx: Context): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_EXIT_ON_CHARGE, true)

    fun setAutoExitOnCharge(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_EXIT_ON_CHARGE, v).apply()
    }

    /**
     * 是否启用「闲置息屏」：连续 [IDLE_TIMEOUT_SEC] 秒没有任何触屏，
     * 就退回桌面并息屏。超级省电模式下不生效。
     *
     * 默认 true —— 这个功能本质是把系统自动锁屏的时长管起来，
     * 开着不会比系统默认更打扰（系统默认通常 30 秒~2 分钟就锁了）。
     */
    fun idleScreenOff(ctx: Context): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getBoolean(KEY_IDLE_SCREEN_OFF, true)

    fun setIdleScreenOff(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_IDLE_SCREEN_OFF, v).apply()
    }

    /**
     * 是否启用「息屏归位主屏」：在桌面但不在第一页时息屏，
     * [RESET_HOME_DELAY_SEC] 秒后桌面自己翻回主页面（屏幕全程不亮）。
     *
     * 默认 true —— 纯属「下次亮屏更顺手」，没有任何打扰：
     * 全程黑屏完成，7 秒内亮屏还会自动取消。
     */
    fun resetHomeOnScreenOff(ctx: Context): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getBoolean(KEY_RESET_HOME, true)

    fun setResetHomeOnScreenOff(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_RESET_HOME, v).apply()
    }

    /**
     * 归位方式：是否跳过亮屏时那段空白等待。
     *
     * true（默认）= 静默翻页：不重建桌面，在息屏期间短暂点亮显示并把背光压到 0，
     * 借这个焦点按 HOME 把桌面滑回第一页。桌面进程始终活着，
     * 所以亮屏第一帧就是完整主屏——没有那 0.6 秒「只有壁纸、图标还没出来」。
     *
     * false = 重建桌面：CLEAR_TASK 让 Activity 重建，屏幕全程不亮，
     * 但亮屏后桌面要重新加载一次工作区，会看到约 0.6 秒的空白页。
     */
    fun resetSilent(ctx: Context): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getBoolean(KEY_RESET_SILENT, true)

    fun setResetSilent(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_RESET_SILENT, v).apply()
    }

    /**
     * 屏蔽 MIUI 的 NFC 刷卡页（彩蛋功能）。
     *
     * 刷门禁 / 公交时，小米智能卡会把整页「请靠近读卡器」顶到前台，
     * 正在用的 App 被挤到后台，还得手动切回来。勾选后由守护脚本
     * `pm disable` 掉那个 Activity：
     *
     *   com.miui.tsmclient/com.miui.tsmclient.ui.quick.DoubleClickActivity
     *
     * NFC 卡模拟走的是 SE 服务，不经过这个界面，所以刷卡本身不受影响。
     * 代价：双击电源键唤起刷卡页用的是同一个 Activity，勾选后也会一起失效。
     *
     * 默认 true —— 这个 App 的定位就是「把多余的动作拿掉」；
     * 想用刷卡页时在设置页取消勾选即可，脚本会把组件重新启用。
     */
    fun nfcBlockPopup(ctx: Context): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getBoolean(KEY_NFC_BLOCK, true)

    fun setNfcBlockPopup(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_NFC_BLOCK, v).apply()
    }

    /**
     * 飞行模式只断 SIM：开启飞行模式时不关闭 WiFi / 蓝牙。
     *
     * true（默认）——由 Vector 在 system_server 里拦截 WiFi/蓝牙的飞行模式处理；
     * 守护脚本同时做兜底恢复。蓝牙仍可自己开关，飞行模式不再替用户决定。
     */
    fun flightKeepRadios(ctx: Context): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getBoolean(KEY_FLIGHT_KEEP_RADIOS, true)

    fun setFlightKeepRadios(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FLIGHT_KEEP_RADIOS, v).apply()
    }

    /**
     * 把手机「全部音频」接到小米电视，而不是只捕获媒体音乐。
     *
     * true（默认）——Vector 在 com.milink.service 的音频捕获层取消
     * 「USAGE_MEDIA + 指定 UID」过滤，游戏、抖音、提示音等也走电视通道。
     */
    fun audioCastAllApps(ctx: Context): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUDIO_CAST_ALL, true)

    fun setAudioCastAllApps(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUDIO_CAST_ALL, v).apply()
    }

    /**
     * 流量守护：没有可用 WiFi（未连接，或连着但没互联网）时自动开飞行模式，
     * 并在移动数据累计满 20 MB 时立刻关闭移动数据。
     *
     * true（默认）——由守护脚本执行；飞行模式只断 SIM，WiFi/蓝牙不受影响。
     */
    fun trafficGuard(ctx: Context): Boolean =
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .getBoolean(KEY_TRAFFIC_GUARD, true)

    fun setTrafficGuard(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_TRAFFIC_GUARD, v).apply()
    }

    /** 是否有任意一个守护功能处于开启状态（决定脚本要不要装）。 */
    fun anyWatchEnabled(ctx: Context): Boolean =
        autoExitOnCharge(ctx) || idleScreenOff(ctx) ||
            resetHomeOnScreenOff(ctx) || nfcBlockPopup(ctx) ||
            flightKeepRadios(ctx) || trafficGuard(ctx)
}
