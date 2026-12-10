# 更新日志

完整的原理、现场证据和排障步骤见 [README 第九章「投屏音频」](README.md#九投屏音频全量音频跟电视走--音量键接管--40-硬上限v110--v112)。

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
