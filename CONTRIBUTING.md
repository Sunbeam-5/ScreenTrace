# Contributing to ScreenTrace（屏迹）

感谢你关注并参与 **ScreenTrace（屏迹）**！本项目采用 **Apache License 2.0** 开源。

## 1. 开发环境与构建

- **JDK**: 17（或 JDK 21 运行 Gradle，字节码目标 `jvmTarget = 17`）
- **Android SDK**: `compileSdk = 34` / `targetSdk = 34` / `minSdk = 26`
- 详细环境说明、常见故障排查与真机调试指引请先阅读：[docs/开发与构建说明.md](docs/开发与构建说明.md)。

```bash
# 运行 Debug & Release 全量单元测试（无需真机）
./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest -Pksp.incremental=false --rerun-tasks

# 构建 Debug & Release APK（Release 含 R8 压缩与 lintVitalRelease）
./gradlew :app:assembleDebug :app:assembleRelease -Pksp.incremental=false
```

## 2. 项目核心约束

1. **数据口径与诚实展示**：
   - 详情见 [docs/需求文档-屏幕使用时间App.md](docs/需求文档-屏幕使用时间App.md)。
   - 无事件源时必须展示「—」等明确缺口标识，严禁将缺失数据伪造成 `0`。
2. **隐私与网络边界**：
   - 禁止引入统计、广告、崩溃上报等第三方遥测 SDK。
   - 仅在用户主动触发或显式开启配置后允许访问云同步与可选 AI 分析，且凭据必须存入 `EncryptedSharedPreferences`。
3. **测试与代码质量**：
   - 提交前须确保 Debug 与 Release 双变体单元测试 **0 fail / 0 error / 0 skip**。
   - 不要修改或删除 `reference/` 下的单测样本文件；不要向仓库提交录屏（`*.mp4`）、构建产物（`*.apk`）或签名密钥文件。

## 3. 提交 PR 流程

1. Fork 本仓库并从 `main` 拉取功能分支。
2. 保持单次 PR 聚焦单一目标，遵循 [PULL_REQUEST_TEMPLATE.md](.github/PULL_REQUEST_TEMPLATE.md) 完成自检。
3. 确认 GitHub Actions `Android CI` 双变体构建与单测全部通过。
