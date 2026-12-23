package com.example.extremepowersaver

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/**
 * 命令设置页：只在用户主动进入时使用（长按图标 → 设置）。
 */
class SettingsActivity : AppCompatActivity() {

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var editCommand: EditText
    private lateinit var tvResult: TextView
    private lateinit var cbToast: CheckBox
    private lateinit var cbAutoExit: CheckBox
    private lateinit var cbIdle: CheckBox
    private lateinit var cbReset: CheckBox
    private lateinit var cbResetSilent: CheckBox
    private lateinit var cbNfcBlock: CheckBox
    private lateinit var cbFlightKeep: CheckBox
    private lateinit var cbAudioAll: CheckBox
    private lateinit var cbTrafficGuard: CheckBox
    private lateinit var tvWatchStatus: TextView
    private lateinit var tvFlightStatus: TextView
    private lateinit var tvAudioStatus: TextView
    private lateinit var tvTrafficStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        editCommand = findViewById(R.id.editCommand)
        tvResult = findViewById(R.id.tvResult)
        cbToast = findViewById(R.id.cbToast)
        cbAutoExit = findViewById(R.id.cbAutoExit)
        cbIdle = findViewById(R.id.cbIdle)
        cbReset = findViewById(R.id.cbReset)
        cbResetSilent = findViewById(R.id.cbResetSilent)
        cbNfcBlock = findViewById(R.id.cbNfcBlock)
        cbFlightKeep = findViewById(R.id.cbFlightKeep)
        cbAudioAll = findViewById(R.id.cbAudioAll)
        cbTrafficGuard = findViewById(R.id.cbTrafficGuard)
        tvWatchStatus = findViewById(R.id.tvWatchStatus)
        tvFlightStatus = findViewById(R.id.tvFlightStatus)
        tvAudioStatus = findViewById(R.id.tvAudioStatus)
        tvTrafficStatus = findViewById(R.id.tvTrafficStatus)

        editCommand.setText(Prefs.command(this))
        cbToast.isChecked = Prefs.showToast(this)

        // 先设初始状态再挂监听，避免恢复状态时误触发安装
        cbAutoExit.isChecked = Prefs.autoExitOnCharge(this)
        cbIdle.isChecked = Prefs.idleScreenOff(this)
        cbReset.isChecked = Prefs.resetHomeOnScreenOff(this)
        cbResetSilent.isChecked = Prefs.resetSilent(this)
        cbNfcBlock.isChecked = Prefs.nfcBlockPopup(this)
        cbFlightKeep.isChecked = Prefs.flightKeepRadios(this)
        cbAudioAll.isChecked = Prefs.audioCastAllApps(this)
        cbTrafficGuard.isChecked = Prefs.trafficGuard(this)
        cbResetSilent.isEnabled = cbReset.isChecked
        cbAutoExit.setOnCheckedChangeListener { _, checked ->
            Prefs.setAutoExitOnCharge(this, checked)
            applyWatch()
        }
        cbIdle.setOnCheckedChangeListener { _, checked ->
            Prefs.setIdleScreenOff(this, checked)
            applyWatch()
        }
        cbReset.setOnCheckedChangeListener { _, checked ->
            Prefs.setResetHomeOnScreenOff(this, checked)
            // 主开关关掉时，子选项没有意义，置灰但保留勾选状态
            cbResetSilent.isEnabled = checked
            applyWatch()
        }
        cbResetSilent.setOnCheckedChangeListener { _, checked ->
            Prefs.setResetSilent(this, checked)
            applyWatch()
        }
        cbNfcBlock.setOnCheckedChangeListener { _, checked ->
            Prefs.setNfcBlockPopup(this, checked)
            applyWatch()
        }
        cbFlightKeep.setOnCheckedChangeListener { _, checked ->
            Prefs.setFlightKeepRadios(this, checked)
            // 脚本兜底和 Vector 全局开关都要同步
            applyWatch()
            applyFeatureSettings()
        }
        cbAudioAll.setOnCheckedChangeListener { _, checked ->
            Prefs.setAudioCastAllApps(this, checked)
            // 音频功能不依赖守护脚本；切换后重启 MiLink 让捕获规则立即重建
            applyFeatureSettings(restartAudio = true)
        }
        cbTrafficGuard.setOnCheckedChangeListener { _, checked ->
            Prefs.setTrafficGuard(this, checked)
            // 流量守护跑在 root 守护脚本里，切换后重写 cfg 并重启守护进程
            applyWatch()
        }
        refreshWatchStatus()
        refreshFeatureStatus()

