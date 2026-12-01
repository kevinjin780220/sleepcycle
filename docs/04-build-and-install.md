# 构建与安装指南

## 支持范围

- 最低系统：Android 10（API 29）。
- 当前 compileSdk / targetSdk：35；发布前根据 Google Play 当时政策更新 targetSdk。
- 构建需要 JDK 17、Android SDK（含 API 35）和 Gradle 8.13。
- Android Studio 不是必需项；可用已安装的 Gradle 和 SDK 构建。Android Studio 可用于模拟器、Logcat 和可视化排错。

## 构建 APK

在项目根目录执行：

```powershell
gradle assembleDebug --console=plain
```

APK 路径：

```text
app/build/outputs/apk/debug/app-debug.apk
```

这是调试版 APK，不是签名发布版。正式分发前还需要创建并妥善保管发布签名密钥，再构建 release APK/AAB。

## 安装到手机

1. 将 `app-debug.apk` 复制到 Android 手机并打开安装；或用 USB 调试与 ADB 安装。
2. 更新已有版本时，确保是同一项目的调试签名；如系统提示冲突，先确认是否更换了签名密钥，不要直接清除数据，以免丢失本地记录和声音片段。
3. 监测时允许麦克风权限和通知权限；若使用闹铃，保持通知权限开启。
4. 在系统音量设置中检查闹钟音量；测试时暂时关闭勿扰模式。
5. 部分厂商会限制后台运行。首次整夜监测前，按手机系统提示允许安睡在后台运行，并保持手机有足够电量。

可用 ADB 安装：

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

确认设备连接：

```powershell
adb devices -l
```

## 更新版本

当前项目版本：`0.6.0`（versionCode `6`）。每次提供可覆盖安装的新 APK 时应递增 versionCode。项目使用 `applicationId = com.sleepcycle.app`。

## 常见排查

- **闹铃没有声音**：检查“安睡”的通知权限、闹铃通知渠道、系统闹钟音量和勿扰模式；固定闹铃不需要夜间监测服务持续运行。
- **监测锁屏后停止**：检查常驻监测通知是否仍在，检查系统电池优化/自启动限制，并查看应用内的监测中断提示。
- **声音事件不增加**：确认设置中声音监测已开启，监测时屏幕顶部的麦克风隐私指示正常；可近距离说话观察输入音量变化。
- **桌面图标仍旧**：安装新版本后重启桌面或手机，以刷新启动器图标缓存。

