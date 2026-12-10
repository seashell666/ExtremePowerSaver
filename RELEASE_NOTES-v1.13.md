# v1.13（versionCode 14）

## 这一版修了什么

**电视音量被拉到 6~9%、两头一起没声**

MiLink 每次建立采集都会先把手机媒体静音、1 秒后再恢复。这个「静音 → 恢复」以前被当成一次真实的音量变化镜像给了电视，日志能抓到 `phone volume 9 -> TV 9`，紧接着电视又回写 `TV volume 9% -> phone index 13/150`，两边一起往下掉。v1.13 三道闸：

- 静音守卫：`MicRecorder.prepare()` / `startCapture()` 之后 3 秒内的音量变化不下发（`volume 23 ignored (mute guard)`）
- 电视回声抑制：3 秒内收到的相同百分比直接丢弃
- 建采集后刷新一次媒体音量：`adjustStreamVolume(±1)` → 写回原值（`media volume refreshed at 25/150 (cast start)`）

**重开采集不再打崩投送**

第一版用 `MicRecorder.pause()/resume()`，实测把 `com.milink.service:audio` 打崩（`MediaCodec` `0xfffffff3`）。改成只对 `mMic` 那条 REMOTE_SUBMIX 的 `AudioRecord` 做 `stop()` → 220ms → `startRecording()`，再下发 `audio_game_sound_mode_switch=off`，不再碰编码器。

**游戏冷启动自动重挂**

看门狗发现新的 `USAGE_GAME` UID 时延迟 3 秒触发一次重挂，同一 UID 15 秒内不重复。手动调试键：`settings put global eps_audio_repair 1`。

## 还没修好的（说清楚，不糊弄）

**光遇在投屏在线时冷启动，自己往混音里送数字静音。** 实测该时刻 remote submix 输出电平 −44 ~ −50 dB（同一时刻放音乐是 −13.7 dB），而光遇自己的音轨仍在写帧（`FrmRdy 4104`、`underruns 0`）。采集链路本身没衰减：混音 gain 0 dB、`volume_music_remote_submix = 149~150/150`、`STREAM_MUSIC` 未静音、杀掉 MusicFree 释放焦点后依旧 −45 dB。

已验证无效：`AudioRecord` stop/start 重开采集、`keyevent 164` 静音环、`audio_game_sound_mode_switch=off`、音量 ±1 刷新、灭屏亮屏一轮。

唯一有效的是真实换一次输出设备（「手机 → 电视」）。要把这一步自动化，得让 submix 设备消失再回来（框架层 unregister / re-register 音频策略），还没实现、也没验证会不会把推流弄断，所以这一版不动它。

另外更正 v1.11/v1.12 文档里的错误结论：`miui.media.MiuiAudioPlaybackRecorder` 的 `createRecorder` / `updateUid` 在 ROM 里直接抛 `UnsupportedOperationException`，`MicRecorder$1.stopCapture` 是空实现 —— 当时的「重挂」在真机上是空操作。

## 安装

```bash
adb push ExtremePowerSaver-v1.13.apk /data/local/tmp/eps.apk
adb shell su -c "pm install -r -t /data/local/tmp/eps.apk"
```

覆盖安装即可升级（debug 签名）。装完需要在 Vector / LSPosed 里重新加载模块，或者重启一次手机。

SHA256：
`aeff4c08f19671425db79b5910eca5f8bd1a546bd514e04e530fba85e456323e`
