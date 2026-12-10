# 更新日志

完整的原理、现场证据和排障步骤见 [README 第九章「投屏音频」](README.md#九投屏音频全量音频跟电视走--音量键接管--40-硬上限v110--v112)。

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
