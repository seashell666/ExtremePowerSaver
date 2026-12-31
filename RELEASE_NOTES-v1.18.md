# ExtremePowerSaver v1.18

## 这一版改什么

修复设置页进入时「红底 → 淡出 → 黑屏约 0.4 秒 → 再出界面」的问题。

- **WebView 初始背景改为透明**：v1.17 用 `setBackgroundResource` 给 WebView 设加载底图，但 WebView 原生渲染层不认 View 的 drawable，首帧前会盖出不透明黑底；改为透明后直接透出窗口的加载底色
- **加载底色与页面像素级一致**：`bg_settings_loading` 改为按页面 `.app-bg` CSS 公式生成的 540×1200 位图（四段红底渐变 + 椭圆径向白色高光 + 底部暗化），Splash、加载、页面三处红底一致
- **消除早期暗红闪一下**：移动端 `html,body` 底色从 `#B01605` 改成同一套渐变，避免 `.app-bg` 出图前短暂闪暗红

## 实测（小米 11 / M2011K2C，MIUI 14，Android 13）

- 30fps 录屏逐帧检查：v1.17 有 5 帧渐暗 + 12 帧纯黑（约 0.4 秒），随后才出页面
- v1.18 连续两次按快捷方式路径启动：**无纯黑帧、无暗红跳变**，红底连续保持到内容入场
- 进入后的状态栏 / 页面顶部接缝取色仍连续

## 已知说明

- 设置页界面以外的功能逻辑与守护脚本（v23）保持不变
- 其余说明继承 v1.17

## 升级

```bash
adb push ExtremePowerSaver-v1.18.apk /data/local/tmp/eps.apk
adb shell su -c "pm install -r -d /data/local/tmp/eps.apk"
```

覆盖安装即可，原有开关与命令设置保留。

文件：`ExtremePowerSaver-v1.18.apk`（11 725 825 字节，sha256 `e417e86ed1e23bf15cd9e7a8a04e9da287735af01fd605d413e0138912e4ab26`）
