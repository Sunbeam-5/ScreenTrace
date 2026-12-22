# CLAUDE.md · ScreenTrace（屏迹）项目交接指令

> 面向 AI 编程助手的项目级开发规范；数据口径与核心功能边界以 [docs/需求文档-屏幕使用时间App.md](docs/需求文档-屏幕使用时间App.md) 为准。

## 1. 项目与构建
- 路径：`E:\project\ScreenTrace`，包名：`com.screentrace.app`；Kotlin 1.9.24 + Jetpack Compose（BOM 2024.06.00）+ Room 2.6.1 + DataStore + WorkManager + Glance 1.1.0。
- 编译环境：`compileSdk = 34` / `targetSdk = 34` / `minSdk = 26`，`jvmTarget = "17"`（Gradle 8.7 可运行于 JDK 17 或 `C:\Users\Administrator\.jdks\jbr-21.0.11`）。
- 当前主线基线（**2026-12-22**）：`v1.2.0` 本地收口待审阅（`versionCode = 120` / Room `v13` / Backup `schemaVersion = 7`），Debug & Release 双变体单测 **139 suites / 918 tests / 0 fail / 0 err / 0 skip**。

## 2. 先读什么
1. [docs/需求文档-屏幕使用时间App.md](docs/需求文档-屏幕使用时间App.md) —— 数据口径、UI 规范与验收标准。
2. [docs/TODO.md](docs/TODO.md) —— `v1.2.0` 活跃路线图与当前进度唯一来源。
3. [docs/开发与构建说明.md](docs/开发与构建说明.md) —— 本地环境、签名、真机调试与数据口径速查。
4. [docs/TECH-DEBT-全项目工程审计登记.md](docs/TECH-DEBT-全项目工程审计登记.md) —— 工程技术债台账。

## 3. 硬性纪律
- **文档与测试先行**：功能/口径修改先对齐文档再改代码；关键逻辑新增单元测试并通过行为变异验证（改坏实现必须变红，随后逐字节还原）。
- **真机设备隔离**：默认仅操作 Redmi（`-s GAQOHMNFQWFUPBQO`）；所有 `adb` 命令必须显式带 `-s`。
- **禁止污染仓库**：
  - 严禁运行 `git add -A`；严禁提交 `.workbuddy/`、`.smoke*/`、`*.mp4`、`*.apk`、`local.properties`、`*.jks`、`keystore.properties`。
  - `reference/` 下的 4 个脱敏测试样本（`sample-checkin.txt`、`sample-human.txt`、`sample-hyperos-checkin.txt`、`sample-hyperos-human.txt`）被单测直接读取，严禁删除或移动路径。
  - 严禁在未同步升级 `Migration` 与 `app/schemas/` 的情况下修改 Room `@Entity`。
- **不要用 `git checkout --` 暴力丢弃工作区改动**；分笔提交实现、测试与文档。

## 4. Compose 与状态管理红线
- 单插槽容器（`Crossfade` / `AnimatedContent` / `Box`）包多根节点页面时，必须先包 `Column`。
- **禁止用整页 `Crossfade` / `AnimatedContent` 做数据切换过渡**（会重建子树并重播入场动画导致闪帧）；数据过渡仅在叶子节点数值/柱高进行。
- 数字与单位必须在同一 `Text`（`AnnotatedString` + `tnum` 等宽数字）中渲染。
- 二级页转场使用 `ContainerTransformOverlay`，覆盖层内不向下传 `LocalContainerTransformState`。
- `HorizontalPager` + `TabRouteCoordinator` 为底部 Tab 路由唯一写入口，`TabScrollGuard` 严格校验代际所有权。
- 禁用 `android.widget.Toast`，统一走应用内单槽提示反馈条（`NoticeFeedbackPolicy`）。

## 5. 常用验证命令
```powershell
$env:JAVA_HOME = "C:\Users\Administrator\.jdks\jbr-21.0.11"
.\gradlew.bat :app:testDebugUnitTest :app:testReleaseUnitTest "-Pksp.incremental=false" --rerun-tasks
.\gradlew.bat :app:assembleDebug :app:assembleRelease "-Pksp.incremental=false"
adb -s GAQOHMNFQWFUPBQO install -r app/build/outputs/apk/debug/app-debug.apk
```
- 动画录屏抽帧验证脚本：`scripts/capture_anim.py`、`scripts/patrol_themes.py`。
- KSP 增量缓存可能陈旧：变异验证前后务必携带 `"-Pksp.incremental=false"` 并清理陈旧测试 XML。