        // 打开设置页也做一次自愈。
        // 主界面打开就切超级省电，很多人根本不会进去；如果只在主界面升级脚本，
        // 「APK 更新了但行为还是老样子」就会一直挂着。这里顺手把版本补齐。
        executor.execute {
            ChargeWatch.ensureInstalled(this)
            EpsFeatures.syncGlobals(this)
            EpsFeatures.ensureModule()
            main.post {
                refreshWatchStatus()
                refreshFeatureStatus()
            }
        }

        findViewById<Button>(R.id.btnPresetEnter).setOnClickListener {
            editCommand.setText(Prefs.DEFAULT_ENTER)
        }
        findViewById<Button>(R.id.btnPresetExit).setOnClickListener {
            editCommand.setText(Prefs.DEFAULT_EXIT)
        }
        findViewById<Button>(R.id.btnSave).setOnClickListener {
            save()
        }
        findViewById<Button>(R.id.btnTest).setOnClickListener {
            test()
        }
    }

    /** 用于抑制「程序回滚勾选状态」时再次触发监听 */
    private var updatingUi = false

    /**
     * 三个守护开关共用同一个脚本，所以统一走一次 sync：
     * 只要还有任意一个开着就安装/重启，全关才移除脚本。
     */
    private fun applyWatch() {
        if (updatingUi) return
        cbAutoExit.isEnabled = false
        cbIdle.isEnabled = false
        cbReset.isEnabled = false
        cbResetSilent.isEnabled = false
        cbNfcBlock.isEnabled = false
        cbFlightKeep.isEnabled = false
        cbTrafficGuard.isEnabled = false
        tvWatchStatus.text = "正在应用设置…"

        executor.execute {
            val (ok, msg) = ChargeWatch.sync(this)
            main.post {
                cbAutoExit.isEnabled = true
                cbIdle.isEnabled = true
                cbReset.isEnabled = true
                cbResetSilent.isEnabled = cbReset.isChecked
                cbNfcBlock.isEnabled = true
                cbFlightKeep.isEnabled = true
                cbTrafficGuard.isEnabled = true
                if (!ok) Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                refreshWatchStatus()
            }
        }
    }

    private fun refreshWatchStatus() {
        tvWatchStatus.text = "状态：查询中…"
        executor.execute {
            val st = ChargeWatch.status()
            val tail = if (st.running) ChargeWatch.recentLog(3) else null
            main.post {
                tvWatchStatus.text = buildString {
                    append("状态：")
                    append(
                        when {
                            st.running ->
                                "✅ 守护进程运行中（pid ${st.pid}，脚本 v${st.version ?: "?"}）"
                            st.installed && st.outdated ->
                                "⚠️ 脚本 v${st.version ?: "?"} → v${ChargeWatch.SCRIPT_VERSION}，重新打开 App 即自动升级"
                            st.installed ->
                                "⚠️ 脚本已安装但进程未运行（重新打开 App 会自动拉起）"
                            else ->
                                "未安装（打开 App 时会自动安装；需先在 Magisk 中授权）"
                        }
                    )
                    if (tail != null) append("\n最近日志：\n").append(tail)
                }
            }
        }
    }

    /**
     * 应用两个系统级功能：写 Settings.Global、确保 Vector 模块和作用域。
     * restartAudio=true 时额外重启小米妙享，让新的音频捕获规则立即重建。
     */
    private fun applyFeatureSettings(restartAudio: Boolean = false) {
        tvFlightStatus.text = "状态：正在应用…"
        tvAudioStatus.text = "状态：正在应用…"
        executor.execute {
            val globalsOk = EpsFeatures.syncGlobals(this)
            val (moduleOk, moduleMsg) = EpsFeatures.ensureModule()
            val restarted = if (restartAudio) EpsFeatures.restartMiLink() else false
            main.post {
                if (!globalsOk) {
                    Toast.makeText(this, "全局开关写入失败，请确认 Magisk 已授权 root", Toast.LENGTH_LONG).show()
                } else if (!moduleOk) {
                    Toast.makeText(this, moduleMsg, Toast.LENGTH_LONG).show()
                } else if (moduleMsg.contains("重启")) {
                    Toast.makeText(this, moduleMsg, Toast.LENGTH_LONG).show()
                }
                if (restartAudio) {
                    Toast.makeText(
                        this,
                        if (restarted) "已重启小米妙享；请在状态栏媒体卡重新选择电视" else "小米妙享重启失败，请稍后重试",
                        Toast.LENGTH_LONG
                    ).show()
                }
                refreshFeatureStatus()
            }
        }
    }

    private fun refreshFeatureStatus() {
        tvFlightStatus.text = "状态：查询中…"
        tvAudioStatus.text = "状态：查询中…"
        tvTrafficStatus.text = "状态：查询中…"
        executor.execute {
            val flight = EpsFeatures.readFlightState(this)
            val module = EpsFeatures.moduleState()
            val audioOn = Prefs.audioCastAllApps(this)
            val trafficOn = Prefs.trafficGuard(this)
            val trafficRaw = ChargeWatch.trafficSummary()
            main.post {
                tvFlightStatus.text = buildString {
                    append("状态：飞行模式")
                    append(if (flight.airplane) "开" else "关")
                    append(" / WiFi ")
                    append(if (flight.wifi) "开" else "关")
                    append(" / 蓝牙 ")
                    append(if (flight.bluetooth) "开" else "关")
                    append("\nVector：")
                    append(
                        when {
                            module.ready -> "已启用，system + MiLink 作用域完整"
                            module.recognized && module.enabled -> "已启用，作用域待补全"
                            module.recognized -> "已识别但未启用"
                            else -> "未识别（新装后需在 Vector 中启用，或重启一次）"
                        }
                    )
                }
                tvAudioStatus.text = buildString {
                    append("状态：")
                    append(if (audioOn) "全量音频" else "仅媒体音乐（系统默认）")
                    append("\nVector：")
                    append(
                        when {
                            module.ready -> "已启用"
                            module.recognized && module.enabled -> "已启用，MiLink 作用域待补全"
                            else -> "未就绪"
                        }
                    )
                    if (audioOn) {
                        append("\n音量键：手机音量条 = 电视音量")
                    }
                    append("\n在状态栏媒体卡选择「电视」后生效")
                }
                tvTrafficStatus.text = buildString {
                    if (!trafficOn) {
                        append("状态：已关闭")
                    } else {
                        append("状态：已开启")
                        val kv = HashMap<String, String>()
                        var lastLog = ""
                        trafficRaw.lineSequence().forEach { raw ->
                            val line = raw.trim()
                            val logAt = line.indexOf("traffic:")
                            if (logAt >= 0) {
                                lastLog = line.substring(logAt)
                            } else if (line.contains("=")) {
                                val i = line.indexOf('=')
                                kv[line.substring(0, i)] = line.substring(i + 1)
                            }
                        }
                        val used = kv["used"]?.toLongOrNull() ?: 0L
                        val round = kv["round"]?.toIntOrNull() ?: 0
                        val deadline = kv["deadline"]?.toLongOrNull() ?: 0L
                        append("\n本次移动数据：")
                        append(String.format("%.2f", used / 1048576.0))
                        append(" MB / 20 MB · 轮次 ")
                        append(round)
                        append("/2")
                        if (deadline > 0) append(" · 第一轮 120 秒倒计时中")
                        if (lastLog.isNotEmpty()) append("\n最近：").append(lastLog.removePrefix("traffic:").trim())
                    }
                }
            }
        }
    }

    private fun save() {
        val cmd = editCommand.text.toString().trim()
        if (cmd.isEmpty()) {
            Toast.makeText(this, "命令不能为空", Toast.LENGTH_SHORT).show()
            return
        }
        Prefs.setCommand(this, cmd)
        Prefs.setShowToast(this, cbToast.isChecked)
        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
    }

    private fun test() {
        val cmd = editCommand.text.toString().trim()
        if (cmd.isEmpty()) return
        tvResult.visibility = View.VISIBLE
        tvResult.text = "执行中…"
        executor.execute {
            val root = RootShell.isRootGranted()
            if (!root) {
                main.post { tvResult.text = "❌ 未获得 root 权限，请在 Magisk 中授权" }
                return@execute
            }
            val r = RootShell.run(cmd)
            main.post {
                tvResult.text = buildString {
                    append("exit = ${r.exitCode}\n")
                    append("成功 = ${r.ok}\n\n")
                    append(r.output.take(800))
                }
            }
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
