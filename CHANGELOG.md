# 更新日志

完整的原理、现场证据和排障步骤见 [README 第九章「投屏音频」](README.md#九投屏音频全量音频跟电视走--音量键接管--40-硬上限v110--v112)。

## v1.15（versionCode 16 / 脚本 v23）

- 新增「流量守护」（设置页「电视接管全部音频」之后，可单独开关）：
  - 没有可用 WiFi（没连上，或连上但没有互联网）持续 5 秒 → 自动打开飞行模式（只断 SIM，不关 WiFi/蓝牙；移动数据原本关着也会开）
  - 手动关飞行模式 + 移动数据真正连上网后，第一轮给 120 秒；到点仍无可用 WiFi 再次自动开飞行模式
  - 第二轮再手动放行后本轮不再自动限制；只有连上「有互联网的 WiFi」才清零两轮计数，清零时不动飞行模式
  - 每次手动打开移动数据后从 0 累计，满 20 MB 立刻 `svc data disable`（最高优先级，所有轮次都生效）；手动重开重新累计
- 守护脚本新增 `/data/local/tmp/eps_charge_watch.traffic.state`，同一次开机内守护重启会恢复轮次和已用字节；重启手机作废
- 设置页卡片显示轮次、本次移动数据用量和最近一条 `traffic:` 日志
- 离线状态机仿真 67 项全过；真机在移动数据全程为 0 的前提下验证「断 WiFi 自动飞行」和「有网 WiFi 清零」

## v1.14（versionCode 15）

- 修「暂停音乐后开游戏，电视和手机都没声」：不再重开采集，改成重建整条投送会话 ——
  调 MiLink 新投送栈的 `DeviceManager.onSelectDevice(record, 4)`：
  先选本地（拆 mirror）→ 1.2 秒 → 选电视（重建 mirror），
  日志 `rebridge start / -> local ret=0 / -> remote ret=0`，投送约 2 秒恢复
- 触发时机改成闭环：挂 `AudioRecord.read(ByteBuffer,int)` 算 PCM RMS，
  游戏在前台 + 采集在流动 + 连续 8 秒没有正常电平（≥800）才重建；
  一局最多 4 次、间隔 20 秒，声音回来就收手
  （游戏刚开的公告页本来没声音，早触发没用；这一版不再犯）
- 同一条判据顺带覆盖「播一段时间突然断回手机、两边都没声」：电平掉下去 8 秒自动重建
- 更正上一版的错判：当时测到的 −45 dB 是在游戏开场公告页（本来没声音）测的；
  点进遇境后混音电平是 −25 ~ −35 dB、WiFi 上行约 300 kbps，手机侧一直正常，
  卡住的是电视端播放器
- 补上 `runDownTimer` 拦截的长测：26 分钟纯游戏投送、无媒体会话，投送一次没断
- 新增调试键 `eps_cast_rebridge`（手动重连一次）、`eps_game_rebridge`（置 0 回退旧逻辑）
- README 第十四章补三条局限：14.1 暂停后进游戏（v1.14 起自动重连）、
  14.2 重连后电视只有声音没有封面（退时钟屏保，电视端行为）、14.3 电视端 100~300 ms 延迟

## v1.13（versionCode 14）

- 修「电视音量被拉到 6~9%、两边一起没声」：加静音守卫（建采集后 3 秒不下发音量）
  + 电视回声抑制（3 秒内同值丢弃）+ 建采集后刷新一次媒体音量
- 重开采集绕开编码器：只对 `mMic` 的 AudioRecord 做 stop → 220ms → start，
  并下发 `audio_game_sound_mode_switch=off`；pause/resume 方案会打崩 `:audio` 进程，已弃用
- 看门狗发现新的 `USAGE_GAME` UID 时延迟 3 秒自动重挂一次（同 UID 15 秒内不重复）
- 新增调试键 `settings put global eps_audio_repair 1`
- 更正文档：v1.11/v1.12 的「重挂」在真机上是空操作，bug ① 未修好；
  实测数据、已排除项写进 README 9.3

## v1.12（versionCode 13）

- 投屏建立时把电视音量拉到记住的值：默认 10%，硬上限 40%
- 电视端把音量调超 40% 时立即下发 40% 压回并记住
- 音量键每按一下都能动 1%（按手机当前档位四舍五入，不再被 MiLink 的截断吃掉）
- 双向同步防回环窗口 1.5 秒 + 同值 2.5 秒去重
- 重挂混音失败自动重试一次（修录制器初始化期的 NPE）
- README 新增第九章：全量音频 / 两个 bug 的根因与修法 / 已知限制

## v1.11（versionCode 12）

- 修 bug ②：hook `runDownTimer()`，跳过「无媒体会话 10 分钟」的 `CountDownTimer`，
  游戏不会再播一会儿就被断回手机
- 修 bug ①：新增 `EPS-AudioWatchdog`，新播放器出现时重新 detach/attach 混音规则
  （等价于手动切一次「手机 → 电视」）
- 音量键接管扩到整场投屏（`MicRecorder.prepare()` / `release()`）
- 电视端音量回写手机媒体音量，两条音量条同值

## v1.10（versionCode 11）

- 飞行模式只断 SIM，WiFi / 蓝牙 / 投屏保持
- 全量音频投送：usage 规则补 MEDIA / GAME / UNKNOWN，UID 数组换成全部已安装 + 系统 UID
- 音量键 → 电视音量（`LocalVolumeChange` → `CmdSessionControl.setVolume`）
- 设置页新增「投屏音频」开关组

## v1.9（versionCode 10 / 脚本 v20）

- 彩蛋：屏蔽 NFC 刷卡弹窗；卸载即自毁
