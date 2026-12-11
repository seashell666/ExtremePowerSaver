# ExtremePowerSaver v1.14

## 这一版修什么

**「MusicFree 放歌 → 暂停 → 打开光遇 → 电视和手机都没声，必须手动切一次手机/电视」**

上一版把原因判断错了：当时测到的 −45 dB「数字静音」是在游戏开场公告页（右侧三角按钮**之前**）测的，那一页本来就没有声音。
点进遇境后同一条混音的电平是 −25 ~ −35 dB、WiFi 上行约 300 kbps —— 手机侧的采集和上传一直是好的，
卡住的是**电视那一端的播放器**：音乐暂停后它停在「没有会话」的状态，新音频进来它不放，
只有把整条投送会话拆掉重开才会恢复。用户手动切「手机 → 电视」做的就是这个动作。

v1.14 改成**闭环自动重建**：

- 挂住 MiLink 采集用的 `AudioRecord.read(ByteBuffer, int)`，每块 PCM 算 RMS；
- 游戏（`USAGE_GAME`）在前台、采集在流动、连续 6 秒没有任何信号（RMS < 80）时，
  调 MiLink 新投送栈的 `DeviceManager.onSelectDevice(record, 4)`：先选本地（拆 mirror）→ 1.2 秒 → 选电视（重建 mirror）；
- 一局游戏最多重试 3 次、两次之间至少隔 25 秒；声音一回来就收手，不再拆会话。

同一条判据也覆盖「播一段时间突然断回手机、两边都没声」：电平掉下去 6 秒自动重建。

## 实测

2026-12-11 真机（小米 11 / M2011K2C，MIUI 14，Android 13，root + Vector）：

1. MusicFree 播放「镜花水月」→ 投送到电视（电视音量 7%）；
2. `cmd media_session dispatch pause` 暂停；
3. `am force-stop com.netease.sky` 杀进程 → 重新启动 → 停在更新公告页 → 点右侧三角进遇境；
4. 日志：`game uids=10657 rms=0 ... game audio stuck (attempt 1) -> rebridge cast` → `rebridge -> local ret=0` / `-> remote ret=0`；
5. 之后电平 311 → 759 → 930，`healthyAgo=0`，不再重复重建；
6. 用户确认：**电视有光遇的声音**，全程没有手动切换设备。

另外补了 `runDownTimer()` 拦截的长测：19:33 ~ 19:59 共 26 分钟纯游戏投送、无媒体会话，
每 45 秒采样一次，`submix=yes` 全程为真、电平 −25 ~ −45 dB、电视音量稳定 10%，投送一次没断。

## 已知局限（README 第十四章）

- **14.1** 暂停音乐后进非媒体 App（光遇等）电视不出声 —— v1.14 起自动重连（上面那套闭环）；
- **14.2** 重连后电视只有声音、**不显示封面**，会退回时钟屏保 —— 游戏没有 MediaSession 元数据，
  电视拿不到 now-playing，属于电视端行为，手机侧补不出来；
- **14.3** 电视端比手机晚 **100 ~ 300 ms** —— MiLink 采集/编码/局域网/解码链路延迟，与家里 WiFi 无关，APK 层改不了。

## 升级

```bash
adb push ExtremePowerSaver-v1.14.apk /data/local/tmp/eps.apk
adb shell su -c "pm install -r -d /data/local/tmp/eps.apk"
adb shell su -c "am force-stop com.milink.service"   # 让 MiLink 重新加载钩子
```

装完在 Vector 里确认模块已启用；改过模块后必须 `am force-stop com.milink.service`，否则钩子还是旧的。

文件：`ExtremePowerSaver-v1.14.apk`（11 685 918 字节，sha256 `5ab1f5720eda4f5705c95c5f89eb1b8df71b2573eb96582ce89c4700b67c0eef`）
