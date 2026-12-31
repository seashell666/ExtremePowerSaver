# 超级省电 APK（ExtremePowerSaver）

小米 / 红米 / POCO 上把「超级省电」变成**点一下就好**的小工具，顺带把充电、息屏、投屏音频这几件天天要动手的事自动化掉。

打开即执行，不用点按钮；全部动作走 root 调用 MIUI 自己的接口，效果和手动点完全一致。
真机验证环境：小米 11（M2011K2C）/ Android 13 / MIUI 14（V14.0.10.0.TKBCNXM）/ Magisk。

> **下载**：最新版 **v1.19**
> [Release 说明](https://github.com/seashell666/ExtremePowerSaver/releases/tag/v1.19) ·
> [ExtremePowerSaver-v1.19.apk](https://github.com/seashell666/ExtremePowerSaver/releases/download/v1.19/ExtremePowerSaver-v1.19.apk)
> （debug 签名，覆盖安装可直接升级）

<p>
  <img src="docs/home.png" width="230" alt="打开即进入超级省电">
  <img src="docs/settings.png" width="230" alt="命令设置页">
  <img src="docs/settings2.png" width="270" alt="设置页全貌">
</p>

---

## 它能做什么

| 功能 | 一句话说明 | 细节 |
|---|---|---|
| **一键超级省电** | 点图标直接切到 MIUI 原生超级省电桌面，无弹窗 | [第二章](#二真正的调用方式本-apk-用的就是它) |
| **插电自动退出** | 进省电后接上电源，1~8 秒内自动退出；靠 root 守护脚本，App 被冻结也有效 | 附录 B · 第四章 |
| **满 77% 退出** | 充电中还停在省电里，电量过 77% 自动退出（前台是桌面时顺带息屏） | 附录 B · 4.8 |
| **闲置息屏** | 447 秒没有真实触屏 → 回默认主页并息屏；省电模式下不生效 | 附录 B · 第五章 |
| **息屏归位主屏** | 在桌面非首页息屏，7 秒后静默翻回主屏，全程屏幕不亮 | 附录 B · 第六章 |
| **投屏音频全量接管** | 音乐/抖音/游戏/提示音全部从电视出，音量键直接控电视，硬上限 40% | 附录 A |
| **流量守护** | 没有可用 WiFi 自动开飞行模式；手动放行第一次给 120 秒、第二次不再限制；移动数据每次手动打开后满 20 MB 立刻关 | 本章下方 · v1.15 |
| **屏蔽 NFC 刷卡弹窗** | 刷门禁不再弹整页「请靠近读卡器」，卡模拟本身不受影响 | 附录 B · 第八章 |
| **卸载即自毁** | 卸掉 APK，守护脚本不会偷偷留在 `service.d` 里 | 附录 B · 第七章 |

### 流量守护（v1.15）

出门没 WiFi、又忘了关移动数据时，防止后台偷偷跑流量。规则按优先级从低到高：

1. **没网自动飞行**：没有「有互联网的 WiFi」（没连上，或连上了但系统没验证通过）持续 5 秒，自动打开飞行模式。只断 SIM，不关 WiFi 和蓝牙；即使移动数据原本就是关的，也会开。
2. **第一轮 120 秒**：你手动关掉飞行模式，并让移动数据真正连上网后，从那一刻起算 120 秒；到点仍没有可用 WiFi，会自动再开一次飞行模式。只关飞行模式、没开移动数据不计时。
3. **第二轮放行**：再次手动关飞行模式并让移动数据连上网后，本轮不再自动开飞行模式。
4. **清零**：只有连上「有互联网的 WiFi」才把两轮计数清零。清零时不会自动关飞行模式，也不会帮你恢复 SIM 信号。
5. **20 MB 硬上限（最高优先级）**：每次手动打开移动数据后从 0 累计（蜂窝收 + 发），满 20 MB **立刻**关闭移动数据；你手动重开就重新从 0 累计，再满 20 MB 再关。任何一轮都受它管；如果 120 秒窗口内先被 20 MB 关掉数据，到 120 秒仍无可用 WiFi 照样开飞行模式。

设置页「流量守护」卡片可以单独开关，并显示本次已用流量与当前轮次。

## 环境要求

| 项 | 要求 |
|---|---|
| 机型 | 小米 / 红米 / POCO —— 依赖 `com.miui.securitycenter` 的 `PowerSaverProvider` |
| 系统 | MIUI（实测 MIUI 14 / Android 13）；必须 **root**（Magisk / KernelSU / APatch） |
| 投屏音频 | 额外需要 **Vector / Xposed**（模块会注入 `com.milink.service`） |
| 构建 | JDK 17 + Android SDK 34（`compileSdk 34`） |

非小米系机型没有这个 provider，**装上也无法工作**。

## 快速开始

```bash
# MIUI 默认拦截 adb install，用 root 装（也可以手动传到手机点安装）
adb push ExtremePowerSaver-v1.14.apk /data/local/tmp/eps.apk
adb shell su -c "pm install -r -t /data/local/tmp/eps.apk"
```

1. 打开 App → **首次会弹 Magisk 授权，必须点「允许」**（建议选「永久」）。
2. 之后点图标就进超级省电；长按图标 → 「命令设置」可以改命令、切预设、开关那四个自动化。
3. 装完投屏音频模块后，务必执行一次 `adb shell su -c "am force-stop com.milink.service"`，
   让 MiLink 重新加载钩子（不重启就还是旧逻辑）。

## 它是怎么做到的（一页纸）

整个项目只有三块东西，互相不耦合：

1. **一个普通 APK**：点开就用 root 调 `content call` 调 MIUI 的 `PowerSaverProvider`，
   没有 Xposed 也能用（省电 / 充电 / 息屏 / NFC 都靠它和它装的脚本）。
2. **一个 root 守护脚本**（`assets/eps_charge_watch.sh`，装到 `/data/adb/service.d`）：
   轮询 sysfs 的电量与充电状态，负责插电退出、满 77% 退出、闲置息屏、息屏归位、NFC 屏蔽、流量守护、卸载自毁。
   放在 App 外面，所以超级省电冻结 App 也照样跑。
3. **一个 Vector/Xposed 模块入口**（`EpsHook.kt`，注入 `com.milink.service`）：
   把 MiLink 的投送从「只送媒体」改成「全部音频」，接管音量键，并在投送卡住时自动重建会话。

## 技术难点速览

真正花时间的是下面这些坑，结论列在这里，过程与证据都放在附录，方便别的项目直接抄：

- **`EXTREME_POWER_SAVE_MODE_OPEN` 是个没人监听的假键**，写进去系统毫无反应；能真正切换的只有 `PowerSaverProvider.call("changeSuperPowerMode")`。→ 附录 B 第一、二章
- **投送默认只带 `USAGE_MEDIA`**：游戏、提示音根本不在 `AudioMixingRule` 里，所以「只有音乐能过去」。→ 附录 A · A.2
- **暂停音乐后再进游戏，两边都没声**：卡点不在手机，而是电视端播放器停在「没有会话」；只有把整条 mirror 会话拆掉重开（`onSelectDevice(record, 4)`）才恢复。→ 附录 A · A.3
- **无媒体会话 10 分钟必断投屏**：`runDownTimer()` 到点就把整条投送释放掉，游戏没有 MediaSession，所以必中。→ 附录 A · A.4
- **建采集瞬间的静音抖动会把电视音量拉到 0**，听感是「突然两边都没声」。→ 附录 A · A.5
- **卸载自毁的判据不能看 `/data/data`，也不能只信 `pm list packages`**，两者都会骗人。→ 附录 B · 第七章
- **MIUI 的移动数据开关有三个键**：`mobile_data` / `mobile_data0` / `mobile_data1`。飞行模式开着时 `svc data enable` 只把后两个置 1、`mobile_data` 仍是 0，所以判断「移动数据是否开着」必须三个一起看；`svc data disable` 才能把三个都清 0。

## 已知局限

- **投屏只出声、不显示封面**：重连后电视拿不到 now-playing（游戏没有 MediaSession），画面会退回时钟屏保。电视端行为，手机侧补不出来。→ 附录 A · A.7
- **电视比手机晚 100~300 ms**：MiLink 采集/编码/局域网/解码的链路延迟，与家里 WiFi 无关，APK 层改不了。→ 附录 A · A.8
- **投屏偶发断流还没完全定性**：`runDownTimer` 那条已被拦死，另一条路径现场遇到过、长测没复现；v1.14 起用「电平掉 6 秒就自动重建」兜底，但还没有一次「断了又自己回来」的实证。→ 附录 A · A.4
- **电视音量步进不线性**：电视按 0~100 收，实际步进看固件，偶尔「按一下没变、再按一下跳 2%」。
- **卸载不一定能还原 NFC 组件**：正常路径脚本会自己还原；如果卸载前手动清过 `/data/local/tmp`，标记丢了就要手动 `pm enable`。

## 常见问题

- **点了没反应 / 提示没 root**：先在 Magisk 里确认「超级省电」是允许状态；再看 `adb logcat -s EPS:*`。
- **判断「插没插电」别用 `BatteryManager.isCharging()`**：这台机器插着 USB 时它返回 `false`。
  要用 `ACTION_BATTERY_CHANGED` 的 `EXTRA_PLUGGED != 0`，和内核 sysfs 同源。
- **卸载重装后开关失效**：新 APK 是新 UID，Magisk 旧授权失效，重新授权即可（日志里是 `Permission denied`）。
- **换 MIUI / HyperOS 版本后 `content call` 报错**：说明 provider 的 method 或 key 变了，要重新反编译确认。

## 代码结构

| 文件 | 作用 |
|---|---|
| `MainActivity.kt` | 打开即执行：检查 root → 执行命令 → 提示 → 退出；含「充电已过 77% 就不进入」守卫 |
| `RootShell.kt` | su 探测与 `su -c` 执行封装（多路径 + 超时 + 中断容错） |
| `ChargeWatch.kt` | 守护脚本的安装/启停/状态查询（写 service.d、拉起、校验 pid、脚本版本比对） |
| `SettingsActivity.kt` | 命令编辑、预设、立即测试、四个自动化开关与守护状态 |
| `Prefs.kt` | 命令与开关的本地存储 |
| `hook/EpsHook.kt` | Vector/Xposed 模块：注入 `com.milink.service`，全量音频 / 音量接管 / 会话重建 |
| `assets/eps_charge_watch.sh` | 守护脚本本体（开机自启 + 轮询 + 退出 + 息屏 + 归位 + NFC + 自毁） |

## 编译

需要 JDK 17 + Android SDK（platform 34），仓库自带 Gradle Wrapper 8.7。

```bash
# local.properties 里写你自己的 SDK 路径（已被 .gitignore 排除）
echo "sdk.dir=/path/to/Android/sdk" > local.properties

./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

> 从 GitHub 克隆后如果提示 `./gradlew: Permission denied`，先 `chmod +x gradlew`
> —— 通过网页或 API 上传的文件不携带可执行位。

## 更新日志

### v1.19（当前版本，`versionCode 20` / 脚本 v23）

- **界面回到纯红大底**：设置页底色统一 `#D81E06`，去掉渐变与径向高光；加载底色和 Splash 主题也改为同色纯红，状态栏与页面顶部无缝
- **纯红图标**：7 个功能图标与命令图标去掉磨砂 / 橙红渐变，统一为与大底一致的纯红
- **对称大红胶囊总控**：滑块胶囊约占玻璃管内宽一半、左右对称；左侧「一键关闭」全关，右侧「一键打开」全开；整条玻璃管任意位置可点切换，拖动仍可用
- **点功能行直达说明**：打开「说明与日志」直接跳到对应条目，取消平滑滚动与延时，首帧到位
- 真机冷启动 30fps 录屏逐帧检查无黑帧、顶部取色连续；总控点按、拖拽与说明直达均已实测

### v1.18（`versionCode 19` / 脚本 v23）

- **修设置页启动黑屏**：WebView 初始背景改为透明，透出窗口的加载底色，避免 WebView 原生渲染层在首帧前盖出不透明黑底（v1.17 会红 → 淡出 → 黑屏约 0.4 秒 → 再出界面）
- **加载底色与页面像素一致**：`bg_settings_loading` 改为按页面 `.app-bg` CSS 公式生成的 540×1200 位图（红底四段渐变 + 椭圆径向白色高光 + 底部暗化）；`html,body` 移动端底色也改成同一渐变，消除早期暗红闪一下
- 真机录屏逐帧验证：连续两次快捷方式启动均无纯黑帧、无暗红跳变，红底连续保持到内容入场；状态栏边界取色仍连续

### v1.17（`versionCode 18` / 脚本 v23）

- **修设置页顶部红色色差 / 硬接缝**：页面改为全屏绘制，红底渐变一直铺到状态栏下方，状态栏和导航栏透明并关闭系统对比度蒙层；页面内容仍按状态栏高度下移，位置不变
- **修加载瞬间整片大红跳色**：新增 `bg_settings_loading` 加载底色（红底渐变 + 与页面一致的顶部径向高光），设置页独立主题 `Theme.EPS.Settings` 使用它作为窗口背景与 WebView 初始背景，加载态 / 进入后三处底色统一
- 页面顶部自适应状态栏与手势条高度（CSS 变量注入）；键盘弹出时 WebView 底边自动抬到键盘上方，命令输入不被遮挡

### v1.16（`versionCode 17` / 脚本 v23）

- **设置页整体换新**（对齐界面原型 v9）：红底 + 清透暖白玻璃卡片，右上角「说明 · 日志」淡玻璃小胶囊（位于 EXTREME POWER SAVER 与 超级省电 之间）
- **「全部功能」总控改为 3D 凸面玻璃管滑块**：管内注满清水、无空气层，WebGL 三波段折射；红玛瑙胶囊珠左右拖动即可一键打开 / 一键关闭全部 7 项功能，右上角显示「n / 7 已开启」或「已全部关闭」
- **7 项功能改为开关行**：图标 + 徽标 + 一句话说明；点按任意功能行直达对应「功能说明」段落
- **「说明 · 日志」底部弹层**：功能说明 / 运行日志两个分页；日志只在打开时按需读取（守护脚本状态、Vector 状态、飞行与流量状态、最近守护日志、操作记录），关闭即停，不后台常驻
- **命令设置卡片改版**：进入 / 退出超级省电预设、多行命令输入、执行后弹出提示、立即测试（真实 root 执行并写入运行日志）、保存
- 设置页以 WebView 承载与原型同一份页面，开关、命令、测试、日志全部通过 JS 桥接回原有 `Prefs / ChargeWatch / EpsFeatures / RootShell`，功能行为不变

### v1.15（`versionCode 16` / 脚本 v23）

- **新增「流量守护」**（放在设置页「电视接管全部音频」之后，可单独开关）：
  - 无可用 WiFi 持续 5 秒 → 自动开飞行模式（只断 SIM，WiFi/蓝牙保留）
  - 手动关飞行模式 + 移动数据真正联网后，第一轮给 120 秒；到点仍无可用 WiFi 再次自动飞行
  - 第二轮再手动放行后本轮不再自动限制；只有连上有互联网的 WiFi 才清零两轮计数
  - 每次手动打开移动数据后从 0 累计，满 20 MB 立刻关闭移动数据（最高优先级，所有轮次生效）
- 守护脚本新增流量状态文件 `/data/local/tmp/eps_charge_watch.traffic.state`，同一次开机内守护重启会恢复轮次与已用字节；重启手机作废
- 设置页卡片显示当前轮次、本次移动数据用量和最近一条 `traffic:` 日志

### v1.14（`versionCode 15`）

- **修「暂停音乐后开游戏，电视和手机都没声」**：改成重建整条投送会话 ——
  `DeviceManager.onSelectDevice(record, 4)`：先选本地（拆 mirror）→ 1.2 秒 → 选电视（重建 mirror）
- **触发改成闭环**：hook 采集侧 `AudioRecord.read(ByteBuffer,int)` 算 PCM RMS，
  游戏在前台 + 连续 6 秒没有信号（RMS < 80）才重建；一局最多 3 次、间隔 25 秒，信号回来就收手
- 同一条判据顺带兜住「播一段时间断回手机、两边都没声」
- **更正上一版的错判**：之前测到的 −45 dB 是在游戏开场公告页（本来没声音）测的；
  进遇境后电平是 −25 ~ −35 dB，手机侧一直正常，卡住的是电视端播放器
- README 重构：技术细节全部挪进附录，新增可复用的「投屏音频攻关笔记」

### v1.13（`versionCode 14`）

- 修「电视音量被拉到 6~9%、两边一起没声」：静音守卫 + 电视回声抑制 + 建采集后刷新一次媒体音量
- 重开采集绕开编码器：只对 `mMic` 的 AudioRecord 做 stop → 220ms → start
  （`pause()/resume()` 会打崩 `com.milink.service:audio`，已弃用）
- 更正文档：v1.11 / v1.12 的「重挂」在真机上是空操作，bug ① 当时并没修好

### v1.12（`versionCode 13`）

- 投屏建立时把电视音量拉到记住的值（默认 10%，硬上限 40%）
- 音量键每按一下稳定动 1%，双向同步带防回环与去重

<details>
<summary>更早的版本（v1.11 及以前）</summary>

### v1.11（`versionCode 12`）

- 修 bug ②：hook `runDownTimer()`，跳过「无媒体会话 10 分钟」倒计时
- 修 bug ①：新增 `EPS-AudioWatchdog`（后来证明是空操作，见 v1.13 更正）
- 音量键接管扩到整场投屏；电视端音量回写手机媒体音量

### v1.10（`versionCode 11`）

- 投屏「全量音频」：把混音规则扩到全部 UID + MEDIA/GAME/UNKNOWN

### v1.9（`versionCode 10` / 脚本 v20）

- NFC 刷卡弹窗屏蔽、卸载自毁、脚本热升级

### v1.8（`versionCode 9` / 脚本 v17）

- 息屏归位改「静默翻页」，亮屏第一帧就是完整主屏

### v1.7（`versionCode 8` / 脚本 v16）

- 新增息屏归位主屏（让桌面 Activity 重建一次）

### v1.6（`versionCode 7` / 脚本 v15）

- 修 v1.5 的误判：判定被 `dumpsys` 的历史文本骗了

### v1.5（`versionCode 6` / 脚本 v14）

- 新增「充电中电量超过 77% → 退出超级省电」

### v1.4（`versionCode 5` / 脚本 v12）

- 闲置息屏改用 evdev 阻塞读，只认真实触屏

### v1.0 ~ v1.3（开发过程）

- 打通 `PowerSaverProvider` 调用；加充电自动退出守护；图标改为红底金闪电；新增闲置息屏

</details>

---

# 附录

前面是「怎么用」，从这里开始是「为什么这么做、踩过哪些坑」。
这一部分是给以后要改这个项目、或者要在别的 MIUI 设备上复用同一套思路的人看的，
可以按需跳读。

## 附录 A：投屏音频全量接管（可复用攻关笔记）

场景：小米手机投屏到小米电视（小米妙享 / MiLink），希望**手机所有声音**都从电视出，
音量键直接控电视，并且尽量不被 MIUI 的投送策略打断。
下面每一条都是真机实测结论，括号里写了它是「已验证有效」还是「已验证无效」，方便直接抄或直接避开。

### A.0 想直接抄作业：六个挂钩点

| 想达到的效果 | 挂哪里 | 关键点 |
|---|---|---|
| 全量音频（游戏/提示音也过去） | `AudioMixingRule.Builder.addRule / addMixRule`、`MiuiRecorder.createAudioRecord / updateUid` | UID 集合换成全部、usage 扩到 MEDIA / GAME / UNKNOWN |
| 音量键控电视 + 40% 上限 | 手机侧 `LocalVolumeChange`、电视侧 `volumeChange` | `CmdSessionControl.setVolume`；1.5 秒防回环 + 2.5 秒同值去重 + 建采集后 3 秒静音守卫 |
| 投送卡住自愈 | 反射取 `MiPlayAudioService.mDeviceManager` → `getAllDevice(false)` → `onSelectDevice(record, 4)` | 先选本地拆 mirror，1.2 秒后再选电视重建；`type=4` 不能省 |
| 别被「无会话 10 分钟」踢掉 | `MiPlayAudioService.runDownTimer` | 直接把方法拦掉 |
| 判断采集里有没有声 | `AudioRecord.read(ByteBuffer, int)` | 算 16-bit LE 的 RMS；`byte[]` 重载在这条链路上收不到 |
| 现场调试开关 | `Settings.Global` 自定义键 | 本项目的：`eps_cast_rebridge` / `eps_game_rebridge` / `eps_tv_volume` |

### 目标：全量音频 + 音量键接管 + 40% 上限（v1.10 起）

#### A.1 需求

- 投屏到小米电视（小米妙享 / MiLink）后，手机上的**所有**声音都要从电视出：
  音乐（MusicFree）、抖音、游戏（光遇）里的音乐和音效、系统提示音，
  而不是只有带 MediaSession 的播放器。
- 音量键直接控制**电视音量**，手机上那条音量条和电视是同一个值 ——
  不再「两个通道各调各的」。
- 电视音量**任何情况下不超过 40%**，常态 10% 左右（不吵邻居）。

#### A.2 为什么默认只有「媒体」会过去

MiLink 的 `MiuiAudioPlaybackRecorder.createRecorder()` 只给 `USAGE_MEDIA` 加了一条
`AudioMixingRule`，再加当时那一个播放器 UID 的 `addMixRule`。所以换一个 App
（尤其游戏，`USAGE_GAME`）就不在规则里；暂停再播、切歌，UID 集合也可能对不上。

v1.10 起在 `AudioMixingRule.Builder.addRule/addMixRule` 与
`MiuiRecorder.createAudioRecord/updateUid` 两处入口把 UID 数组换成「全部已安装 + 系统 UID」，
并把 usage 规则补到 MEDIA / GAME / UNKNOWN，这就是设置页里的「全量音频」。

#### A.3 投送卡住：暂停音乐后再进游戏，电视和手机都没声

**结论（v1.14，已真机验证）**：卡点在**电视那一端**，不在手机。

- 暂停音乐后，电视端播放器停在「没有会话」的状态；新的音频进来它不放，画面会退回时钟屏保。
- 用户手动切一次「手机 → 电视」之所以有效，是因为它把整条 mirror 会话拆掉重开了 ——
  反编译确认实际动作是 `DeviceManager.onSelectDevice(record, 4)` →
  `addOutputDevice` → `startMirror`（type=4 是关键参数；type=0 是本地音箱）。
- 所以修法不是「把声音重新混一遍」，而是**重建会话**：
  `onSelectDevice(local, 4)` → 等 1.2 秒 → `onSelectDevice(remote, 4)`。

**触发时机（这一条最容易做错）**：不能在「游戏一起来」就重建 ——
游戏冷启动会先停在更新公告页，那页本来就没有声音，这时候重建是白做。
v1.14 改成看采集电平，形成闭环：

1. hook 采集侧的 `AudioRecord.read(ByteBuffer, int)`（MicRecorder 走的就是这个重载，
   不是 `byte[]` 那个；只挂 byte[] 会一条都收不到），每块 PCM 算 RMS；
2. 电平标定（16-bit PCM）：数字静音 / 会话断掉 **0 ~ 40**；游戏正常出声 **200 ~ 900**；音乐 **3000+**；
3. 游戏（`USAGE_GAME`）在前台 + 采集在流动 + **连续 6 秒 RMS < 80** → 重建一次；
4. 一局最多 3 次、间隔 25 秒；信号一回来就收手，不再拆会话。

**实测**（2026-12-11，小米 11 / MIUI 14）：MusicFree 播放 → 暂停 → `force-stop` 光遇 →
冷启动 → 点右侧三角进遇境，日志出现 `game audio stuck (attempt 1) -> rebridge cast`，
随后电平 311 → 759 → 930、`healthyAgo=0`，电视出声（用户确认），全程没有手动切换。

**已验证无效的手段**（别再走一遍）：`AudioRecord.stop()/start()` 重开采集、
`MicRecorder.pause()/resume()`（会打崩 `com.milink.service:audio`，CodecException 0xfffffff3）、
`keyevent 164` 静音环、`audio_game_sound_mode_switch=off`、音量 ±1 刷新、
AudioPolicy 注销重建、`miui.media.MiuiAudioPlaybackRecorder.createRecorder/updateUid`
（ROM 里直接抛 `UnsupportedOperationException`）。这些全都只动采集侧，电视端会话状态没变。

<details>
<summary>历史：三次走错的判断（留档，免得后来人重走）</summary>

**bug ①：暂停音乐后开游戏，电视和手机都没声，手动切一次「手机 → 电视」才恢复。**

现场证据：游戏的 AAudio 音轨确实被路由进了 remote submix（`deviceId` 是混音设备），
但整条混音输出只有 −45 ~ −50 dB；手动切换一次输出后立刻恢复。

- v1.11：加 `EPS-AudioWatchdog` 守护线程，每 1.5 秒轮询
  `AudioManager.getActivePlaybackConfigurations()`，一出现新的 MEDIA / GAME / UNKNOWN
  播放器就调 `ICaptureCallBack.startCapture(uids, 48000, CHANNEL_IN_STEREO, PCM_16BIT)`，
  等价于手动切换时那次 `detachMixes + attachMixes` 的「重挂」。
- v1.12：重挂失败（录制器刚建好时 MiLink 内部集合还没初始化，会抛 NPE）自动隔 900ms 重试一次；
  实测日志 `kick capture done (743 uids, try 1)`。
- 重挂之后新播放器的音轨会重新挂进 submix，绕开「电视那头播放器还停在暂停状态」这一层。

> **更正（v1.13 反编译 + 实测）**：ROM 框架里的 `miui.media.MiuiAudioPlaybackRecorder`
> `createRecorder(III[II)` 与 `updateUid(int[], AudioRecord)` **都直接 `throw new UnsupportedOperationException`**，
> `MicRecorder$1.startCapture([IIII)` 只把参数存进字段（`mUidList/mSampleRate/mChannelConfig/mFormat`），
> `MicRecorder$1.stopCapture([I)` 是空实现。也就是说 v1.11 / v1.12 里那次「重挂」在真机上
> **是空操作**，bug ① 当时并没有真被修好；之前看到的「等一会儿/动一下音量就好了」是自愈造成的误判。

**bug ① v1.13 的实测记录（当时判断错了，证据留档 + 下面的更正）**

- 复现姿势固定：投屏在线 → 暂停音乐 → `am force-stop com.netease.sky` → 重新启动 → 进遇境。
- 这时 `dumpsys media.audio_flinger` 里 remote submix 输出线程的电平是 **−44 ~ −50 dB**
  （music 播同一时刻是 −13.7 dB），**且光遇自己的音轨还在写帧**
  （`FrmRdy 4104`、`underruns 0`、`L dB 0 / R dB 0`）—— 即游戏在往混音里送**数字静音**。
- 采样路径本身没有衰减：混音后 gain 0 dB，`volume_music_remote_submix = 149~150/150`，
  `STREAM_MUSIC Muted: false`，杀掉 MusicFree 释放焦点后仍然是 −45 dB。
- 已验证**无效**的抢救手段：`AudioRecord.stop()/startRecording()` 重开采集、
  `input keyevent 164`（静音环）、`AudioSystem.setParameters("audio_game_sound_mode_switch=off")`、
  音量 ±1 刷新、灭屏亮屏一轮。四种都没让电平回来。
- 唯一有效的是**真实换一次音频输出设备**（用户手动「手机 → 电视」）。

> **v1.14 更正（2026-12-11 实测）**：上面那组 −44 ~ −50 dB 的采样，是在游戏**开场公告页**
> （右侧三角按钮之前，那一页本来就没有声音）测的，属于测错位置。
> 点进遇境后同一条混音的电平是 **−25 ~ −35 dB**，WiFi 上行约 **300 kbps**，
> 手机侧的采集和发送都正常 —— 卡住的是**电视那一端的播放器**：暂停之后它停在「没有会话」，
> 新的音频进来它不放，必须把整条 mirror 会话拆掉重开。
>
> v1.14 起改成**闭环触发**：不再「游戏一起来就重连」，而是盯采集电平 ——
> 游戏在前台、采集在流动、连续 6 秒没有任何信号（RMS < 80）时，
> 才照用户手动切换的动作重建一次 `onSelectDevice(record, 4)`（本地 → 1.2 秒 → 电视）；
> 一局最多 3 次、间隔 25 秒，信号回来后自动收手。
> 2026-12-11 真机复测：MusicFree 暂停 → 冷启动光遇 → 点三角进遇境，模块自动重建后电视出声（用户确认）。
> 细节见 A.3。

</details>
**bug ②：游戏声音播十来分钟就断回手机（而且经常两边都没声），必须重新切一次。**

根因在反编译里很明确：`MiPlayAudioService.runDownTimer()` 是一个
`CountDownTimer(600000ms, 10000ms)`，由 `onTopActiveSessionChange(null)` 触发 ——
也就是「顶部媒体会话消失（暂停 / 退出）」后开始 10 分钟倒计时，到点
`MiPlayAudioService$13.onFinish()` → `releasePowerWaste()` → `mClient.unInit(true)`，
整条投屏被释放。游戏没有 MediaSession，MiLink 一直认为「没在播放」，10 分钟必断。

v1.11 起 hook `runDownTimer()`，全量音频模式下直接 `param.result = null` 跳过；
日志 `[EPS] down timer suppressed (all-audio mode)`（实测 MiLink 每 5 秒调一次，全部被拦下）。

**v1.14 前的长测（2026-12-11 19:33 ~ 19:59，26 分钟）**：全程只有一个游戏在出声、
没有任何媒体会话（MusicFree 已退出），投送一次都没断 —— 每 45 秒采样一次，
`submix=yes` 全程为真，电平 −25 ~ −45 dB，电视音量稳定在 10%。
也就是说「10 分钟倒计时释放投屏」这条路确实被拦住了。

**还没抓到的**：用户现场还遇到「播一段时间就断回手机、两边都没声」。
上面这轮长测没有复现，说明如果它还在，走的是另一条路径（不是 `runDownTimer`）。
再遇到时需要现场日志（`logcat -s VectorLegacyBridge` + `dumpsys media.audio_flinger`）才能定位，
不先假设它已经好了。

#### A.4 音量统一与 40% 硬上限（v1.12）

- 手机音量键 → 先按手机当前档位四舍五入成百分比（150 档 → 每按一下正好动 1%），
  再 `CmdSessionControl.setVolume()` 下发给所有已连接电视；超过 40% 截断。
- 电视遥控器改音量 → `volumeChange()` 里把百分比写回手机媒体音量条，两条永远同一个数。
- **投屏一建立就把电视音量拉到记住的值（默认 10%，上限 40%）**，
  防止电视自己恢复上次的 46%（现场真出现过）。
- 双向同步都带 1.5 秒防回环 + 2.5 秒去重，避免「手机改电视、电视又改手机」来回抖。
- 日志：`phone volume 12 -> TV 12 (1 device)`、`TV volume 10% -> phone index 15/150`、
  `TV volume 46% over cap -> forced 40%`。

#### A.5 音量镜像把电视拉到 0 的坑（v1.13 修）

MiLink 每次建立采集都会 `PhoneAudioHelper.setStreamMute(true)` 把手机媒体静音，
1 秒后再恢复。这个「静音 → 恢复」在 `LocalVolumeChange` 里被当成一次真实的音量变化
镜像给了电视：日志能抓到 `phone volume 9 -> TV 9`（150 档里 9 ≈ −24 dB），
紧接着电视又回写 `TV volume 9% -> phone index 13/150`，两边一起往下掉到 6~9%，
听感就是「电视突然没声、手机也没声，切一次才回来」。v1.13 三道闸：

- **静音守卫**：`MicRecorder.prepare()` / `MiPlayAudioService.startCapture()` 之后
  3 秒内的音量变化一律不下发（日志 `volume 23 ignored (mute guard)`）。
- **回声抑制**：`applyPhoneVolumeFromTv()` 里，如果收到的百分比正好是 3 秒内刚下发过的那个值，
  直接丢弃，避免电视回声把手机音量再拉一遍。
- **采建立后刷一次音量**：`refreshMediaVolume()` 先 `adjustStreamVolume(±1)` 再写回原值，
  逼 AudioFlinger/HAL 把新音量推给刚建的 mix（日志 `media volume refreshed at 25/150 (cast start)`）。

实测：建投送后电视稳定在 10%，手机媒体条停在 25/150，中途 `volume 16/23 ignored` 连续命中。

#### A.6 已知限制

完整的两条硬限制（投送卡住重建、电视端延迟）见 A.3 / A.8；
本节只留一条和音量有关的：

- 电视音量档位和手机不是一一对应（电视按 0~100 收，实际步进看固件），
  偶尔会出现「按一下没变、再按一下跳 2%」。

#### A.7 重连后电视只有声音、没有封面，会退回时钟屏保

投送会话是在「没有媒体会话」的状态下重建的，电视拿不到 now-playing 信息（曲名、封面、进度），
所以它按「无音源」处理，画面回到时钟屏保，声音照常走。

对比：放 MusicFree 时电视会整屏显示专辑封面 —— 那是因为它有标准 `MediaSession` 元数据。
游戏（光遇等）不提供这些元数据，手机侧没有东西可发，APK 层补不出来。
要改只能在电视端（或 MiLink 的接收端）做，属于这次不碰的范围。

#### A.8 电视端比手机晚 100~300 ms

采集 → 编码 → 局域网 → 电视解码，这是 MiLink 的链路延迟，跟家里 WiFi 质量无关；
APK 层改不了。想要零延迟只能走 USB / 蓝牙直连，那不在这个方案的范围内。

## 附录 B：超级省电与 root 守护脚本

这一部分讲「超级省电到底怎么切」「为什么自动化必须放在 App 外面」，
以及卸载自毁、NFC 屏蔽这些偏工程实现的东西。
章节编号沿用历史版本（第三章「安装」和第十章「编译」已经提到正文，这里不再重复）。

### 一、重要：网上流传的 `EXTREME_POWER_SAVE_MODE_OPEN` 是无效的

实测结论（务必先看，能省你很多时间）：

| 做法 | 结果 |
|---|---|
| `settings put system EXTREME_POWER_SAVE_MODE_OPEN 1` | 值能写入，但**桌面不切换、系统无任何动作**。这个键没人监听，纯状态残留 |
| `settings put system POWER_SAVE_MODE_OPEN 1` | 只触发 `PowerSaveModeManager.onPowerSaveChanged`，**仍不切换桌面** |
| `am start -a com.miui.powercenter.SUPERPOWER_SAVE` | 只打开设置页，不执行 |
| `am start .../SuperPowerProgressActivity` | 该 Activity 是 `exported=false`，单独拉起只是一闪而过 |
| `cmd statusbar click-tile ...SuperPowerTileService` | 该服务 `enabled=false`，且 MIUI 阉割了 `cmd statusbar` 的 click-tile |

**真正能切换的是 `com.miui.securitycenter` 里的 `PowerSaverProvider`。**

### 二、真正的调用方式（本 APK 用的就是它）

反编译 `MIUISecurityCenter.apk` 得到 `PowerSaverProvider.call()` 的分发逻辑：

```
if ("changeSuperPowerMode".equals(method)) a(bundle, false);
    // a(bundle, fromuser) 会读：
    //   POWER_SUPERSAVE_MODE_OPEN   (boolean)  —— 开/关
    //   POWER_SUPERSAVE_MODE_FROMUSER (boolean) —— 是否视为用户操作
```

对应到命令（**root 执行**）：

```bash
# 进入超级省电
/system/bin/content call --uri content://com.miui.powercenter.powersaver \
  --method changeSuperPowerMode \
  --extra POWER_SUPERSAVE_MODE_OPEN:b:true \
  --extra POWER_SUPERSAVE_MODE_FROMUSER:b:true

# 退出超级省电
/system/bin/content call --uri content://com.miui.powercenter.powersaver \
  --method changeSuperPowerMode \
  --extra POWER_SUPERSAVE_MODE_OPEN:b:false \
  --extra POWER_SUPERSAVE_MODE_FROMUSER:b:true
```

验证成功的标志（logcat）：

```
W SuperPowerSaveManager: switchSuperPower enter super power :
    bSuperPower(true)-fromuser(true)-powerpercent(69)-userenterstate(true)-userleavestate(false)
```

随后前台会变成 `com.miui.securityadd/com.miui.superpower.SuperPowerLauncherActivity`
（深色极简省电桌面）。

### 四、充电相关自动化：插电即退 / 满 77% 退出

#### 4.1 为什么不能像普通 App 那样监听

| 常规做法 | 为什么不行 |
|---|---|
| 注册 `ACTION_POWER_CONNECTED` 广播 | 超级省电会把第三方 App 冻结/杀掉，广播根本收不到 |
| 前台服务 + 监听 | 同样被冻结；还多一个常驻通知和耗电 |
| `JobScheduler` 充电约束 | 最小粒度分钟级，做不到"一插就退" |

所以做成 **root 守护进程**，和 App 完全解耦。

#### 4.2 实现方式

App 把一个 shell 脚本安装到 Magisk 的 `service.d`：

```
/data/adb/service.d/eps_charge_watch.sh
```

关键设计（都是实测踩出来的）：

1. **开机自动启动**：Magisk 在 `late_start service` 阶段以 root 执行该目录下的脚本，不依赖 App 是否运行。
2. **自我脱壳**：脚本一启动就用 `setsid` 把真正的守护循环转入新 session，父进程 30ms 内返回。
   不这么做的话脚本会长时间阻塞 Magisk 的 boot stage。
3. **不被冻结**：脱壳后进程 `PPid=1`，位于 root cgroup（`0::/`），
   不在 App 的 `uid_xxxxx` cgroup 里，系统的 app freezer 管不到它。
4. **单实例 + 身份校验**：pidfile 里的 pid 必须能在 `/proc/<pid>/cmdline` 里匹配到
   `eps_charge_watch`，否则视为过期（重启后 pid 会被复用，不校验会误判甚至误杀别的进程）。
5. **检测口径**：读 `/sys/class/power_supply/{usb,ac,wireless,dc}/online`，
   与内核插电状态同源；用 shell 内建 `read` 读取，**不 fork 任何进程**。

触发逻辑（两条规则，同一个开关管）：

- **规则一 · 插电瞬间（边沿）**：不查任何设置键、也不看电量，直接调用一次退出命令。
  这是跨机型/跨 MIUI 版本最可靠的路径——不依赖 `POWER_SAVE_MODE_OPEN` 这类实现细节
  （不同版本可能是 `EXTREME_POWER_SAVE_MODE_OPEN` 等）。实测不在省电状态时调用是无害空操作。
- **规则二 · 充电中电量超过 77%**：充电期间每 30 秒复查一次，只有「确实还在超级省电
  且电量严格大于 77%」才退出；前台不是普通 App 时再顺带息屏。详见 4.8 / 4.9。
- 退出后会 `sleep 12`（规则一）／`sleep 8`（规则二）等 MIUI 切换动画结束，避免紧接着的复查误判。

#### 4.3 开销实测（小米 11 / Android 13）

| 指标 | 实测值 | 说明 |
|---|---|---|
| CPU | 60 秒 **90ms ≈ 0.15% 单核** | 充电中、不在超级省电：两次 30 秒复查 |
| CPU | 60 秒 **110ms ≈ 0.18% 单核** | 充电中、停在超级省电：多读一次电量 |
| 内存 | **2.1 MB** | 单线程 shell |
| 待机唤醒 | **0** | 不持 wakelock；设备睡眠时循环随 CPU 挂起，不产生唤醒 |

读电量走 shell 内建 `read` 直读 sysfs，有没有这条规则在数字上看不出差别
（110 vs 90ms 那 20ms 是 `in_super_power` 多查了一次 Activity 栈）。

不充电时（也就是超级省电的常态）只读 sysfs，开销比上表还低一个量级。
插电时内核本身就会唤醒 AP，循环随之恢复，所以"睡眠中插电"不会漏检。

#### 4.4 副作用（需要知道）

- 开启后，**充电中电量已超过 77% 时打开 App 不会进入超级省电**，
  会提示「电量 xx%，无需进入」。电量还在 77% 以下时照常进入，并且会一直留在里面，
  等电量涨过 77% 再由守护进程退出并息屏（就是 4.8 那条规则）。
- 会在系统里多一个文件 `/data/adb/service.d/eps_charge_watch.sh`；
  在设置页取消勾选会**删除脚本并杀掉进程**，不留残留。
- 若想"插着电也用超级省电"，把这个开关关掉即可（规则一、规则二都归它管）。

#### 4.5 排障

```bash
adb shell su -c "cat /data/local/tmp/eps_charge_watch.log"   # 运行日志
adb shell su -c "cat /data/local/tmp/eps_charge_watch.pid"   # 当前 pid
adb shell su -c "grep EPS_SCRIPT_VERSION /data/adb/service.d/eps_charge_watch.sh"  # 脚本版本
```

设置页里也会直接显示「✅ 守护进程运行中（pid xxxx，脚本 vN）」和最近几行日志。

#### 4.6 默认启用与脚本热升级（v1.1 起）

早期版本有个设计缺陷：`auto_exit_on_charge` 默认 `false`，而 `ensureInstalled()`
在开关关闭时直接 return。结果是**全新安装的设备上守护脚本压根不会安装**，
表现为「能进超级省电，但插电不退出」——看起来像功能失效，其实是没启用。

现在：

1. **默认启用**：装好 APK 打开一次，就会自动请求 root、把脚本落到
   `/data/adb/service.d/` 并立即拉起，无需进设置页手动勾选。
   用户在设置页显式关掉后，不再自动安装（尊重选择）。
2. **脚本版本自愈**：脚本内嵌 `EPS_SCRIPT_VERSION`，App 侧 `SCRIPT_VERSION` 与其比对，
   不一致就自动覆盖重装并重启进程。否则已安装的旧脚本永远不会升级，
   会出现「APK 更新了但行为还是老样子」。

排查「插电不退出」时，先看设置页状态行里的脚本版本号：显示 `v3` 以上才是当前逻辑。

#### 4.7 日志里的 "daemon terminating" 是什么

v3 起终止信号用 `trap ... TERM INT HUP`，只记录**真实被杀**。
早期版本用的是 `trap ... EXIT`，而 `$(date ...)`、`$(settings get ...)` 这类命令替换
会 fork 子 shell 并继承 EXIT trap，子 shell 退出时也打一条 `daemon exiting`，
看起来像守护进程死了，实际主进程健康。如果你在旧日志里看到这种记录，可以忽略。

验证进程是否真的活着：

```bash
adb shell su -c 'P=$(cat /data/local/tmp/eps_charge_watch.pid); [ -d /proc/$P ] && echo ALIVE || echo DEAD'
```

注意不要用 `ps -A | grep eps_charge` 判断——Android 的 `ps` 只显示 15 字符的 `Name`（`sh`），
查不到脚本名。

#### 4.8 充电中电量超过 77% → 退出超级省电（没在用手机时顺带息屏）（v1.5 起，v1.6 修判定）

**同时满足**三个条件才动手：正在充电、仍处于超级省电、电量**严格大于** 77%
（77% 不动，78% 才动）。

为什么需要这条：插电瞬间已经无条件退出过一次（规则一），但如果之后又进了超级省电
（从系统设置里手动进、或者插着电时点 App 图标进），手机就会一直以超级省电的状态充着电。
电量都过 77% 了，继续省电意义不大，还占着一块亮着的屏幕。所以充电期间每 30 秒复查一次，
条件满足就退出，并把屏幕关掉。

实现要点：

1. **电量读内核 sysfs**：`/sys/class/power_supply/battery/capacity`（兼容 `bms`、`maxfg`、
   `mtk-battery` 几种命名），用 shell 内建 `read`，**不 fork 任何进程**；
   不用 `dumpsys battery`，那要拉起一个 `app_process`（约 60ms），30 秒一次都嫌浪费。
2. **门槛可配**：`Prefs.EXIT_BATTERY_PCT`（默认 77）→ App 写进 cfg 的 `exit_battery_pct=`；
   脚本侧把非法值卡在 1~99（写成 0 会变成「一充电就退」，写成 100 等于关掉规则）。
3. **要先在超级省电里待满一分钟**：复查是 30 秒一次，规则要求**连续两次**复查都还在
   超级省电才动手（≈60 秒）。少了这一步，插着电点开 App 刚进去、下一秒就被踢出来顺手黑屏，
   看起来就像坏了。电量是后来才涨上去的（进省电时还没到门槛），就不受这条限制，
   涨过门槛的那次复查直接动手。
4. **退出后息屏，但用户在别的 App 里就不息屏**：`KEYCODE_SLEEP` → 轮询 `mWakefulness`
   确认真的黑了，被系统吞键就补发一次。屏幕本来就黑着则什么都不做（日志 `screen already off`）。
   动手前还会看一眼前台：如果 `topResumedActivity` 是普通 App（抖音、浏览器…），
   只记 `user is in an app -> keep screen on` 而不关屏——正常路径下这时前台是桌面，
   照常息屏；这一条是防止判定再出偏差时把正在看的屏幕黑掉。
5. **退出与息屏之间隔 1.5 秒**：超级省电的桌面切回普通桌面有转场，太早发 SLEEP 会被吞掉。
6. **「是否处于超级省电」必须只看当前前台，不能 grep 整个 dumpsys**（v1.6 修的严重 bug，见 4.9）。

实测（小米 11，电量 65%、把门槛临时调成 60% 以便触发）：

| 时刻 | 事件 |
|---|---|
| 20:09:16 | 判定 `battery 65% > 60%`，下发退出命令 |
| 20:09:19.8 | `goToSleep(GO_TO_SLEEP_REASON_SLEEP_BUTTON)` |
| 20:09:20.0 | 屏幕真黑（`reason: 'screen_off'`） |

从判定到黑屏约 **4 秒**（含 1.5 秒等待转场 + 两次判屏）。日志：

```
charging + super power + battery 65% > 60% -> leave
screen off done
```

电量还没到门槛时只记一行，且每次充电只记一次（避免充一整晚刷满日志）：

```
charging in super power, battery 65% <= 77% -> keep staying
```

**想自己验证这条规则**（不用真的等到 77%）：把 cfg 里的门槛临时改小再重启守护进程。

```bash
adb shell su -c 'pkill -9 -f eps_charge_watch; rm -f /data/local/tmp/eps_charge_watch.pid /data/local/tmp/eps_charge_watch.idle.pid'
adb shell su -c 'printf "charge=1\nidle=1\nidle_timeout=447\nexit_battery_pct=60\n" > /data/local/tmp/eps_charge_watch.cfg'
adb shell su -c 'sh /data/adb/service.d/eps_charge_watch.sh'
# 然后插着电手动进一次超级省电，等 60~90 秒看日志：
adb shell su -c 'tail -f /data/local/tmp/eps_charge_watch.log'
```

看到 `battery 65% > 60% -> leave` 和 `screen off done` 就是生效了。
注意这只是临时生效：**App 下次启动会比对 cfg 与代码里的常量，不一致就覆盖回去**，
要长期改请改 `Prefs.EXIT_BATTERY_PCT` 重新编译。

如果要验证「不到门槛就不退」，就把门槛调回 77 以上（例如 99），
同样等 60~90 秒，日志里应当只有 `keep staying`，超级省电状态和屏幕都保持原样。

#### 4.9 v1.5 的严重 bug：判定被 dumpsys 的历史文本骗了（v1.6 修复）

**现象**：插着电、电量 80% 左右，正在刷抖音，**屏幕每隔 70 秒被强行黑一次**，
亮屏后一分钟多又黑，反复不停；黑屏时声音还在播。日志长这样：

```
11-19 15:29:35 charging + super power + battery 78% > 77% -> leave + screen off
11-19 15:29:38 screen off done
11-19 15:30:47 charging + super power + battery 78% > 77% -> leave + screen off
...
```

**根因**：`in_super_power()` 的兜底是 `dumpsys activity activities | grep -q com.miui.superpower`，
grep 的是**整个输出文本**。而 `dumpsys activity activities` 里有一个 `RotationHistory` 小节，
会把**曾经**打开过的 ActivityRecord 连同包名一直留在里面：

```
RotationHistory
  11-19 11:47:04.578 ROTATION_90 to ROTATION_0
    source=ActivityRecord{b1e51fb u0 com.miui.securitycenter/
           com.miui.superpower.SuperPowerProgressActivity} t11433}
```

只要在 App 里进过一次超级省电（会短暂出现 `SuperPowerProgressActivity`），
这行文本就永久留在 dump 里。于是：

- `POWER_SAVE_MODE_OPEN` 明明是 `0`（已经不在省电）
- 但 grep 整个输出照样命中 → 函数**恒为 true**

规则二因此每 70 秒误触发一次「退出 + 息屏」。退出命令是空操作（本来就没在省电），
但 `KEYCODE_SLEEP` 是真的，正在用的屏幕就被关掉了。
`sp_seen >= 2` 那道防线只能防「刚进入时的抖动」，防不住「判断函数恒为真」。

实测对照（同一时刻，已退出超级省电）：

| 判据 | 结果 |
|---|---|
| `settings get system POWER_SAVE_MODE_OPEN` | `0` |
| `dumpsys activity activities \| grep -c com.miui.superpower` | `1`（命中 RotationHistory） |
| 旧判据（grep 全文本） | **true（错）** |
| 新判据（只看 `topResumedActivity`） | **false（对）** |

真在超级省电时，`topResumedActivity` 是
`com.miui.securityadd/com.miui.superpower.SuperPowerLauncherActivity`，新判据照样命中，
所以功能没有回退（实测 16:22:45 `-> leave` / 16:22:48 `screen off done`）。

**教训**：`dumpsys` 的输出里混着大量历史与统计信息，用 grep 全文本判断"当前状态"
迟早会被残留骗到。要判断状态就只取表示当前状态的那一行（`topResumedActivity` /
`mCurrentFocus`），或者干脆读设置键。

### 五、闲置息屏：7 分 27 秒没碰屏幕就回默认主页并息屏

#### 5.1 需求边界

- 只监控**真实触屏**，不看按键、传感器、音量、音频播放
- 连续 7 分 27 秒（`447` 秒，写在 `Prefs.IDLE_TIMEOUT_SEC`）没有任何触屏 → 先回桌面**默认主页面**（两次 `KEYCODE_HOME`），
  确认落到主页之后再息屏（`KEYCODE_SLEEP`），整套动作 **1 秒左右**完成
- **超级省电模式下不生效**：省电模式有自己的休眠策略，这段逻辑会主动跳过
- 前提：系统设置里的「自动息屏」时间要大于 7 分 27 秒。否则系统先黑屏，
  本功能只会记一行 `screen already off -> skip`（它不会去点亮已经黑掉的屏幕）

#### 5.2 为什么不能做成普通 App 功能

Android 没有「上次触摸时间」这种公开 API，几条常见路都走不通：

| 方案 | 为什么不选 |
|---|---|
| `AccessibilityService` 监听点击 | 要用户手动去无障碍里授权，事件粒度粗，滑动不触发 |
| 前台服务轮询 `dumpsys` | 几十毫秒一次，耗电比省下来的还多 |
| 读 `/proc/interrupts` 中断计数 | 依赖触屏中断名，换台机器基本对不上 |

所以直接读触屏设备的 evdev 节点，用**阻塞读**——有事件立刻返回，没事件就睡在内核里：

```bash
timeout 447 dd if=/dev/input/event4 bs=24 count=1 of=/dev/null
```

- 有触摸 → `dd` 立刻返回（rc=0），循环继续
- 447 秒一个事件都没有 → `timeout` 杀掉 `dd`（rc=124），判定为空闲

**关键细节：`count` 必须写 1。** dd 会一直读到凑满 count 个 block 才返回，
而一次轻触只产生 6~12 个事件——写成 `count=64` 会读不满、继续阻塞到超时，
把「用户正在操作」误判成「没人在用」。这个坑是在真机上撞出来的。

#### 5.3 触屏节点怎么定位

扫 `/proc/bus/input/devices`，按名字匹配 `touch|fts|goodix|synaptics|nt36|gt9|ilitek|himax`，
**同时必须排除 `uinput-*`**：那是 `input` 命令和自动化脚本注入事件用的虚拟设备，
不排除的话用 adb 点一下屏幕就把计时重置了，等于监控失效。

小米 11 实测：

| 设备 | 节点 | 用途 |
|---|---|---|
| `fts` | `/dev/input/event4` | 真实触屏（Focus Touch Screen），要监控的就是它 |
| `uinput-goodix` | `/dev/input/event3` | 虚拟注入设备，必须排除 |

#### 5.4 怎么判断「当前在超级省电模式」

这里踩过一个很隐蔽的坑：`EXTREME_POWER_SAVE_MODE_OPEN` 在小米 11 上**恒为 1**
（就是第一节说的那个没人监听的废弃键）。拿它判断会把「正常使用中」当成「省电模式」，
结果闲置功能被整段跳过——日志里只有一句 `idle 30s but super power active -> skip`。

实测可用的判据：

| 状态 | `POWER_SAVE_MODE_OPEN` | Activity 栈里 `com.miui.superpower` |
|---|---|---|
| 普通模式 | `0` | 0 行 |
| 超级省电 | `1` | 19~28 行 |

所以先用轻量的设置键，不命中再查 Activity 栈兜底（后者跨机型更通用，
但要 fork 一次 `dumpsys`，约 50ms，所以只当兜底）。

#### 5.5 开销

- **不持 wakelock**：`dumpsys power` 里 `Wake Locks: size=0`，深度休眠不受影响。
  `dd` 阻塞在内核等待队列里，不是轮询，既不产生唤醒也不阻止挂起
- 有触摸时每个事件 fork 一对 `timeout`+`dd`，滑动时约 5~7 次/秒（0.15 秒节流控制）
- 空闲时的开销只跟「多久判一次屏幕」有关：447 秒周期下，每 447 秒才做一次 13ms 的
  `dumpsys power` 判屏，一天累计约 2.5 秒 CPU。实测折合 **约 0.003% 单核**，
  `4600mAh` 电池下 **0.005%/小时**量级，一天远低于 1%
- 周期越短开销越高（每次超时都要判一次屏）：7 秒验收配置约 0.2% 单核，
  是短周期调试的代价，正式配置不会这样

#### 5.6 和充电退出怎么共存

三个功能共用同一个守护脚本，开关状态由 App 写在：

```
/data/local/tmp/eps_charge_watch.cfg
charge=1
idle=1
idle_timeout=447
exit_battery_pct=77
reset_home=1
reset_delay=7
reset_silent=1
```

脚本启动时读一次。任一功能开启就保留脚本，全关才删脚本和进程。
App 每次启动会比对配置文件与开关状态，不一致就重装纠正（防止手工改过或旧版本残留）。

#### 5.7 几个必须知道的实现细节

1. **动作要分三步走，不能一口气发完**：v9 是 `input keyevent 3 223` 一次把 HOME 和 SLEEP 发出去，
   两者只隔 30ms——键是发了，但桌面转场还没画完屏幕就黑了。后果是亮屏时看到「卡一下」，
   而且落点停在「打开 App 的那一页」，不是默认主页面。
   v10 改成 `HOME` → 等桌面接手 → 再 `HOME` → 等动画 → `SLEEP`，
   logcat 实测 **0.6~0.8 秒**（`HOME` 25.617 → `HOME` 25.836 → `goToSleep` 26.213，
   屏幕真黑 26.36），观感是「点到时间就回桌面、随即黑屏」，不再是先卡再黑。
2. **为什么按两次 HOME**：MIUI 桌面第一次 HOME 只回到「打开这个 App 的那一页」，
   在桌面上再按一次 HOME 才会跳回默认主页面。而连发 `input keyevent 3 3` 无效——
   第二个键落在转场动画里会被系统直接吞掉。所以中间必须先等前台真的切到桌面包名
   （`topResumedActivity` 含 `com.miui.home`，从系统里问出来，不写死），
   再留 120ms 给窗口动画收尾，然后才发第二个 HOME。
3. **动作期间用户碰了屏幕就整段放弃**：整套动作要跑 0.6~0.8 秒，这期间 `dd` 没在读触屏。
   用户这时点亮屏幕、点开某个 App，事件全堆在内核 buffer 里没人处理，
   动作照样一路执行到底——表现就是「刚点开就啪一下黑屏，还没到 7 分 27 秒」。
   现在每一步之间都插一次 10ms 的非阻塞探测（`timeout 0.01 dd ...`），
   一读到触屏事件就中止，屏幕保持亮着。我们自己发的按键不产生触屏事件，不会误判。
4. **息屏要确认真的黑掉**：`KEYCODE_SLEEP` 偶尔会被系统吞掉。发完轮询 `mWakefulness`
   （60ms × 8 次），没黑就补发一次。不确认的话下一轮超时又会再发一遍，
   表现成反复黑屏。
5. **屏幕已黑就不要再动**：少了判屏，息屏后每一轮超时都会再发一次 HOME+SLEEP。
   除了白烧两次 `app_process`，还会在你刚按电源键亮屏的瞬间把你黑掉——
   表现为「我自己亮屏，还没碰它就黑了」。
   现在超时后先查 `mWakefulness`，不是 `Awake` 就只记一行日志。
6. **刚亮屏的那一轮不作数**：如果上一轮判定时屏幕是黑的、这一轮变亮了，
   说明是刚被唤醒，这一轮只用来重置计时，不再补刀。
7. **孤儿自检**：idle 循环是主进程 fork 出来的子 shell。主进程被 `kill -9` 时
   trap 来不及执行，子 shell 会变成孤儿继续跑，替一个不存在的守护进程息屏。
   所以每轮循环都会 `kill -0 $$` 检查主进程（子 shell 里 `$$` 仍是主进程 PID），
   父进程没了就自己退出。
8. **脚本必须是 LF**：Windows 上编辑过的 `.sh` 带 CRLF，装到手机上每行都会报
   `inaccessible or not found`，而 `sh -n` 语法检查却是通过的（`\r` 被当成一个命令名）。
   安装时统一走 `tr -d '\r'` 兜底。
9. **闲置子进程必须用 `kill -9` 停**：它常年阻塞在 `timeout 447 dd` 上，
   而 `mksh` 的 trap 要等当前前台命令结束才执行——给主进程发 TERM 时主进程 2 秒内就退了，
   子进程却会一直卡在 `dd` 上，最长要等满 447 秒才看到 TERM。
   这段时间它仍然能执行「回桌面+息屏」，表现就是「开关已经关了、配置也换了，
   还会莫名黑屏」。所以脚本把子进程 pid 单独写到 `eps_charge_watch.idle.pid`，
   清理时一律 `kill -9`（SIGKILL 不可延迟），新实例启动时也会先清掉上一条命的残留。
10. **判断状态不要 grep 整个 dumpsys**：`dumpsys activity activities` 里混着
   `RotationHistory` 这类历史小节，会把「曾经打开过的 Activity」连同包名一直留在输出里。
   拿它做 `grep -q 包名` 判断「当前是否在超级省电」，只要历史上进过一次就会**永久为真**——
   v1.5 因此每 70 秒把正在用的屏幕关掉一次（详见 4.9）。
   要判断当前状态就只取 `topResumedActivity` / `mCurrentFocus` 那一行，或者直接读设置键。

### 六、息屏归位主屏：在桌面非首页息屏，7 秒后自己回到主屏

#### 6.1 需求

在桌面、但不在第一页（往左滑过几页、或者正开着文件夹/抽屉）的时候按下电源键息屏，
7 秒之后桌面自己翻回第一页——**屏幕全程是黑的**，不会亮一下；
7 秒内又亮屏，就保持原来那一页不动（那说明只是看一眼）。

#### 6.2 为什么不能用 HOME 键（三个方向都试过）

| 尝试 | 结果 |
|---|---|
| 息屏状态下 `input keyevent 3` | 完全无效，亮屏后仍在第二页 |
| 息屏状态下 `am start` 桌面（普通启动） | 无效，系统只回一句 `intent has been delivered to currently running top-most instance` |
| 唤醒 → 立刻 HOME → 立刻息屏 | 桌面还没 resumed，HOME 照样被丢；而且要等桌面真的接手，亮屏窗口至少 0.9 秒（实测 490ms 时依然失败），夜里能看到明显闪光 |

原因在 `dumpsys window` / `dumpsys input` 里写得很清楚（息屏状态下）：

```
mCurrentFocus=null
FocusedWindows: <none>
mFocusedApp=ActivityRecord{... com.miui.home/.launcher.Launcher}
isSleeping=true
```

焦点窗口是 `null`，InputDispatcher 没有任何投递目标，按键直接被丢弃——这不是脚本的问题，
是系统在息屏状态下就不接受键鼠注入。

顺带发现：`mFocusedApp` **仍然保留着「灭屏前最后拿到焦点的是谁」**，
正好可以用来判断「息屏前是不是在桌面」。

#### 6.3 办法一：让桌面 Activity 重建一次（v1.7 用，v1.8 改成可选）

> v1.8 起默认不再走这条路——重建会让亮屏时多出约 0.6 秒空白（见 6.7）。
> 现在它只是设置页里「跳过过渡空白」取消勾选后的回退方案。

MIUI 桌面在 manifest 里声明了 `stateNotNeeded`，**Activity 重建后不恢复页面状态，直接落在默认页**；
而进程不重启，图标缓存、小组件、壁纸都还在。于是：

```bash
am start -n com.miui.home/.launcher.Launcher -f 0x10008000   # NEW_TASK | CLEAR_TASK
```

实测（真机）：屏幕上什么都没发生（本来就是黑的），桌面进程 pid 不变（15510 → 15510），
亮屏后直接就是第一页，两张卡片组件、图标一个不少，没有白屏/重载。

> 组件名不写死：动作发生时用 `cmd package resolve-activity --brief -a android.intent.action.MAIN
> -c android.intent.category.HOME` 问系统要，换桌面也能用。

#### 6.4 怎么知道「屏幕黑了」

背光节点 `/sys/class/backlight/panel0-backlight/brightness`：`0` = 灭（AOD 也是 0），非 0 = 亮。
sysfs 不支持 inotify，只能轮询，所以按状态分频：

| 状态 | 轮询间隔 | 说明 |
|---|---|---|
| 亮屏 | 1 秒 | 屏幕本来就费电，这点开销可忽略；保证 1 秒内发现息屏 |
| 息屏（已处理完） | 4 秒 | 只为等下一次亮屏，越省越好 |
| 息屏后倒计时 | 200 毫秒 | 保证「7 秒内亮屏一定取消」，不会在你亮屏那一瞬间把页面翻走 |

每次轮询只是一个 shell 内建 `read`，不 fork 进程；倒计时里每 200ms 取一次 `date +%s%3N` 算毫秒。
所以从按下电源键到页面归位是 **7~8 秒**（含最多 1 秒的发现延迟），不是精确的 7.000 秒。

#### 6.5 不会误伤的场景

- **前台不是桌面**：息屏瞬间读 `dumpsys window | grep -m1 mFocusedApp`，不是桌面包名就整段跳过。
  刷抖音、看网页时息屏不会把 App 顶掉。
- **超级省电桌面**：`com.miui.securityadd` / `com.miui.superpower` 同样跳过。
- **闲置息屏自己刚归位过**：`go_home_and_sleep()` 已经按过两次 HOME，它会写一个
  `eps_charge_watch.reset.skip` 时间戳，20 秒内不再重复重建。
- **7 秒内亮屏**：倒计时每 200ms 查一次背光，一亮就放弃。

#### 6.6 怎么验证 / 排障

```bash
adb shell su -c 'tail -f /data/local/tmp/eps_charge_watch.log'
```

```
17:03:31 screen off 7s -> launcher back to main page          # 归位成功
17:59:05 screen off, not launcher -> no reset                 # 前台是普通 App，跳过
18:01:12 screen back on within 7s -> keep page                # 7 秒内亮屏，取消
18:05:40 screen off right after idle sleep -> already on main page
18:09:02 screen off, super power launcher -> no reset
```

想自己验一次：把桌面滑到第二页 → 按电源键息屏 → 等 10 秒 → 亮屏，应该直接在第一页。
若想确认「7 秒内亮屏不归位」：滑到第二页 → 息屏 → 3 秒后亮屏，应该还在第二页。

#### 6.7 v1.7 的毛病：亮屏有半秒多空白（v1.8 修）

v1.7 的重建方式屏幕全程不亮，但**亮屏那一下有过渡**：先一帧纯黑，
接着只显示壁纸和页面指示点，约 0.6 秒后图标才出来。

黑屏时逐帧抓的（亮屏后 175ms 还是黑屏，707ms 才画全）：

| 亮屏后 | 画面 |
|---|---|
| 175ms | 纯黑，只有状态栏 |
| 约 400ms | 壁纸 + 页面指示点，图标、组件都还没绑上 |
| 707ms | 完整第一页 |

**不是缓存没热**：连续重建两次、每次都在黑屏时重建，帧时间戳一模一样
（175ms 黑 / 759ms 全）。瓶颈是 Activity 重建后窗口的**第一次 traversal**
要重新绑一遍工作区，而屏幕黑着时 `ViewRootImpl` 根本不做 traversal，
这活儿只能拖到亮屏那一刻干。

#### 6.8 静默翻页：点亮显示，但把背光按在 0

v1.8 换了个思路——**不重建桌面**：

```
息屏 → 等 7 秒 → 背光一路写 0 → 点亮显示（拿焦点）→ HOME ×2
     → 立刻息屏 → 撤掉背光压制
```

桌面进程从头到尾没死，图标和组件都在内存里，所以亮屏第一帧就是完整主屏。
实测亮屏后 135ms 抓到的已经是第一页（正在做放大动画），不再是黑屏。

四个关键点，都是踩出来的：

- **显示 ON ≠ 看得见**。亮度由背光节点决定，压到 0 就一个光子都不发。
  而息屏时 `mCurrentFocus=null`、`FocusedWindows=<none>`，
  只有显示 ON 才有焦点、才收得到注入的 HOME（见 6.2）。
- **背光必须忙等压**。唤醒瞬间系统会按亮度设置写一次目标亮度，
  实测会漏出 16ms（一帧）。用「不 sleep、不 fork」的循环能把这个窗口压到最小；
  中间只要夹一次 fork（几毫秒），就会多漏一帧——所以这里不用 `sleep`。
- **屏幕真黑了之后不要写回旧亮度**。灭屏时把背光节点写成非 0，
  归位监视器下一轮就会把「黑屏」读成「亮屏」，整个功能静默失效。
- **SLEEP 被吞要立刻还原亮度**，否则就是「点亮了但一片黑」，比不归位严重得多。

安全兜底：压背光的循环带计数上限，且停进程时先删开关文件
`/data/local/tmp/eps_charge_watch.hold`。就算 watcher 被 `kill -9` 来不及收尾，
循环下一轮也会自己退出，不会把屏幕永久按黑。

代价：显示会真的点亮约 2 秒（肉眼看不到），每次桌面息屏一次。
所以从按电源键到页面真正归位约 **9 秒**（7 秒等待 + 2 秒动作），不是精确 7.000 秒；
7 秒内亮屏仍然会取消（倒计时阶段就退出了，不会进入这 2 秒）。

设置页第四张卡片下面就是这个开关，**默认勾选**；取消勾选回到 v1.7 的重建方式。
`cfg` 里对应 `reset_silent=1/0`。

### 七、卸载即自毁：为什么「APK 都卸了，回桌面+息屏还会冒出来」

#### 7.1 现象

把 APK 卸掉、Magisk 里也看不到任何模块了，过一会儿手机还是会自己回主屏、自己息屏。
第一反应通常是「是不是 Vector / Xposed 里还留着模块」——**不是**。本 App 从头到尾
没有 Xposed 代码，所有自动化都在一个 shell 脚本里。

#### 7.2 根因：脚本根本不在 APK 里

```
/data/adb/service.d/eps_charge_watch.sh     ← 真正的功能在这里
```

Magisk 每次开机都会把 `service.d/` 下的脚本全跑一遍，**跟 APK 在不在没有半点关系**。
卸载 App 只会删掉 `/data/app/.../base.apk` 和 `/data/data/<pkg>`，
`service.d` 里的脚本、`/data/local/tmp` 里的 cfg/pid/log 全都原地不动。
所以「App 卸了功能还在」是必然结果，不是偶发。

v19 起加了两道闸：

| 时机 | 动作 |
|---|---|
| 脚本启动时（开机 / App 拉起） | 第一件事就是 `app_installed \|\| self_destruct`，没装就直接退出并删自己 |
| 运行期间 | 主循环每 60 秒查一次，连续两次判定「已卸载」就自毁 |

#### 7.3 坑一：第一版判据用 `/data/data`，永远是「装着」

最直观的写法是「看 `/data/data/<pkg>` 还在不在」。实测**永远为真**：

```bash
# 卸载 APK 之后，从 shell 里看
shell $ ls -d /data/data/com.example.extremepowersaver
ls: /data/data/com.example.extremepowersaver: No such file or directory   # 没了

# 但同一个时刻，从守护进程的视角看
shell $ su -c 'ls -d /proc/32216/root/data/data/com.example.extremepowersaver'
/proc/32216/root/data/data/com.example.extremepowersaver                  # 还在！
```

原因在 namespace：

```bash
shell $ readlink /proc/32216/ns/mnt      # 守护进程
mnt:[4026534461]
shell $ readlink /proc/self/ns/mnt       # 普通 shell
mnt:[4026533494]
```

守护进程是 App 通过 `su` 拉起来的，Magisk 默认让它**继承 App 的 mount namespace**。
在那个 namespace 里，App 自己的数据目录是 Magisk 做的 bind mount（为了让它能读写
自己的私有目录），卸载只删了真实路径，bind mount 的挂载点还挂着。
于是「`/data/data/<pkg>` 存在」这个判据在守护进程眼里**永远为真**，
自毁逻辑一次都没触发过。

#### 7.4 坑二：第二版改用 `pm list packages` 兜底，还是失败

`/data/app` 里的 APK 目录是对的判据——它不受 bind mount 影响，卸载后两个 namespace
里都消失。问题是当时的兜底分支写错了：

```sh
out=$(pm list packages "$APP_PKG" 2>/dev/null)
case "$out" in
    *"package:$APP_PKG"*) return 0 ;;   # 明确装着
    *"package:"*) return 1 ;;           # 明确没装
    *) return 0 ;;                      # ← 空输出落到这里，当成「命令异常，保守留着」
esac
```

实测这条命令在**未安装**时的行为：

```bash
shell $ pm list packages com.example.extremepowersaver
（完全没有输出）
shell $ echo $?
0
```

**输出为空，退出码却是 0**。于是「保守兜底」这一支把「已卸载」吞成了「还装着」，
自毁还是不触发。这一版在真机上跑了 **144 秒**，观察到的始终是
`script=1 mark=1 pid=alive`，日志一行都不动。

排查这一步的关键是别只看文件、要看**行为**：手动删掉 NFC 标记文件后 60 秒内它被重建，
日志有 `nfc swipe page blocked`——说明循环活着、动作也在执行，**只有判据那一步是错的**。

#### 7.5 坑三：自毁跑了，进程却还在

第三版把判据改对之后，`service.d` 里的脚本没了、pid 文件没了、cfg 也没了，
`ls` 一看「全清干净了」。但 `ps` 里还有三个进程：

```
22178 sh /data/adb/service.d/eps_charge_watch.sh        ← 主进程（charge_loop 仍在转）
22226 sh /data/adb/service.d/eps_charge_watch.sh        ← idle 子壳
22227 sh /data/adb/service.d/eps_charge_watch.sh        ← reset 子壳
```

原因：那一版的检查是扔进 `reaper &` 这个**子 shell** 里跑的。子 shell 的世界里：

- `$$` 还是**父 shell 的 pid**（POSIX 规定），`exit 0` 只退出了子 shell 自己
- `IDLE_PID` / `RESET_PID` 是 fork 那一刻的值——那时候它们还没被赋值，全是空串
- 于是 `kill -9 ""` 什么也没杀

结果就是**最坏的一种「假成功」**：文件层面的证据全都对，功能却照旧生效
（idle 到点照样回桌面 + 息屏），直到重启才停。这恰好就是用户抱怨的那个现象。

#### 7.6 现在的判据与结构

判据换成了 `pm path`，未安装时它**退出码 1、无输出**，能和「命令异常」区分开；
再加一道「pm 是否就绪」的探针，开机早期查不到东西就先当作装着：

```sh
app_installed() {
    for d in /data/app/*/"$APP_PKG"-*; do
        [ -d "$d" ] && return 0
    done
    # pm 还没就绪（开机早期）时所有查询都失败 → 先当作装着
    [ -n "$(pm path com.android.shell 2>/dev/null)" ] || return 0
    case "$(pm path "$APP_PKG" 2>/dev/null)" in
        *"package:"*) return 0 ;;
    esac
    return 1
}
```

结构上把 `reaper &` 这个后台子 shell **整个去掉**了，改成 `housekeeping()`
由主 shell 调用：

| 场合 | 调用频率 |
|---|---|
| 跑充电循环时 | 每 30 轮（`sleep 2`，约 60 秒） |
| 没开充电循环时 | 主进程每 60 秒一次（其余时间全阻塞在 `sleep` 上，不空转） |
| 脚本启动时 | `app_installed \|\| self_destruct` 直接判一次 |

这样 `self_destruct` 一定跑在**主 shell** 里：`$$` 是对的、两个子进程 pid 都在手里、
`exit 0` 退的是真正的主进程。少了一个常驻子进程，稳态开销也更低。

#### 7.7 自毁都清理什么

```sh
self_destruct() {
    # 1. 把 NFC 刷卡页还回去（只在有标记文件时才动，见第八章）
    [ -f "$NFC_MARK" ] && pm enable --user 0 "$NFC_COMP" && rm -f "$NFC_MARK"
    # 2. 撤掉背光压制开关，防止屏幕被按黑（见 6.8）
    rm -f "$HOLDFILE"
    # 3. 杀掉子进程（连它们的子进程一起）
    kill_pid_tree "$IDLE_PID"
    kill_pid_tree "$RESET_PID"
    # 4. 删掉所有状态文件
    rm -f "$PIDFILE" "$IDLEPIDFILE" "$RESETPIDFILE" "$SKIPFILE" "$CFG" "$LOG"
    # 5. 最后删自己，然后退出主进程
    rm -f "$SELF"
    exit 0
}
```

`kill_pid_tree` 会先按 `/proc/<pid>/task/<pid>/children` 把子进程收一遍再杀壳——
idle 子壳常年卡在 `timeout 447 dd` 上，只杀壳会留下一个孤儿 `dd`
（最长残留一整个超时周期，虽然它自己不执行动作，但白白占着 fd）。

顺序也不能换：**先恢复系统状态，再删状态文件，最后删脚本**。
反过来的话标记文件一没，就不知道那个组件是不是自己关的了（8.5）。

#### 7.8 怎么验证

```bash
# 装好 App、确认守护进程在跑
adb shell su -c 'cat /data/local/tmp/eps_charge_watch.pid'

# 一边盯着日志一边卸载（自毁会把日志一起删掉，事后看不到）
adb shell su -c 'tail -f /data/local/tmp/eps_charge_watch.log' &
adb shell pm uninstall com.example.extremepowersaver
#   app (com.example.extremepowersaver) not installed -> restore nfc page and remove self

# 三样东西应该同时归零
adb shell su -c 'ls /data/adb/service.d/'          # 没有 eps_charge_watch.sh
adb shell su -c 'ls /data/local/tmp | grep eps'    # 空
adb shell su -c 'ps -A -o PID,ARGS | grep eps_charge_watch'   # 空
```

真机实测时间线（卸载那一轮）：

| 时刻 | 观察 |
|---|---|
| 09:23:43 | `pm uninstall` 成功 |
| 09:24:24 | 主循环跑到第 60 秒，`app_installed` 判定「已卸载」 |
| 09:24:29 | 5 秒后二次确认仍为「已卸载」，开始自毁 |
| 09:24:42 | 轮询看到 `script=0 mark=0 procs=0`（**卸载后 59 秒**） |

所以实际是「0~65 秒内」，取决于卸载时离下一次 60 秒周期还剩多少——
不是立刻，别按下卸载就以为没生效。想更快只能把 `charge_loop` 里的 30 轮改小。

再开机一次确认：`service.d` 里没有本脚本，它不会再自己回来。

> 顺带一个坑：**卸载重装之后 UID 会变**，Magisk 里那条旧的授权就失效了，
> App 写 cfg 会报 `writeConfig => Permission denied`（exit=13），表现是开关点了没反应。
> 在 Magisk 里把旧的删掉重新授权一次即可；批量救急可以直接写策略表：
> ```bash
> adb shell su -c 'magisk --sqlite "INSERT OR REPLACE INTO policies (uid,policy,until,logging,notification) VALUES (<新UID>,2,0,1,1)"'
> ```

### 八、屏蔽 NFC 刷卡弹窗（彩蛋）

#### 8.1 需求

刷小区门禁的时候，MIUI 会整页弹出一个「请靠近读卡器」的界面
（`com.miui.tsmclient`，小米智能卡）。它不是浮层，是一个**全屏 Activity**：
正在刷抖音、看网页、回消息的时候，屏幕直接被顶走，刷完还得手动切回去。
门禁就在兜里掏出来碰一下，根本不需要看这个页面。

要的效果：**界面不弹，卡照样能刷**。

#### 8.2 弹的是哪个组件

```bash
adb shell dumpsys activity activities | grep -i tsmclient
#   * ActivityRecord{... com.miui.tsmclient/.ui.quick.DoubleClickActivity}
```

```
com.miui.tsmclient/com.miui.tsmclient.ui.quick.DoubleClickActivity
```

名字里带 `DoubleClick`——它本来是「双击电源键唤起刷卡」的入口，
MIUI 在检测到 NFC 场（读卡器）时也会主动把它拉起来，于是就变成了每次碰门禁都弹。

#### 8.3 `pm disable-user` 为什么不顶用

这是本节最值得记的一条，我第一次就是被它骗了：

| 命令 | 返回 | 实际效果 |
|---|---|---|
| `pm disable-user --user 0 <组件>` | `new state: default` | **无效**，`am start` 照样能打开，界面照弹 |
| `pm disable --user 0 <组件>` | `new state: disabled` | 生效，`am start` 报 `Error type 3 ... does not exist` |

对**系统 App**，`disable-user` 会被降级成 `default`（只是「恢复用户默认状态」，
而系统 App 的默认状态就是启用）。必须用 `pm disable`。`--user 0` 不能省，
否则只影响当前用户之外的上下文。

脚本里对应的就是：

```sh
pm disable --user 0 com.miui.tsmclient/com.miui.tsmclient.ui.quick.DoubleClickActivity
```

#### 8.4 为什么刷卡不受影响

`DoubleClickActivity` 只是「把界面调起来」的那一层。真正的卡模拟在这条链上：

```
NFC 控制器 → com.android.nfc → SE（安全芯片）/ eSE → com.miui.tsmclient 的卡模拟服务
```

界面 Activity 不在链上。它被禁用之后：

- 碰门禁 → **不再弹页**，NFC 场照常被识别，卡模拟照常应答
- 手动打开智能卡 App 进卡包（`MainActivity` → `CardListActivity`）→ 正常，卡列表、卡面都在
- 深链 `tsmclient://swiping` → 被拦（`unable to resolve Intent`），这正是我们要的

> 只动了这一个 Activity，NFC 服务、SE 服务、`com.miui.tsmclient` 的其他组件一个都没碰。
> 装好后建议你自己刷一次门禁确认——毕竟这项功能的价值就在于「刷卡不能坏」。

#### 8.5 只恢复自己关掉的东西

组件禁用是**系统级持久状态**，App 卸载、脚本删掉都不会自动还原。
所以绝对不能「只要开关关了就去 `pm enable`」——万一用户是自己手动禁用的，
我们就把它打开了。

用一个标记文件记账：

```
/data/local/tmp/eps_charge_watch.nfc     # 存在 = 这个组件是我关的
```

```sh
apply_nfc_block() {
    if [ "$ENABLE_NFC" = "1" ]; then
        [ -f "$NFC_MARK" ] && return 0          # 已经关了，不重复执行
        pm disable --user 0 "$NFC_COMP" && echo 1 > "$NFC_MARK"
    else
        [ -f "$NFC_MARK" ] || return 0          # 不是我关的，别碰
        pm enable --user 0 "$NFC_COMP" && rm -f "$NFC_MARK"
    fi
}
```

三处调用：脚本启动时一次、开关变化时一次、主循环每 60 秒一次。
最后一处是为了防 MIUI 系统更新（OTA）把组件状态重置回启用——
重置了我们就在一分钟内再关一次，不需要用户干预。

万一标记文件丢了（清了 `/data/local/tmp`、或者手动 `rm` 掉了），
组件会一直保持禁用，恢复方法：

```bash
adb shell su -c 'pm enable --user 0 com.miui.tsmclient/com.miui.tsmclient.ui.quick.DoubleClickActivity'
```

#### 8.6 开关与验证

设置页**最下面第五张卡片**（标着「彩蛋」），默认勾选，cfg 里是 `nfc_block=1/0`。

```bash
# 关掉之后
adb shell su -c 'pm list packages -d | grep tsmclient'   # 应该能查到被禁用的组件
adb shell am start -n com.miui.tsmclient/.ui.quick.DoubleClickActivity
#   Error type 3 ... does not exist

# 重新勾上之后
adb shell su -c 'dumpsys package com.miui.tsmclient | grep -A2 DoubleClickActivity'
#   enabled=true
adb shell su -c 'tail -3 /data/local/tmp/eps_charge_watch.log'
#   nfc swipe page restored
```

日志里两种状态各一行，很好认：

```
nfc swipe page blocked (com.miui.tsmclient/com.miui.tsmclient.ui.quick.DoubleClickActivity)
nfc swipe page restored
```

## 附录 C：调试命令速查

投屏音频（MiLink）相关的现场排查，按顺序看这几条就够：

```bash
# 1) 投送通道在不在：看有没有 remote submix 输出
adb shell dumpsys media.audio_flinger | grep -c AUDIO_DEVICE_OUT_REMOTE_SUBMIX

# 2) 混音里到底有没有声音：Signal power history 一栏，-45 dB 附近≈没声，-25 dB 以上≈有声
adb shell dumpsys media.audio_flinger > /sdcard/fl.txt
#   抓 txt 后搜 "Signal power history"，看最近的 dB 值

# 3) 谁在出声：活跃音轨 + UID
adb shell dumpsys media.audio_flinger | grep -E "Tracks of which|com\.|fun\.upup|com\.netease"

# 4) 模块自己的日志（Vector 模块 tag）
adb shell logcat -d -s VectorLegacyBridge | grep "\[EPS\]" | tail -30

# 5) 手动触发一次投送重建（不用去通知栏点切换）
adb shell settings put global eps_cast_rebridge 1

# 6) 改过模块后必须让 MiLink 重新加载钩子，否则还是旧逻辑
adb shell su -c "am force-stop com.milink.service"

# 7) 电视音量：当前记录值 / 上限 40
adb shell settings get global eps_tv_volume
```

省电与脚本相关的排查：

```bash
adb logcat -s EPS:*                                   # App 侧
adb shell su -c "tail -f /data/local/tmp/eps_charge_watch.log"   # 守护脚本侧
adb shell su -c "ps -A | grep eps_charge"             # 守护进程在不在
adb shell settings get system POWER_SAVE_MODE_OPEN    # 只作参考，别拿它当开关
```

## 参考

最初思路来自社区里的一个 Vector / Xposed 模块（通过注入 `system_server` 监听电量来写设置键）。
该项目改为**普通 APK + root + 直接调用 PowerSaverProvider**，
打开即触发，无需 Xposed、无需刷框架。

