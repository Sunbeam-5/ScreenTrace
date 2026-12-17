# TODO · 当前待办（v1.2.0 活跃路线图）

> **当前基线**：`v1.1.0` 主线演进中（Room `v13`，Backup `schemaVersion = 7`）｜双变体全量单测 **137 suites / 908 tests / 0 fail / 0 err / 0 skip**。
>
> **历史归档说明**：`v1.0.0` ~ `v1.1.0` 期间的历史评审记录（`CODE_REVIEW.md`）、阶段交付说明（`WRAPUP.md`）、`CR-30-*` 专项审计/实验文档与 `docs/CR-30-A3-实验补证/` 大体积二进制已完整归档至 Google Drive `ScreenTrace-Workspace/archive/`（`ScreenTrace-HistoricalDocs-36da488.zip` & `ScreenTrace-CR30-A3-Evidence-36da488.zip`）与仓库外全量 Git bundle，仓库主线仅保留活跃常青文档。

---

## v1.2.0 实施计划（Phase 0–6）

> **锁定范围与方案决策（2026-12-15 负责人拍板，明确排除 `TD-10` 上架 Play / F-Droid 渠道合规）**：
> - **A1（Google Drive OAuth）**：纯 OAuth 2.0 PKCE（Custom Tabs + OkHttp，不依赖 GMS，支持自带/配置 Client ID）。
> - **A2（Google Drive 存储位置）**：仅存隐藏应用数据区 `appDataFolder`（`drive.appdata` scope，不出现在网盘文件列表里）。
> - **A3（多语言 i18n）**：简体中文 + English；`res/values/` 保留简体中文 + `res/values-en/` 英文 + 应用内语言切换。
> - **A4（AI 分析 `14b`）**：模式 A（纯离线复制匿名 Prompt）+ 模式 B（OpenAI 兼容 BYOK，发送前弹窗预览确认）均实现，并严格清洗 `<think>` / `<thinking>` / `<thought>` / `<reasoning>` 等推理/控制标签与未闭合块及 `reasoning_content`，避免推理标签截断或阻塞展示。

