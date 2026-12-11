package com.example.extremepowersaver.hook

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Message
import android.os.SystemClock
import android.provider.Settings
import android.app.AndroidAppHelper
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * Vector / LSPosed 入口。
 *
 * 作用域：
 *   android            → system_server，接管飞行模式对 WiFi / 蓝牙的处理
 *   com.milink.service → 小米妙享，放开电视音频捕获的 UID / usage 限制
 *
 * 开关状态从 Settings.Global 读取，键名必须与 EpsFeatures 保持一致：
 *   eps_flight_keep_radios
 *   eps_audio_cast_all
 */
class EpsHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        when (lpparam.packageName) {
            "android" -> hookSystemServer(lpparam)
            "com.milink.service" -> hookMiLink(lpparam)
        }
    }

    // ------------------------------------------------------------------
    // 飞行模式：只断 SIM，保留 WiFi / 蓝牙
    // ------------------------------------------------------------------

    private fun hookSystemServer(lpparam: XC_LoadPackage.LoadPackageParam) {
        hookBluetooth(lpparam)
        // WiFi 的状态机在 APEX 的 service-wifi.jar 里，system_server 的 boot classloader
        // 看不到它。用 SystemServer 自己的 SystemServerClassLoaderFactory 拿到同一个
        // PathClassLoader，否则会 ClassNotFoundException（Android 13 / MIUI 14 实测）。
        val wifiLoader = wifiClassLoader(lpparam)
        if (wifiLoader == null) {
            XposedBridge.log("[EPS] wifi classloader unavailable; skip WiFi hooks")
            return
        }
        hookWifiState(
            lpparam,
            wifiLoader,
            "com.android.server.wifi.ActiveModeWarden\$WifiController\$EnabledState",
            "processMessageFiltered"
        )
        hookWifiState(
            lpparam,
            wifiLoader,
            "com.android.server.wifi.ActiveModeWarden\$WifiController\$DefaultState",
            "processMessage"
        )
        hookWifiState(
            lpparam,
            wifiLoader,
            "com.android.server.wifi.ActiveModeWarden\$WifiController\$DisabledState",
            "processMessageFiltered"
        )
    }

    private fun wifiClassLoader(lpparam: XC_LoadPackage.LoadPackageParam): ClassLoader? {
        return try {
            val factory = XposedHelpers.findClass(
                "com.android.internal.os.SystemServerClassLoaderFactory",
                lpparam.classLoader
            )
            val method = factory.getDeclaredMethod(
                "getOrCreateClassLoader",
                String::class.java,
                ClassLoader::class.java,
                Boolean::class.javaPrimitiveType
            )
            method.isAccessible = true
            // 与 SystemServiceManager.startServiceFromJar 使用的缓存 key 完全一致。
            val loader = method.invoke(
                null,
                "/apex/com.android.wifi/javalib/service-wifi.jar",
                ClassLoader.getSystemClassLoader(),
                false
            ) as? ClassLoader
            XposedBridge.log("[EPS] wifi classloader -> ${loader?.javaClass?.name}")
            loader
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] wifi classloader failed: ${t.javaClass.simpleName} ${t.message}")
            null
        }
    }

    /**
     * MIUI 原本的 shouldSkipAirplaneModeChange() 只在「蓝牙开着 + 飞行模式开 +
     * 有媒体设备连接」时返回 true。这里把它扩展成：只要本功能开着且蓝牙原本是开的，
     * 就跳过飞行模式对蓝牙的关闭动作。蓝牙原本关着则走原逻辑，不会强行打开。
     */
    private fun hookBluetooth(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                "com.android.server.bluetooth.BluetoothAirplaneModeListener",
                lpparam.classLoader,
                "shouldSkipAirplaneModeChange",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!flightKeepEnabled()) return
                        val helper = try {
                            XposedHelpers.getObjectField(param.thisObject, "mAirplaneHelper")
                        } catch (t: Throwable) {
                            null
                        } ?: return

                        val btOn = try {
                            XposedHelpers.callMethod(helper, "isBluetoothOn") as? Boolean ?: false
                        } catch (t: Throwable) {
                            false
                        }
                        val airOn = try {
                            XposedHelpers.callMethod(helper, "isAirplaneModeOn") as? Boolean ?: false
                        } catch (t: Throwable) {
                            false
                        }
                        if (btOn && airOn) {
                            param.result = true
                            XposedBridge.log("[EPS] Bluetooth airplane-off suppressed (bt was on)")
                        }
                    }
                }
            )
            XposedBridge.log("[EPS] hooked BluetoothAirplaneModeListener")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook Bluetooth failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /**
     * WiFiController 收到 CMD_AIRPLANE_TOGGLED（0x26009）时，
     * EnabledState 会把请求交给 DefaultState，后者执行 shutdownWifi()。
     * 在三个可能处理该消息的状态里直接标记 handled，WiFi 就保持原状：
     * 原本开着的继续开，原本关着的继续关。
     */
    private fun hookWifiState(
        lpparam: XC_LoadPackage.LoadPackageParam,
        classLoader: ClassLoader,
        className: String,
        methodName: String
    ) {
        try {
            XposedHelpers.findAndHookMethod(
                className,
                classLoader,
                methodName,
                Message::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!flightKeepEnabled()) return
                        val msg = param.args.getOrNull(0) as? Message ?: return
                        if (msg.what == CMD_AIRPLANE_TOGGLED) {
                            param.result = true
                            XposedBridge.log("[EPS] WiFi airplane toggle suppressed by $className")
                        }
                    }
                }
            )
            XposedBridge.log("[EPS] hooked $className.$methodName")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook $className.$methodName failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    // ------------------------------------------------------------------
    // 电视音频：把「USAGE_MEDIA + 指定 UID」改成「所有已安装 App 的 UID」
    // ------------------------------------------------------------------

    private fun hookMiLink(lpparam: XC_LoadPackage.LoadPackageParam) {
        XposedBridge.log("[EPS] module build 2026-12-11-rebridge-loop")
        hookMicRecorder(lpparam)
        hookMiuiRecorderWrapper(lpparam)
        hookMiuiRecorder(lpparam)
        hookAudioMixingRule(lpparam)
        hookTvVolumeMirror(lpparam)
        hookDownTimer(lpparam)
        hookCaptureLifecycle(lpparam)
        hookPlayAudioServiceInstance(lpparam)
        hookCapturePcmLevel(lpparam)
        startAudioWatchdog(lpparam)
    }

    /**
     * v1.14：听采集到的 PCM 到底有没有声音。
     *
     * 现场教训：游戏刚启动时停在「更新公告 + 三角按钮」那一页，这页本身没有声音，
     * 这时候重建投送没用 —— 等真正进游戏、音乐起来了，电视端还是那副「没有会话」的样子。
     * 只有**在真有音频在流的时候**重建一次，电视才会开始放（用户实测确认）。
     *
     * 这里挂 MiLink 采集用的那条 AudioRecord 的 read()，算 RMS；
     * 超过阈值就把 lastPcmLoudAt 更新一下，看门狗据此决定什么时候重建。
     */
    private fun hookCapturePcmLevel(lpparam: XC_LoadPackage.LoadPackageParam) {
        val classLoader = lpparam.classLoader

        fun onPcm(rms: Double) {
            lastPcmRms = rms
            val now = SystemClock.uptimeMillis()
            lastPcmReadAt = now
            if (rms > PCM_HEALTHY_RMS) lastPcmQuietSince = now
            // 每 10 秒留一条电平心跳，方便现场判断「采集里到底有没有声音」
            if (now - lastPcmLogAt > 10000L) {
                lastPcmLogAt = now
                XposedBridge.log("[EPS] pcm rms=%.0f".format(rms))
            }
        }

        val hook = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                try {
                    val n = (param.result as? Int) ?: return
                    if (n <= 0) return
                    val arg = param.args.getOrNull(0)
                    when (arg) {
                        // 实际走的是这条：MicRecorder 用 read(ByteBuffer, int)
                        is java.nio.ByteBuffer -> {
                            val dup = arg.duplicate()
                            dup.order(java.nio.ByteOrder.LITTLE_ENDIAN)
                            dup.position(0)
                            dup.limit(minOf(n, dup.capacity()))
                            var sum = 0.0
                            var count = 0
                            while (dup.remaining() >= 2) {
                                val s = dup.short.toInt()
                                sum += s.toDouble() * s
                                count++
                            }
                            if (count > 0) onPcm(Math.sqrt(sum / count))
                        }

                        is ByteArray -> {
                            if (n > arg.size) return
                            var sum = 0.0
                            var count = 0
                            var i = 0
                            while (i + 1 < n) {
                                val s = ((arg[i + 1].toInt() shl 8) or (arg[i].toInt() and 0xFF)).toShort().toInt()
                                sum += s.toDouble() * s
                                count++
                                i += 2
                            }
                            if (count > 0) onPcm(Math.sqrt(sum / count))
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }

        var hooked = 0
        val p = Int::class.javaPrimitiveType!!
        val signatures = arrayOf(
            arrayOf<Class<*>>(java.nio.ByteBuffer::class.java, p),
            arrayOf<Class<*>>(java.nio.ByteBuffer::class.java, p, p),
            arrayOf<Class<*>>(ByteArray::class.java, p, p),
            arrayOf<Class<*>>(ByteArray::class.java, p, p, p)
        )
        for (sig in signatures) {
            try {
                XposedHelpers.findAndHookMethod(AudioRecord::class.java, "read", *sig, hook)
                hooked++
            } catch (t: Throwable) {
                XposedBridge.log("[EPS] hook AudioRecord.read failed: ${t.javaClass.simpleName}")
            }
        }
        XposedBridge.log("[EPS] PCM level hooks: $hooked")
    }

    /**
     * v1.14：记住 MIUI 新投送栈的 MiPlayAudioService 实例。
     *
     * 现场（v1.13 复查）：暂停音乐 → 进光遇，手机侧混音里有真实电平（-30 dB），
     * WiFi 也在往电视发（约 300 kbps），但电视一声不出；用户手动「手机 → 电视」
     * 切一次立刻恢复。抓日志确认那次切换实际走的是
     * DeviceManager.onSelectDevice(record, type=4) → addOutputDevice → startMirror，
     * 也就是整条 mirror 会话被停掉重建。
     *
     * 要复刻这个动作，必须拿到 DeviceManager 实例，所以先记住服务对象。
     */
    private fun hookPlayAudioServiceInstance(lpparam: XC_LoadPackage.LoadPackageParam) {
        var hooked = 0
        try {
            val cls = XposedHelpers.findClass(
                "com.miui.miplay.audio.service.MiPlayAudioService",
                lpparam.classLoader
            )
            // 构造函数签名在不同 MIUI 版本上不完全一致，直接遍历声明的构造器挂钩。
            for (ctor in cls.declaredConstructors) {
                if (ctor.parameterTypes.size != 1) continue
                if (ctor.parameterTypes[0] != Context::class.java) continue
                try {
                    XposedBridge.hookMethod(ctor, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            audioSvcRef = param.thisObject
                            XposedBridge.log("[EPS] play audio service captured")
                        }
                    })
                    hooked++
                } catch (t: Throwable) {
                    XposedBridge.log("[EPS] hook ctor variant failed: ${t.javaClass.simpleName}")
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] find audio.service class failed: ${t.javaClass.simpleName} ${t.message}")
        }
        // 兜底：设备列表一变就会走 onDeviceChange，顺手把实例记下来。
        try {
            XposedHelpers.findAndHookMethod(
                "com.miui.miplay.audio.service.MiPlayAudioService",
                lpparam.classLoader,
                "onDeviceChange",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (audioSvcRef == null) {
                            audioSvcRef = param.thisObject
                            XposedBridge.log("[EPS] play audio service captured (device change)")
                        }
                    }
                }
            )
            hooked++
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook onDeviceChange failed: ${t.javaClass.simpleName} ${t.message}")
        }
        XposedBridge.log("[EPS] play audio service hooks: $hooked")
    }

    /**
     * v1.11：10 分钟「无媒体会话」倒计时。
     *
     * runDownTimer() 会在顶部媒体会话消失（暂停/退出）后启动一个 10 分钟的
     * CountDownTimer，到点调用 releasePowerWaste() 释放设备连接 —— 也就是
     * 「游戏玩一会儿就断回手机」的根源：游戏没有 MediaSession，MiLink 一直
     * 认为「没有在播放」，10 分钟后主动把投屏断掉。
     *
     * 全量音频模式下保持投屏常驻，直接跳过这个倒计时。
     */
    private fun hookDownTimer(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.MiPlayAudioService",
                lpparam.classLoader,
                "runDownTimer",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        param.result = null
                        XposedBridge.log("[EPS] down timer suppressed (all-audio mode)")
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MiPlayAudioService.runDownTimer")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook runDownTimer failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /**
     * v1.11：音量键接管电视音量的「通道是否在线」判断。
     *
     * 之前只有 MiPlayAudioService.startCapture（有媒体会话开始播放）才把
     * tvAudioActive 置 true，所以玩游戏、刷抖音、放提示音时音量键又变回
     * 只调手机 —— 用户感知就是「两个音量通道」。
     *
     * 现在改为跟随投屏音频管线本身：MicRecorder.prepare()（投屏音频通道建立）
     * 置 true，MicRecorder.release()（投屏结束）置 false。
     */
    private fun hookCaptureLifecycle(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.mirror.MicRecorder",
                lpparam.classLoader,
                "prepare",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        tvAudioActive = true
                        muteGuardUntil = SystemClock.uptimeMillis() + 3000L
                        XposedBridge.log("[EPS] TV audio pipeline prepared -> volume keys follow TV")
                        // 投屏刚建好，等 MiLink 把会话连上再把电视音量拉到记住的值（≤40%）
                        Thread {
                            try {
                                Thread.sleep(1500L)
                                if (audioCastAllEnabled() && tvAudioActive) {
                                    pushStoredTvVolume("cast start")
                                    refreshMediaVolume("cast start")
                                }
                            } catch (_: Throwable) {
                            }
                        }.apply { isDaemon = true }.start()
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MicRecorder.prepare")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook MicRecorder.prepare failed: ${t.javaClass.simpleName} ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.mirror.MicRecorder",
                lpparam.classLoader,
                "release",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        tvAudioActive = false
                        XposedBridge.log("[EPS] TV audio pipeline released")
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MicRecorder.release")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook MicRecorder.release failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /**
     * v1.11：新播放器「重挂混音」看门狗。
     *
     * 现场（MusicFree 暂停后打开光遇）：
     *   - 光遇的 AAudio 音轨确实被路由进了 remote submix（deviceId 1479），
     *     但整条混音输出只有 -50 dB，也就是游戏写进来的是静音；
     *   - 手动切「手机 → 电视」后立刻恢复，说明是混音/路由状态卡住，不是游戏没声。
     *
     * 这里模拟那次切换里最关键的一步：重新 detach/attach 混音规则
     * （MiuiAudioPlaybackRecorder.updateUid），让新起来的播放器重新挂进 submix。
     * 每出现一批新的播放器 UID 只做一次，2.5 秒内不重复。
     */
    private fun startAudioWatchdog(lpparam: XC_LoadPackage.LoadPackageParam) {
        val classLoader = lpparam.classLoader
        val thread = Thread {
            val seenUids = LinkedHashSet<Int>()
            var lastKickAt = 0L
            while (true) {
                try {
                    Thread.sleep(1500L)
                    if (!audioCastAllEnabled()) {
                        seenUids.clear()
                        continue
                    }
                    val ctx = appContext() ?: continue
                    val cr = ctx.contentResolver

                    // 调试开关：settings put global eps_audio_kick 1 强制重挂一次
                    val force = try {
                        Settings.Global.getInt(cr, GLOBAL_AUDIO_KICK, 0) == 1
                    } catch (t: Throwable) {
                        false
                    }
                    if (force) {
                        try {
                            Settings.Global.putInt(cr, GLOBAL_AUDIO_KICK, 0)
                        } catch (_: Throwable) {
                        }
                    }

                    if (!tvAudioActive) {
                        seenUids.clear()
                        continue
                    }

                    // 调试开关：settings put global eps_audio_repair 1 手动触发一次采集重建
                    val repair = try {
                        Settings.Global.getInt(cr, GLOBAL_AUDIO_REPAIR, 0) == 1
                    } catch (t: Throwable) {
                        false
                    }
                    if (repair) {
                        try {
                            Settings.Global.putInt(cr, GLOBAL_AUDIO_REPAIR, 0)
                        } catch (_: Throwable) {
                        }
                        repairAudio(classLoader, "manual")
                    }

                    // 调试开关：settings put global eps_cast_rebridge 1 手动触发一次「手机→电视」重连
                    val rebridge = try {
                        Settings.Global.getInt(cr, GLOBAL_CAST_REBRIDGE, 0) == 1
                    } catch (t: Throwable) {
                        false
                    }
                    if (rebridge) {
                        try {
                            Settings.Global.putInt(cr, GLOBAL_CAST_REBRIDGE, 0)
                        } catch (_: Throwable) {
                        }
                        Thread { rebridgeCast("manual") }.apply { isDaemon = true }.start()
                    }

                    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: continue
                    // getActivePlaybackConfigurations / isActive / getClientUid 是 @SystemApi，
                    // 编译期 android.jar 里没有，统一走反射。
                    val uids = try {
                        val result = LinkedHashSet<Int>()
                        val games = LinkedHashSet<Int>()
                        val configs = XposedHelpers.callMethod(am, "getActivePlaybackConfigurations")
                            as? Collection<*> ?: emptyList<Any>()
                        for (cfg in configs) {
                            val active = XposedHelpers.callMethod(cfg, "isActive") as? Boolean ?: false
                            if (!active) continue
                            val attrs = XposedHelpers.callMethod(cfg, "getAudioAttributes")
                                as? AudioAttributes ?: continue
                            if (!WATCH_USAGES.contains(attrs.usage)) continue
                            val uid = XposedHelpers.callMethod(cfg, "getClientUid") as? Int ?: -1
                            if (uid < 0) continue
                            result.add(uid)
                            if (attrs.usage == USAGE_GAME) games.add(uid)
                        }
                        gameUidsNow = games
                        result
                    } catch (t: Throwable) {
                        XposedBridge.log("[EPS] read playback configs failed: ${t.javaClass.simpleName}")
                        emptySet<Int>()
                    }

                    val newcomers = uids.filter { !seenUids.contains(it) }
                    seenUids.retainAll(uids)
                    seenUids.addAll(uids)

                    val now = SystemClock.uptimeMillis()
                    if ((force || newcomers.isNotEmpty()) && now - lastKickAt > 2500L) {
                        lastKickAt = now
                        XposedBridge.log(
                            "[EPS] re-arm capture: force=$force newcomers=${newcomers.joinToString(",")} " +
                                "playing=${uids.joinToString(",")}"
                        )
                        kickCapture(classLoader)
                    }

                    // ── 游戏进行中的投送闭环重建（v1.14）──
                    //
                    // 现场事实：音乐暂停后进游戏，游戏音频确实被混进了 remote submix，
                    // 但电视端播放器停在「没有会话」的状态上，谁都不出声；
                    // 手动切一次「手机 → 电视」（内部是 onSelectDevice(record, 4)）
                    // 才会重建整条投送会话，声音立刻回来。
                    //
                    // 判断「好了没有」只看采集电平：正常出声在 3000 以上，
                    // 卡住时只有 100~300（几乎是静音）。所以做成闭环：
                    //   游戏在前台 + 采集在流动 + 一直是低电平 → 重建一次；
                    //   一旦电平回到正常区间，就认为这一局已经好了，不再折腾。
                    if (gameUidsNow.isEmpty()) {
                        if (now - lastGameSeenAt > 5000L) {
                            lastPcmHealthyAt = 0L
                            gameRebridgeAttempts = 0
                        }
                    } else {
                        lastGameSeenAt = now
                    }

                    val pcmFlowing = now - lastPcmReadAt < 1500L
                    if (pcmFlowing && lastPcmRms >= PCM_HEALTHY_RMS) lastPcmHealthyAt = now

                    if (gameUidsNow.isNotEmpty() && now - lastGameDiagAt > 10000L) {
                        lastGameDiagAt = now
                        XposedBridge.log(
                            "[EPS] game uids=${gameUidsNow.joinToString(",")} rms=${"%.0f".format(lastPcmRms)} " +
                                "flow=$pcmFlowing healthyAgo=${now - lastPcmHealthyAt} tries=$gameRebridgeAttempts"
                        )
                    }

                    // 6 秒没听到任何信号 → 认为这条投送哑了，重建一次（最多 3 次）
                    val aliveAgo = if (lastPcmHealthyAt > 0L) now - lastPcmHealthyAt else Long.MAX_VALUE
                    if (gameRebridgeEnabled() && gameUidsNow.isNotEmpty() && pcmFlowing &&
                        aliveAgo > 6000L && gameRebridgeAttempts < 3 &&
                        now - lastGameRepairAt > 25000L
                    ) {
                        lastGameRepairAt = now
                        gameRebridgeAttempts++
                        lastPcmHealthyAt = now
                        XposedBridge.log(
                            "[EPS] game audio stuck (attempt ${gameRebridgeAttempts}) -> rebridge cast"
                        )
                        Thread {
                            try {
                                Thread.sleep(1200L)
                                if (audioCastAllEnabled() && tvAudioActive) {
                                    rebridgeCast("game stuck")
                                }
                            } catch (_: Throwable) {
                            }
                        }.apply { isDaemon = true }.start()
                    }

                    // 回退路径（eps_game_rebridge = 0）：仍旧只重开采集
                    val gameNewcomers = gameUidsNow.filter { !seenGameUids.contains(it) }
                    seenGameUids.retainAll(gameUidsNow)
                    seenGameUids.addAll(gameUidsNow)
                    if (!gameRebridgeEnabled() && gameNewcomers.isNotEmpty() &&
                        now - lastGameRepairAt > 15000L
                    ) {
                        lastGameRepairAt = now
                        XposedBridge.log(
                            "[EPS] game audio appeared (${gameNewcomers.joinToString(",")}) -> schedule repair"
                        )
                        Thread {
                            try {
                                Thread.sleep(3000L)
                                if (audioCastAllEnabled() && tvAudioActive) {
                                    repairAudio(classLoader, "game start")
                                }
                            } catch (_: Throwable) {
                            }
                        }.apply { isDaemon = true }.start()
                    }
                } catch (t: Throwable) {
                    XposedBridge.log("[EPS] audio watchdog: ${t.javaClass.simpleName} ${t.message}")
                    try {
                        Thread.sleep(3000L)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        thread.name = "EPS-AudioWatchdog"
        thread.isDaemon = true
        thread.start()
        XposedBridge.log("[EPS] audio watchdog started")
    }

    /** 重新 detach/attach 混音规则，等价于手动切一次输出里的「重挂」动作。 */
    private fun kickCapture(classLoader: ClassLoader) {
        // 第一次失败（录制器刚建好时 MiLink 内部集合可能还没初始化）就隔 900ms 再试一次
        for (attempt in 0..1) {
            try {
                val svcClass = XposedHelpers.findClass(
                    "com.xiaomi.miplay.mylibrary.MiPlayAudioService",
                    classLoader
                )
                val callback = XposedHelpers.getStaticObjectField(svcClass, "ICaptureCallBack")
                if (callback == null) {
                    XposedBridge.log("[EPS] kick skipped: capture callback is null")
                    return
                }
                val ctx = appContext() ?: return
                val uids = audioUids(ctx)
                XposedHelpers.callMethod(callback, "startCapture", uids, 48000, 0x0c, 2)
                XposedBridge.log("[EPS] kick capture done (${uids.size} uids, try ${attempt + 1})")
                return
            } catch (t: Throwable) {
                XposedBridge.log(
                    "[EPS] kick capture failed (try ${attempt + 1}): " +
                        "${t.javaClass.simpleName} ${t.message}"
                )
                try {
                    Thread.sleep(900L)
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * v1.13：把 MiLink 的采集通道「停一下再开」。
     *
     * 现场（暂停音乐 → 开光遇）：光遇的 GAME 音轨确实在 remote submix 里、G db 0，
     * 但整条混音输出只有 -48 dB；同一条音轨上挂着一个 audioserver 的
     * 「Volume listener for Music」效果器，而能正常出声的 MusicFree 那条挂的是
     * Equalizer、且没启用。用户手动切成手机会把整个采集拆掉重建，重建后游戏声就正常。
     *
     * 这里用 MiLink 自己的 MicRecorder.pause()/resume() 做一次等效重建：
     * mMic.stop() → 混音输出失去消费者并重建 → mMic.startRecording()。
     */
    private fun repairAudio(classLoader: ClassLoader, reason: String) {
        val mic = micRecorder(classLoader) ?: return
        XposedBridge.log("[EPS] audio repair start ($reason)")
        // 只对采集用的 AudioRecord 做 stop/start，绕开 MicRecorder.pause()/resume()：
        // 后者会顺带 flush 编码器，导致 MediaCodec.queueInputBuffer 抛
        // CodecException(DEAD_OBJECT) 把 :audio 进程打死（v1.13 第一版踩过）。
        val rec = try {
            XposedHelpers.getObjectField(mic, "mMic") as? AudioRecord
        } catch (t: Throwable) {
            null
        }
        if (rec == null) {
            XposedBridge.log("[EPS] repair skipped: AudioRecord is null")
            return
        }
        try {
            rec.stop()
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] repair stop failed: ${t.javaClass.simpleName} ${t.message}")
            return
        }
        try {
            Thread.sleep(220L)
        } catch (_: Throwable) {
        }
        try {
            rec.startRecording()
            XposedBridge.log("[EPS] audio repair done ($reason, 220ms gap)")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] repair restart failed: ${t.javaClass.simpleName} ${t.message}")
            return
        }
        // MIUI 会给游戏音轨下 audio_game_sound_mode_switch=on，游戏音效会被送到
        // 游戏音效通道处理；这里把它关掉，避免和采集重建互相打架。
        try {
            val asCls = Class.forName("android.media.AudioSystem")
            XposedHelpers.callStaticMethod(
                asCls,
                "setParameters",
                "audio_game_sound_mode_switch=off"
            )
            XposedBridge.log("[EPS] game sound mode -> off")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] setParameters failed: ${t.javaClass.simpleName} ${t.message}")
        }
        refreshMediaVolume("repair")
    }

    /**
     * v1.14：把投送会话真的「停一下再重建」，等价于用户手动「手机 → 电视」。
     *
     * 抓日志确认：那次切换在 MIUI 新投送栈里就是
     * DeviceManager.onSelectDevice(record, type=4) → addOutputDevice → startMirror；
     * 选回手机则是同一条路走本地设备分支（stopProjection + switchToLocal）。
     * 所以这里照抄：先选本地（拆掉 mirror），等 1.2 秒再选电视（重建 mirror）。
     *
     * 为什么必须重建整条会话：现场电视端不出声时，手机侧混音电平是正常的
     * （-30 dB）、WiFi 也仍在发（约 300 kbps），说明采集和上行都没问题，
     * 卡住的是电视那一端的播放器；只有重开 mirror 才会重新下发音频会话。
     */
    private fun rebridgeCast(reason: String) {
        val svc = audioSvcRef
        if (svc == null) {
            XposedBridge.log("[EPS] rebridge skipped: audio service not captured")
            return
        }
        val dm = try {
            XposedHelpers.getObjectField(svc, "mDeviceManager")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] rebridge: no device manager (${t.javaClass.simpleName})")
            null
        } ?: return

        var local: Any? = null
        var remote: Any? = null
        try {
            val devices = XposedHelpers.callMethod(dm, "getAllDevice", false) as? List<*>
            devices?.forEach { rec ->
                if (rec == null) return@forEach
                try {
                    val info = XposedHelpers.callMethod(rec, "getDeviceInfo")
                    when (XposedHelpers.callMethod(info, "getType") as? Int ?: -1) {
                        0 -> local = rec
                        1 -> remote = rec
                    }
                } catch (_: Throwable) {
                }
            }
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] rebridge list failed: ${t.javaClass.simpleName} ${t.message}")
            return
        }

        XposedBridge.log(
            "[EPS] rebridge start ($reason) local=${local != null} remote=${remote != null}"
        )
        try {
            if (local != null) {
                val r = XposedHelpers.callMethod(dm, "onSelectDevice", local, 4)
                XposedBridge.log("[EPS] rebridge -> local ret=$r")
            }
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] rebridge local failed: ${t.javaClass.simpleName} ${t.message}")
        }
        try {
            Thread.sleep(1200L)
        } catch (_: Throwable) {
        }
        try {
            if (remote != null) {
                val r = XposedHelpers.callMethod(dm, "onSelectDevice", remote, 4)
                XposedBridge.log("[EPS] rebridge -> remote ret=$r")
            }
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] rebridge remote failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /** 把媒体音量的值原样再写一遍，逼音量效果器重新读一次（不动电视）。 */
    private fun refreshMediaVolume(reason: String) {
        try {
            val ctx = appContext() ?: return
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val idx = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) return
            // ±1 再回原位：值不变，但会产生真正的事件，让效果器重新对齐。
            val guard = muteGuardUntil
            muteGuardUntil = SystemClock.uptimeMillis() + 2000L
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (idx < max) 1 else -1, 0)
            Thread.sleep(120L)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0)
            muteGuardUntil = guard
            XposedBridge.log("[EPS] media volume refreshed at $idx/$max ($reason)")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] refresh volume failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /** 通过 MiPlayAudioService.ICaptureCallBack 的 this$0 反查 MiLink 的 MicRecorder 实例。 */
    private fun micRecorder(classLoader: ClassLoader): Any? {
        return try {
            val svcClass = XposedHelpers.findClass(
                "com.xiaomi.miplay.mylibrary.MiPlayAudioService",
                classLoader
            )
            val callback = XposedHelpers.getStaticObjectField(svcClass, "ICaptureCallBack")
            if (callback == null) {
                XposedBridge.log("[EPS] repair skipped: capture callback is null")
                return null
            }
            XposedHelpers.getObjectField(callback, "this\$0")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] mic recorder lookup failed: ${t.javaClass.simpleName} ${t.message}")
            null
        }
    }

    /**
     * 统一音量：音量键改的是手机媒体音量（native 音量条也会动）。
     * MiLink 的 AudioManagerHelper 已经监听 VOLUME_CHANGED_ACTION，并回调
     * MiPlayAudioService.LocalVolumeChange(volume)。这里在这个回调里把同一个
     * 0..100 的音量值直接下发给当前所有已连接电视，电视音量就和手机音量条
     * 完全同一条了；音量键不再需要单独找电视的音量通道。
     */
    private fun hookTvVolumeMirror(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            val recordClass = XposedHelpers.findClass(
                "com.xiaomi.miplay.mylibrary.session.ActiveSessionRecord",
                lpparam.classLoader
            )
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.MiPlayAudioService",
                lpparam.classLoader,
                "startCapture",
                recordClass,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        tvAudioActive = true
                        serviceRef = param.thisObject
                        // 这次调用内部会 ADJUST_MUTE 一秒再恢复，期间的 0 音量不能镜像到电视
                        muteGuardUntil = SystemClock.uptimeMillis() + 3000L
                        XposedBridge.log("[EPS] TV audio capture active (service)")
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MiPlayAudioService.startCapture")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook startCapture failed: ${t.javaClass.simpleName} ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.MiPlayAudioService",
                lpparam.classLoader,
                "stopCapture",
                IntArray::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        tvAudioActive = false
                        XposedBridge.log("[EPS] TV audio capture stopped (service)")
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MiPlayAudioService.stopCapture")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook service stopCapture failed: ${t.javaClass.simpleName} ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.mirror.MicRecorder\$1",
                lpparam.classLoader,
                "stopCapture",
                IntArray::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        tvAudioActive = false
                        XposedBridge.log("[EPS] TV audio capture stopped")
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MicRecorder$1.stopCapture")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook stopCapture failed: ${t.javaClass.simpleName} ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.MiPlayAudioService",
                lpparam.classLoader,
                "LocalVolumeChange",
                Int::class.javaPrimitiveType!!,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled() || !tvAudioActive) return
                        val now = SystemClock.uptimeMillis()
                        // 电视 → 手机的回写还没走完，别把它当成一次按键又发回电视
                        if (now - lastTvToPhoneAt < 1500L) return
                        val volume = param.args.getOrNull(0) as? Int ?: return
                        // MiLink 每次 startCapture 都会把媒体流 ADJUST_MUTE 一秒再恢复，
                        // 那一秒里的 0 / 极低音量不是用户按的，绝不能下发到电视，
                        // 否则电视会被调到 0，松开后又被防回环挡住，就再也回不来了。
                        if (now < muteGuardUntil) {
                            XposedBridge.log("[EPS] volume $volume ignored (mute guard)")
                            return
                        }
                        // MiLink 的百分比是截断的（150 档里按 1 格按会一直停在同一个整数），
                        // 这里按手机当前音量档位重新四舍五入，保证每按一下都能动 1%。
                        val precise = try {
                            val ctx = appContext()
                            val am = ctx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                            val max = am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
                            if (am != null && max > 0) {
                                val idx = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                                (idx * 100 + max / 2) / max
                            } else {
                                volume
                            }
                        } catch (t: Throwable) {
                            volume
                        }
                        val tvVolume = precise.coerceIn(0, TV_VOLUME_MAX)
                        // 同一个值在 2.5s 内重复回调（界面刷新、别的模块 setStreamVolume）不重复下发
                        if (tvVolume == lastSentTvPercent && now - lastPhoneToTvAt < 2500L) return
                        val service = param.thisObject
                        val map = try {
                            XposedHelpers.getObjectField(service, "cmdSessionControlMap") as? Map<*, *>
                        } catch (t: Throwable) {
                            null
                        } ?: return
                        if (map.isEmpty()) return

                        var sent = 0
                        for (ctl in map.values) {
                            try {
                                XposedHelpers.callMethod(ctl, "setVolume", tvVolume)
                                sent++
                            } catch (t: Throwable) {
                                XposedBridge.log(
                                    "[EPS] TV volume set failed: ${t.javaClass.simpleName} ${t.message}"
                                )
                            }
                        }
                        if (sent > 0) {
                            lastPhoneToTvAt = now
                            lastSentTvPercent = tvVolume
                            XposedBridge.log(
                                "[EPS] phone volume $precise -> TV $tvVolume ($sent device)" +
                                    if (tvVolume != precise) " [capped at $TV_VOLUME_MAX]" else ""
                            )
                            try {
                                val ctx = appContext()
                                if (ctx != null) {
                                    Settings.Global.putInt(
                                        ctx.contentResolver,
                                        GLOBAL_TV_VOLUME,
                                        tvVolume
                                    )
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MiPlayAudioService.LocalVolumeChange -> TV")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook LocalVolumeChange failed: ${t.javaClass.simpleName} ${t.message}")
        }

        // 电视遥控器改音量时，把同一个百分比写回手机媒体音量，
        // 这样手机音量条和电视始终是同一条（不再两个通道各调各的）。
        try {
            val deviceClass = XposedHelpers.findClass(
                "com.xiaomi.miplay.mylibrary.MiDevice",
                lpparam.classLoader
            )
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.MiPlayAudioService",
                lpparam.classLoader,
                "volumeChange",
                deviceClass,
                Int::class.javaPrimitiveType!!,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        val percent = param.args.getOrNull(1) as? Int ?: return
                        applyPhoneVolumeFromTv(percent)
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MiPlayAudioService.volumeChange -> phone")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook volumeChange failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /** 电视端改了音量：同步手机媒体音量条，形成双向统一；超过 40% 立刻压回去。 */
    private fun applyPhoneVolumeFromTv(percent: Int) {
        try {
            val now = SystemClock.uptimeMillis()
            if (now - lastTvToPhoneAt < 1500L) return
            // 电视把我们刚下发的值原样回传（16ms 内），这是回声不是用户在按遥控器，
            // 不能再拿它去改手机音量条，否则两边会互相拉扯、越拉越低。
            if (percent == lastSentTvPercent && now - lastPhoneToTvAt < 3000L) return
            val ctx = appContext() ?: return
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) return

            // 电视那边（遥控器/系统恢复上次音量）超过硬上限：立即压回 40%
            if (percent > TV_VOLUME_MAX) {
                lastTvToPhoneAt = now
                sendTvVolume(TV_VOLUME_MAX)
                persistTvVolume(TV_VOLUME_MAX)
                lastSentTvPercent = TV_VOLUME_MAX
                lastPhoneToTvAt = now
                XposedBridge.log("[EPS] TV volume $percent% over cap -> forced $TV_VOLUME_MAX%")
            } else {
                persistTvVolume(percent)
            }

            val effective = percent.coerceIn(0, TV_VOLUME_MAX)
            var target = effective * max / 100
            if (effective > 0 && target < 1) target = 1
            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != target) {
                lastTvToPhoneAt = now
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
            XposedBridge.log("[EPS] TV volume $percent% -> phone index $target/$max")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] apply phone volume failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /** 把音量下发给所有已连接的电视（内部统一入口）。 */
    private fun sendTvVolume(percent: Int): Int {
        val svc = serviceRef ?: return 0
        val map = try {
            XposedHelpers.getObjectField(svc, "cmdSessionControlMap") as? Map<*, *>
        } catch (t: Throwable) {
            null
        } ?: return 0
        var sent = 0
        for (ctl in map.values) {
            try {
                XposedHelpers.callMethod(ctl, "setVolume", percent)
                sent++
            } catch (t: Throwable) {
                XposedBridge.log("[EPS] TV volume set failed: ${t.javaClass.simpleName} ${t.message}")
            }
        }
        return sent
    }

    private fun persistTvVolume(percent: Int) {
        try {
            val ctx = appContext() ?: return
            Settings.Global.putInt(ctx.contentResolver, GLOBAL_TV_VOLUME, percent)
        } catch (_: Throwable) {
        }
    }

    /** 投屏刚建立时把电视音量拉到记住的值（默认 10%，绝不超过 40%）。 */
    private fun pushStoredTvVolume(reason: String) {
        val ctx = appContext() ?: return
        val stored = try {
            Settings.Global.getInt(ctx.contentResolver, GLOBAL_TV_VOLUME, TV_VOLUME_DEFAULT)
        } catch (t: Throwable) {
            TV_VOLUME_DEFAULT
        }
        val target = stored.coerceIn(0, TV_VOLUME_MAX)
        val sent = sendTvVolume(target)
        if (sent > 0) {
            lastSentTvPercent = target
            lastPhoneToTvAt = SystemClock.uptimeMillis()
            XposedBridge.log("[EPS] $reason -> TV volume $target% ($sent device)")
        } else {
            XposedBridge.log("[EPS] $reason -> TV volume push skipped (no session)")
        }
    }

    /**
     * MiuiRecorder 是 MiLink 自己的包装层，MicRecorder$1 最终一定会走到这里：
     *   createAudioRecord(III[I)  →  MiuiAudioPlaybackRecorder.createRecorder
     *   updateUid([I, AudioRecord) → MiuiAudioPlaybackRecorder.updateUid
     * 直接在这两个入口替换 UID 数组，绕开 MicRecorder$1 可能未被 hook 到的问题。
     */
    private fun hookMiuiRecorderWrapper(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.mirror.MiuiRecorder",
                lpparam.classLoader,
                "createAudioRecord",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                IntArray::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        val ctx = appContext() ?: return
                        val all = audioUids(ctx)
                        param.args[3] = all
                        XposedBridge.log("[EPS] MiuiRecorder.createAudioRecord UIDs -> ${all.size}")
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MiuiRecorder.createAudioRecord")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook MiuiRecorder.createAudioRecord failed: ${t.javaClass.simpleName} ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.mirror.MiuiRecorder",
                lpparam.classLoader,
                "updateUid",
                IntArray::class.java,
                AudioRecord::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        val ctx = appContext() ?: return
                        val all = audioUids(ctx)
                        param.args[0] = all
                        XposedBridge.log("[EPS] MiuiRecorder.updateUid UIDs -> ${all.size}")
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MiuiRecorder.updateUid")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook MiuiRecorder.updateUid failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /**
     * MiPlayAudioService 的 CaptureCallBack 实现是 MicRecorder$1。
     * startCapture 的第一个参数就是要捕获的 UID 数组；替换成全部 App 的 UID，
     * 同时同步 MicRecorder.mUidList，保证 prepare() 阶段也用全量列表。
     */
    private fun hookMicRecorder(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                "com.xiaomi.miplay.mylibrary.mirror.MicRecorder\$1",
                lpparam.classLoader,
                "startCapture",
                IntArray::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        val ctx = appContext() ?: return
                        val all = audioUids(ctx)
                        param.args[0] = all
                        try {
                            val mic = XposedHelpers.getObjectField(param.thisObject, "this\$0")
                            XposedHelpers.setObjectField(mic, "mUidList", all)
                        } catch (_: Throwable) {
                        }
                        XposedBridge.log("[EPS] MicRecorder capture UIDs -> ${all.size}")
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (audioCastAllEnabled()) {
                            tvAudioActive = true
                            XposedBridge.log("[EPS] TV audio capture active")
                        }
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MicRecorder$1.startCapture")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook MicRecorder failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /**
     * 真正的 AudioMix 是在 miui-framework.jar 的 MiuiAudioPlaybackRecorder 里建的。
     * 同时 hook createRecorder 和 updateUid，覆盖首次建流和后续换 UID 两条路径；
     * 用 ThreadLocal 标记这两段调用，让 addRule 跳过 USAGE_MEDIA 过滤。
     */
    private fun hookMiuiRecorder(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                "miui.media.MiuiAudioPlaybackRecorder",
                lpparam.classLoader,
                "createRecorder",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                IntArray::class.java,
                Int::class.javaPrimitiveType!!,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        XposedBridge.log("[EPS] MiuiAudioPlaybackRecorder.createRecorder entered")
                        val ctx = appContext() ?: return
                        val all = audioUids(ctx)
                        param.args[3] = all
                        audioRuleFlag.set(true)
                        XposedBridge.log("[EPS] createRecorder UIDs -> ${all.size}")
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        audioRuleFlag.remove()
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MiuiAudioPlaybackRecorder.createRecorder")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook createRecorder failed: ${t.javaClass.simpleName} ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                "miui.media.MiuiAudioPlaybackRecorder",
                lpparam.classLoader,
                "updateUid",
                IntArray::class.java,
                AudioRecord::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        XposedBridge.log("[EPS] MiuiAudioPlaybackRecorder.updateUid entered")
                        val ctx = appContext() ?: return
                        val all = audioUids(ctx)
                        param.args[0] = all
                        audioRuleFlag.set(true)
                        XposedBridge.log("[EPS] updateUid UIDs -> ${all.size}")
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        audioRuleFlag.remove()
                    }
                }
            )
            XposedBridge.log("[EPS] hooked MiuiAudioPlaybackRecorder.updateUid")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook updateUid failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    /**
     * updateUid/createRecorder 内部会先 addRule(USAGE_MEDIA) 再 addMixRule(UID)。
     * 跳过 usage 规则后只剩 UID 规则，AudioMix 就会按 UID 捕获所有 usage 的声音
     * （游戏、抖音、提示音都在内），不再只限媒体音乐。
     */
    private fun hookAudioMixingRule(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                "android.media.audiopolicy.AudioMixingRule\$Builder",
                lpparam.classLoader,
                "addRule",
                AudioAttributes::class.java,
                Int::class.javaPrimitiveType!!,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        if (audioRuleFlag.get() != true) return
                        if (addingExtraUsage.get() == true) return
                        val rule = param.args.getOrNull(1) as? Int ?: return
                        if (rule == RULE_MATCH_ATTRIBUTE_USAGE) {
                            if (!globalFlag(GLOBAL_AUDIO_KEEP_USAGE)) {
                                // 直接返回 builder 本身，等于这条 usage 规则没加上
                                param.result = param.thisObject
                                XposedBridge.log("[EPS] skipped USAGE_MEDIA rule for all-audio capture")
                                return
                            }
                            XposedBridge.log("[EPS] kept USAGE_MEDIA rule (keep_usage=1)")
                            if (!globalFlag(GLOBAL_AUDIO_EXTRA_USAGE)) return
                            // 追加 GAME / UNKNOWN，覆盖游戏和抖音等非纯 MEDIA 用法。
                            addingExtraUsage.set(true)
                            try {
                                val builder = param.thisObject
                                for (usage in EXTRA_USAGES) {
                                    val attrs = AudioAttributes.Builder().setUsage(usage).build()
                                    XposedHelpers.callMethod(
                                        builder,
                                        "addRule",
                                        attrs,
                                        RULE_MATCH_ATTRIBUTE_USAGE
                                    )
                                }
                                XposedBridge.log("[EPS] added extra usages GAME/UNKNOWN")
                            } catch (t: Throwable) {
                                XposedBridge.log("[EPS] add extra usages failed: ${t.javaClass.simpleName} ${t.message}")
                            } finally {
                                addingExtraUsage.remove()
                            }
                        } else if (rule == RULE_MATCH_UID && globalFlag(GLOBAL_AUDIO_SKIP_UID)) {
                            // 只要 usage 规则，完全不要 UID 规则
                            param.result = param.thisObject
                            XposedBridge.log("[EPS] skipped UID rule (uid rule disabled)")
                        }
                    }
                }
            )
            XposedBridge.log("[EPS] hooked AudioMixingRule.Builder.addRule")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook AudioMixingRule failed: ${t.javaClass.simpleName} ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                "android.media.audiopolicy.AudioMixingRule\$Builder",
                lpparam.classLoader,
                "addMixRule",
                Int::class.javaPrimitiveType!!,
                Any::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!audioCastAllEnabled()) return
                        if (audioRuleFlag.get() != true) return
                        val rule = param.args.getOrNull(0) as? Int ?: return
                        if (rule == RULE_MATCH_UID && globalFlag(GLOBAL_AUDIO_SKIP_UID)) {
                            param.result = param.thisObject
                            XposedBridge.log("[EPS] skipped addMixRule UID rule")
                        }
                    }
                }
            )
            XposedBridge.log("[EPS] hooked AudioMixingRule.Builder.addMixRule")
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] hook addMixRule failed: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    // ------------------------------------------------------------------
    // 开关与工具
    // ------------------------------------------------------------------

    private fun flightKeepEnabled(): Boolean =
        globalFlag(GLOBAL_FLIGHT)

    private fun audioCastAllEnabled(): Boolean =
        globalFlag(GLOBAL_AUDIO)

    /** 游戏起来时重连投送，默认开启；settings 里显式写 0 才回退成旧的重开采集。 */
    private fun gameRebridgeEnabled(): Boolean {
        val ctx = appContext() ?: return true
        return try {
            Settings.Global.getInt(ctx.contentResolver, GLOBAL_GAME_REBRIDGE, 1) != 0
        } catch (t: Throwable) {
            true
        }
    }

    /**
     * 调试用：eps_audio_uids 非空时只使用其中逗号分隔的 UID，
     * 便于验证 AudioMix 能接受的 UID 规则数量；为空则用全量列表。
     */
    private fun audioUids(ctx: Context): IntArray {
        return try {
            val csv = Settings.Global.getString(ctx.contentResolver, GLOBAL_AUDIO_UIDS)?.trim()
            if (!csv.isNullOrEmpty()) {
                val parsed = csv.split(',').mapNotNull { it.trim().toIntOrNull() }.distinct().toIntArray()
                if (parsed.isNotEmpty()) {
                    XposedBridge.log("[EPS] test UIDs -> ${parsed.size} (${parsed.joinToString(",")})")
                    return parsed
                }
            }
            AllUids.get(ctx)
        } catch (t: Throwable) {
            AllUids.get(ctx)
        }
    }

    private fun globalFlag(key: String): Boolean {
        val ctx = appContext() ?: return false
        return try {
            Settings.Global.getInt(ctx.contentResolver, key, 0) == 1
        } catch (t: Throwable) {
            false
        }
    }

    private fun appContext(): Context? {
        cachedContext?.let { return it }
        try {
            val app = AndroidAppHelper.currentApplication()
            if (app != null) {
                cachedContext = app
                return app
            }
        } catch (_: Throwable) {
        }
        return try {
            val atClass = Class.forName("android.app.ActivityThread")
            val at = XposedHelpers.callStaticMethod(atClass, "currentActivityThread")
            val ctx = XposedHelpers.callMethod(at, "getSystemContext") as? Context
            if (ctx != null) cachedContext = ctx
            ctx
        } catch (t: Throwable) {
            XposedBridge.log("[EPS] context unavailable: ${t.javaClass.simpleName}")
            null
        }
    }

    /**
     * 一次性收集所有已安装 App 的 UID，外加系统服务 UID。
     * 60 秒缓存：捕获启动不频繁，但没必要每次重新枚举包。
     */
    private object AllUids {
        @Volatile
        private var cache: IntArray? = null

        @Volatile
        private var cacheAt: Long = 0L

        fun get(ctx: Context): IntArray {
            val now = SystemClock.uptimeMillis()
            cache?.let { if (now - cacheAt < 60_000L) return it }

            val set = LinkedHashSet<Int>()
            try {
                ctx.packageManager.getInstalledPackages(0).forEach { pkg ->
                    set.add(pkg.applicationInfo.uid)
                }
            } catch (t: Throwable) {
                XposedBridge.log("[EPS] list packages failed: ${t.javaClass.simpleName}")
            }
            // Android 11+ 的包可见性可能把 getInstalledPackages 过滤成很少几个包。
            // MiLink 带 REAL_GET_TASKS，补上所有正在运行的进程 UID，保证游戏/抖音在播放时被捕获。
            var runningCount = 0
            try {
                val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                am.runningAppProcesses?.forEach { info ->
                    set.add(info.uid)
                    runningCount++
                }
            } catch (t: Throwable) {
                XposedBridge.log("[EPS] list running processes failed: ${t.javaClass.simpleName}")
            }
            // 系统服务/底层进程：系统 UI、蓝牙、媒体、audioserver、shell 等
            set.add(0)
            for (uid in 1000..1047) set.add(uid)
            set.add(2000)

            val arr = set.toIntArray()
            XposedBridge.log("[EPS] AllUids packages+system=${arr.size} running=$runningCount")
            cache = arr
            cacheAt = now
            return arr
        }
    }

    private companion object {
        private const val GLOBAL_FLIGHT = "eps_flight_keep_radios"
        private const val GLOBAL_AUDIO = "eps_audio_cast_all"
        private const val GLOBAL_AUDIO_KEEP_USAGE = "eps_audio_keep_usage"
        private const val GLOBAL_AUDIO_UIDS = "eps_audio_uids"
        private const val GLOBAL_AUDIO_SKIP_UID = "eps_audio_skip_uid"
        private const val GLOBAL_AUDIO_EXTRA_USAGE = "eps_audio_extra_usage"
        private const val GLOBAL_TV_VOLUME = "eps_tv_volume"
        private const val GLOBAL_AUDIO_KICK = "eps_audio_kick"
        private const val GLOBAL_AUDIO_REPAIR = "eps_audio_repair"
        private const val GLOBAL_CAST_REBRIDGE = "eps_cast_rebridge"
        private const val GLOBAL_GAME_REBRIDGE = "eps_game_rebridge"

        /** 电视音量硬上限：用户要求任何情况下都不能超过 40%。 */
        private const val TV_VOLUME_MAX = 40

        /** 投屏建立时默认拉到 10% 左右，安静不吵邻居。 */
        private const val TV_VOLUME_DEFAULT = 10

        /** 需要跟着电视走的 usage：媒体 / 游戏 / 未知（抖音、光遇、提示音） */
        private val WATCH_USAGES = intArrayOf(1, 14, 0)

        /** 最近一次「电视 → 手机」同步的时刻，用来防止音量回环。 */
        @Volatile
        private var lastTvToPhoneAt = 0L

        /** 最近一次「手机 → 电视」下发的时刻与值，用来去重。 */
        @Volatile
        private var lastPhoneToTvAt = 0L

        @Volatile
        private var lastSentTvPercent = -1

        /** MiPlayAudioService 实例（在 startCapture 里记下来，给音量下发用）。 */
        @Volatile
        private var serviceRef: Any? = null

        /** WifiController.CMD_AIRPLANE_TOGGLED */
        private const val CMD_AIRPLANE_TOGGLED = 0x26009

        /** AudioMixingRule.RULE_MATCH_ATTRIBUTE_USAGE */
        private const val RULE_MATCH_ATTRIBUTE_USAGE = 1
        /** AudioMixingRule.RULE_MATCH_UID */
        private const val RULE_MATCH_UID = 4

        /** AudioAttributes.USAGE_GAME / USAGE_UNKNOWN */
        private val EXTRA_USAGES = intArrayOf(14, 0)

        @Volatile
        private var cachedContext: Context? = null

        /** MiLink 当前是否正在向电视送音频；只有 true 时音量键才同步电视音量。 */
        @Volatile
        private var tvAudioActive = false

        /** MiLink 静音窗口结束时刻：窗口内的音量事件不是用户按的，不镜像到电视。 */
        @Volatile
        private var muteGuardUntil = 0L

        /** 当前正在出声的游戏 UID 集合（看门狗每轮刷新）。 */
        @Volatile
        private var gameUidsNow: Set<Int> = emptySet()

        /** 已经处理过的游戏 UID，避免同一局游戏反复重挂。 */
        private val seenGameUids = LinkedHashSet<Int>()

        /** 上一次因为游戏起来而重挂采集的时刻。 */
        @Volatile
        private var lastGameRepairAt = 0L

        /** MIUI 新投送栈 com.miui.miplay.audio.service.MiPlayAudioService 实例。 */
        @Volatile
        private var audioSvcRef: Any? = null

        /** 采集里最近一次读到数据的时刻（哪怕全是静音）。 */
        @Volatile
        private var lastPcmReadAt = 0L

        /** 采集里最近一次算出来的 RMS，便于现场看电平。 */
        @Volatile
        private var lastPcmRms = 0.0

        /** 最近一次听到「有信号」的时刻；连续 6 秒没有就认为投送哑了。 */
        @Volatile
        private var lastPcmHealthyAt = 0L

        /** 低电平持续段起点：用来判断「游戏在出声、但混音是哑的」。 */
        @Volatile
        private var lastPcmQuietSince = 0L

        /** PCM 电平心跳日志的节流时间。 */
        @Volatile
        private var lastPcmLogAt = 0L

        /** 最近一次看到游戏在前台的时刻。 */
        @Volatile
        private var lastGameSeenAt = 0L

        /** 游戏状态诊断日志的节流时间。 */
        @Volatile
        private var lastGameDiagAt = 0L

        /** 这一局已经重建过几次，兜住反复拆会话。 */
        @Volatile
        private var gameRebridgeAttempts = 0

        /**
         * 采集电平判据（16-bit PCM RMS）。
         *
         * 实测标定（2026-12-11 真机，48 kHz 立体声）：
         *   - 数字静音 / 会话断掉：0 ~ 40
         *   - 光遇正常出声（遇境、夜景等安静场景）：200 ~ 900
         *   - 音乐或热闹场景：3000 ~ 11000
         * 所以这里不追「多大声」，只判断「还有没有任何信号」：
         * 连续 6 秒低于 80 才认为这条投送哑了，避免把安静场景误判成故障。
         */
        private const val PCM_HEALTHY_RMS = 80.0
        private const val PCM_QUIET_RMS = 600.0

        /** AudioAttributes.USAGE_GAME */
        private const val USAGE_GAME = 14

        private val audioRuleFlag = ThreadLocal<Boolean>()
        private val addingExtraUsage = ThreadLocal<Boolean>()
    }
}
