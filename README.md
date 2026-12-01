# 安睡 Android 应用

安睡是使用 Kotlin 和 Jetpack Compose 开发的 Android 原生睡眠监测应用。当前版本为 0.6.0。功能和算法状态以项目文档为准。

## 项目文档

- [产品需求与版本计划](docs/01-product-requirements.md)
- [功能、算法与隐私说明](docs/02-features-algorithm-privacy.md)
- [测试与验收记录](docs/03-test-and-acceptance.md)
- [构建与安装指南](docs/04-build-and-install.md)

## 快速构建

需要 JDK 17、Android SDK API 35 和 Gradle 8.13。在项目根目录运行：

```powershell
gradle assembleDebug --console=plain
```

APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。当前调试 APK 最低支持 Android 10（API 29）。