- [x] **Phase 0 · 基线锁定与文档同步**：确认双变体 **123 suites / 829 tests / 0 fail / 0 skip**；同步 `TODO.md` 与 `README.md`（升至 `v1.1.0` 并移除已下线 HTML 导出描述）。
- [x] **Phase 1A · `TD-06` 拆解 `BackupRepository`**：抽离 `BackupSourceRows`（129 行）/ `BackupExporter`（357 行）/ `BackupRestorer`（605 行），`BackupRepository` 收敛为 137 行薄门面，双变体 **123 suites / 829 tests / 0 fail** 与 Debug/Release APK 构建全绿。
- [x] **Phase 1B · `TD-05` 拆解 `AppViewModel`**：`AppViewModel.kt`（2,752 → 1,551 行）拆分为 `AppViewModelTypes.kt`（163 行）/ `WallpaperController.kt`（203 行）/ `ReminderController.kt`（207 行）/ `BackupSyncController.kt`（398 行）/ `CategoryExclusionController.kt`（240 行）/ `PullDiagnosticsController.kt`（289 行）/ `PosterDataBuilder.kt`（178 行），并在 `SyncBackend.kt`（10 行）/`AppContainer` 预留 P1-1 多云后端路由隔离边界（`AppViewModelSyncBackendTest` `M_TD5_1~M_TD5_3` 先红后绿）；双变体 **124 suites / 832 tests / 0 fail** 与 Debug/Release APK 构建全绿（`c645bf6`）。
- [x] **Phase 2 · Room `v12 → v13` 索引补齐 + 冷启动重建后台化**：升级 `ScreenTraceDatabase` 至 `v13`（导出 `13.json`，`MIGRATION_12_13` 补齐 `app_usage(pkg, date)` / `pull_log(sourceDeviceId, ok, pulledAt)` / `unlock_event(sourceDeviceId, occurredAtMs)` / `notification_event(sourceDeviceId, occurredAtMs)` 4 个复合索引，覆盖 `v1→v13` 与 `v12→v13` `EXPLAIN QUERY PLAN` 命中验证）；落地 `EXISTS` 轻量预检 + `StartupMaintenance`（异步错峰 1.5s、与 `PullCoordinator` 共享 `dbWriteMutex` 互斥门闩、仅实际写库后自增 `mutationVersion` 通知 `AppViewModel` 重载）+ `BackupRestorer.mergeAccumulate` 前置幂等归档 + `AppViewModel.handleDeviceSwitched` 改用 `todayProvider()`（P2-3）；完成 3 组行为变异（索引 / 刷新信号 / `mergeAccumulate` 归档）先红后绿、双变体 **125 suites / 839 tests / 0 fail** 与 Debug/Release R8 APK 构建全过（`72aab91`；已于 vivo V2352A Android 16 实机完成 `v12 → v13` 无损在位升级、`EXPLAIN QUERY PLAN` 4 索引命中与 Shizuku 刷新复验；Redmi 待连接后顺手复查）。
- [x] **Phase 3 · 批 `14b` AI 分析（含 AI 2.0 与「屏迹助手」对话式重构）**：默认关闭，支持多预设/三协议 + 按档位密钥隔离（`EncryptedSharedPreferences`）+ `https://` 与禁重定向 + 零包名零事件时间戳；`803d028` 闭环首轮 7 项复审问题后，进一步落地全屏对话式 **「屏迹助手」（`AssistantScreen`）**：① **入口与流线重构**：主顶栏「切换设备」改为「助手」（经 `ContainerTransform` 进全屏对话页），「切换设备与多设备合并」迁入「设置 → 导出与备份」分组（保留完整设备面板/摘要/切换/合并能力），`PeriodScreen` 移除孤立「复制 AI 提示词」按钮及大卡片、收敛为一行「让助手解读这份周报/月报/年报 →」直达助手；② **双模式引擎**：未接 AI 时由 `LocalAssistantEngine` 纯离线直查本地 Room 仓库即时回答 7 类高频查询（总时长对比 / 目标余额 / Top 应用与分类 / 指定应用与别名 / 解锁与通知且严格恪守 `hasEventSource` 不画假 0 / 夜间 23:00–04:59 / 周趋势），规则外友好引导并保留轻量「复制脱敏 Prompt」退路；联网模式由 `AssistantContextBuilder` + `AiProvider.chatStream` 单次拼装精简快照与近 6 条历史流式直出（禁多轮 Tool-calling 循环），首次联网弹一次数据外发说明与脱敏预览确认、顶栏随时可查数据范围；③ **`AiResponseSanitizer` 加固**：支持大小写/嵌套/未闭合/孤立 `<think>` 及 `<tool_call>` / `<function_call>` / `<invoke>` / `<minimax:tool_call>` 等 XML 控制块流式缓冲与终态剥离；完成 `M-ASST-1`～`M-ASST-3` 行为变异先红后绿，并闭环 `ac36979` 复审全部 P2 项（P2-1 Gemini 多轮 `user`/`model` 严格交替规范化、P2-2 离线含应用名历史不穿透脱敏联网、P2-3 流式 40ms 刷新节流与接近底部才随流滚底、P2-4 `openPreviewInternal` 协程取消保护与 `openWithPeriod` 中断重发）及 vivo V2352A 实机全链路验收暴露项（补全 `AppNav.detailOf(AppPage.Assistant)`、同步 `AppBreakdownMath.reconcileToScreenCap` 口径一致、`LazyColumn` 底部锚点滚底、`MainActivity` `adjustResize` + `WindowInsets.navigationBars.union(WindowInsets.ime)` 防键盘顶飞顶栏、弹窗 `containerColor = panelSurface` 防壁纸透字、`LocalAssistantEngine` 兼容周期总结直达与`本年`口径）；最终通过双变体 **133 suites / 888 tests / 0 fail / 0 skip**、Debug/Release R8 APK 构建与 vivo V2352A（Android 16）全链路零崩溃实机验收，可进入 Phase 4（Google Drive 云同步）。
- [x] **Phase 4 · 批 `8b-2` Google Drive 云同步**：落地零 GMS / 零 `androidx.browser` 纯 OAuth 2.0 PKCE（`S256` + `state` 常量时间防 CSRF + 固定回调 `com.screentrace.app:/oauth2redirect` + `GoogleDriveAuthActivity`）与 `appDataFolder` REST v3 适配器（`GoogleDriveProvider`，逻辑路径 → Drive File ID 缓存、`PATCH ?uploadType=media` 原地覆盖与同名重复副本清理、`POST ?uploadType=multipart` 新建、`nextPageToken` 分页、401 单飞刷新重试）；在 `SyncCredentials`（独立 `googleDrivePassphrase` 与 `clearGoogleDrive()` 隔离）/ `SettingsStore` / `SyncManager` / `AutoSyncScheduler` / `DeviceOperations` / `BackupSyncController` 六层彻底隔离 WebDAV 与 Google Drive，并在 `CloudSyncScreen`（`GoogleDriveSyncGroup`）与 `DevicePanel` 接入双后端切换；完成 `M-GD-1`～`M-GD-3` 行为变异先红后绿、`logic-lens` 并发代际防护（`authGeneration`）与外部复审全项闭环（`P1-1` 延迟消费挂起会话防恶意 Intent 阻断、`P1-2` `failedToken` 并发 401 单飞刷新、`P2-1`～`P2-4` Manifest / `Channel` / `call.cancel()` / 响应体上限与脱敏、`P3-1` 仅连 Drive 默认后端）；最终通过双变体 **137 suites / 908 tests / 0 fail / 0 err / 0 skip** 与 Debug/Release R8 APK 构建（`9a1d308`；待 vivo V2352A 空闲后补做实机冒烟）。
- [ ] **Phase 5 · 全量 UI 文案资源化与多语言（i18n）**：`res/values/` + `res/values-en/` + 应用内切换，附占位符对齐守卫测试与真机字体巡检；**前置约束（P1-2）**：明确 API 26–32 应用内切语言载体（`appcompat` 或统一 `LocaleContextWrapper`），同步覆盖 `PeriodReminderWorker` 通知与 Glance 小组件。
- [ ] **Phase 6 · `v1.2.0` 整体验收与发版收口**：`versionCode=120` / `versionName="1.2.0"`、双变体回归 + Release R8 + Redmi 真机验收 + 发布前文档收口。

---

## 常规工程检查与红线

- **Room / 备份兼容**：任何表结构变更须同步升级 Room version、编写 `Migration`、导出 `app/schemas/<id>.json` 并做全链迁移测试；备份 `schemaVersion = 7` 向后兼容。
- **双变体与变异验证**：每次提交前通过 `./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest -Pksp.incremental=false --rerun-tasks`（0 fail / 0 err / 0 skip）；新增关键规则须通过行为变异验证。
- **隐私与网络边界**：不引入账号、广告或统计 SDK；除用户配置或主动触发的云同步（HTTPS WebDAV / Google Drive）及 AI 分析外零网络请求；密钥仅存 `EncryptedSharedPreferences`。
