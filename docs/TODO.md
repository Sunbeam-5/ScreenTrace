# TODO · 当前待办（v1.2.0 活跃路线图）

> **当前基线**：`v1.1.0` 主线演进中（Room `v13`，Backup `schemaVersion = 7`）｜双变体全量单测 **130 suites / 870 tests / 0 fail / 0 err / 0 skip**。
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
- [x] **Phase 3 · 批 `14b` AI 分析（含 AI 2.0 体验升级）**：默认关闭，模式 A（纯离线复制脱敏提示词）+ 模式 B（发送前弹窗预览确认、`AiCredentials` 按配置档隔离存于 `EncryptedSharedPreferences`、`https://` 与禁重定向、`AiPromptBuilder` 零包名零事件时间戳）；`a3cd67a`/`53e92fa` 闭环复审问题后，**AI 2.0**（`b06407c`）进一步升级：① **9 大主流预设 + 3 原生协议（OpenAI 兼容 / Gemini 原生 `x-goog-api-key` 头 / Claude 原生）+ 一键拉取 `/models` + 多档位密钥隔离**；② **4 种分析视角 + 自定义偏好 + 分类构成/目标/逐日/解锁节奏等富聚合上下文**；③ **SSE 流式输出（`AiStreamAccumulator` 防跨 chunk 标签泄露 + 停止中断）+ `SimpleMarkdownText` 排版 + 思考过程折叠 + `FileAiSummaryStore` 持久化缓存（最多 30 条）**；随后在 `803d028` 闭环复审全部 7 项问题（P1-1 老密钥确定性迁移与防跨预设回退、P1-2 API Key 可见 ASCII 校验与 `Request.Builder` 异常脱敏、P1-3 流式 `onDelta` 切主线程刷新状态、P2-1 缓存键设备维度隔离、P2-2 `readBoundedUtf8Line` 有界读取、P2-3 去重缓存加载并对齐模式 A 口径、P3-1 预构建 `AnnotatedString` 与支持 `####`），完成 `M-AI2-1`～`M-AI2-3` 行为变异先红后绿、双变体 **130 suites / 870 tests / 0 fail / 0 skip** 与 Debug/Release R8 APK 构建全过。
- [ ] **Phase 4 · 批 `8b-2` Google Drive 云同步**：OAuth 2.0 PKCE + `appDataFolder` REST v3 适配器，与 WebDAV 彻底隔离容错；**前置约束（P1-1）**：锁定 Redirect URI 与 Release SHA-1 约束、维护「逻辑路径 → File ID 查询与 `PATCH` 覆盖」映射、并加 `refresh_token` 互斥刷新锁。
- [ ] **Phase 5 · 全量 UI 文案资源化与多语言（i18n）**：`res/values/` + `res/values-en/` + 应用内切换，附占位符对齐守卫测试与真机字体巡检；**前置约束（P1-2）**：明确 API 26–32 应用内切语言载体（`appcompat` 或统一 `LocaleContextWrapper`），同步覆盖 `PeriodReminderWorker` 通知与 Glance 小组件。
- [ ] **Phase 6 · `v1.2.0` 整体验收与发版收口**：`versionCode=120` / `versionName="1.2.0"`、双变体回归 + Release R8 + Redmi 真机验收 + 发布前文档收口。

---

## 常规工程检查与红线

- **Room / 备份兼容**：任何表结构变更须同步升级 Room version、编写 `Migration`、导出 `app/schemas/<id>.json` 并做全链迁移测试；备份 `schemaVersion = 7` 向后兼容。
- **双变体与变异验证**：每次提交前通过 `./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest -Pksp.incremental=false --rerun-tasks`（0 fail / 0 err / 0 skip）；新增关键规则须通过行为变异验证。
- **隐私与网络边界**：不引入账号、广告或统计 SDK；除用户配置或主动触发的云同步（HTTPS WebDAV / Google Drive）及 AI 分析外零网络请求；密钥仅存 `EncryptedSharedPreferences`。
