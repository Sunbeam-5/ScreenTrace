<div align="center">

# 屏迹 · ScreenTrace

**把 Android 的屏幕使用时间，还给自己**

本地统计 · 无需账号 · 无广告 · 可选端到端加密云备份

[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![License](https://img.shields.io/github/license/Sunbeam-5/ScreenTrace?color=0877d2)](LICENSE)
[![Stars](https://img.shields.io/github/stars/Sunbeam-5/ScreenTrace?style=social)](https://github.com/Sunbeam-5/ScreenTrace/stargazers)

<p align="center">
  <img src="docs/assets/screenshots/home.png" width="28%" alt="今日" />
  <img src="docs/assets/screenshots/stats.png" width="28%" alt="统计" />
  <img src="docs/assets/screenshots/calendar.png" width="28%" alt="日历" />
</p>

</div>

## 简介

屏迹是一款开源、本地优先的 Android 屏幕使用时间统计应用。它通过 [Shizuku](https://shizuku.rikka.app/)
读取系统的 `usagestats` 数据，在本地解析、逐日累积，把每天用了多久、一周趋势、高频应用、解锁与通知分布清晰呈现出来。

所有统计与事件明细都保存在你的设备本地，没有账号系统、没有广告或第三方埋点 SDK，且已关闭 Android 系统自动云备份。系统自带的屏幕使用时间在部分机型上只能回看几天，还会因为系统事件缓冲滚动过期而越看越少——屏迹把每次观测到的亮屏区间按设备来源入库取并集，用得越久历史越完整。

## 核心功能（v1.2.0）

- **今日概览** —— 目标双层进度圆环、实时使用时长、解锁次数、通知打扰、应用构成与日间/夜间占比
- **趋势统计** —— 近 7 天 / 近 30 天柱状图（Top 3 与今日构成严格一致）、时段分布、最久与最少的一天、周期对比与占用时钟时长
- **日历热力图与周期总结** —— 月视图与年视图热力图、自研带记录圆点日期选择器、自定义「低于 x 小时」阈值、周/月/年总结与实时预览长图分享
- **下钻明细与排除管理** —— 解锁详情、通知（打扰/已查看）双指标详情、单应用详情页、自定义应用分类（最多 20 项）与统计排除名单
- **桌面小组件与本地提醒** —— Glance 2×2 / 4×2 响应式小组件；支持自定义触发时刻、测试通知与补投重试的周/月总结提醒，以及 Shizuku 掉线提醒（含夜间 22:00–08:00 免打扰顺延）
- **主题与视觉** —— 九套预设主题 × 日夜三态 × 动态取色 × 自定义种子色 × 自定义壁纸（先裁切后应用与调参）、自适应品牌图标与 Android 12+ 启动屏
- **屏迹助手与可选 AI 分析** —— 全屏对话式「屏迹助手」，离线状态下基于本地数据库即时回答 7 类高频查询；可选接入 OpenAI / Anthropic / Gemini 兼容 BYOK 接口（默认关闭、密钥独立加密、首次联网弹窗预览确认、零包名零事件时间戳、流式剥离 `<think>` 等推理标签）
- **中英双语（i18n）** —— 支持简体中文（默认）与 English，提供应用内「跟随系统 / 简体中文 / English」实时切换，界面、后台通知与 Glance 桌面小组件语言同步
- **数据自持与加密云同步** —— 本地 JSON 完整备份 / 按区间单文件 CSV ZIP 导出、App 内 JSON 核验与原子恢复；支持坚果云等主流 **HTTPS WebDAV** 与 **Google Drive 隐藏应用数据区（`appDataFolder`，零 GMS 纯 OAuth 2.0 PKCE）** 双后端独立隔离同步，均支持独立 **PBKDF2-HMAC-SHA256（60 万次迭代）+ AES-256-GCM** 端到端加密（兼容历史明文备份，支持本地直接解密恢复）

## 安装

- 前往 [GitHub Releases](https://github.com/Sunbeam-5/ScreenTrace/releases) 下载最新正式 APK，并可对照 `SHA256SUMS.txt` 校验文件完整性；也支持通过 [Obtainium](https://github.com/ImranR98/Obtainium) 订阅本仓库自动更新。
- 首次启动推荐安装并授权 [Shizuku](https://shizuku.rikka.app/)（未授权时自动降级到系统 `UsageStatsManager`，仅统计应用级时长并在诊断页如实标注）。
- 系统要求：**Android 8.0（API 26）及以上**。

## 从源码构建

需要 JDK 17 与 Android SDK Platform 34：

```bash
git clone https://github.com/Sunbeam-5/ScreenTrace.git
cd ScreenTrace
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

运行全量单元测试（Debug / Release 双变体均包含 139 个测试类、918 条 JVM/Robolectric 用例，无需真机）：

```bash
./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest -Pksp.incremental=false
```

构建 Release 包（含 R8 代码与资源压缩；签名配置方式见 [开发与构建说明](docs/开发与构建说明.md)）：

```bash
./gradlew :app:assembleRelease -Pksp.incremental=false
```

## 权限与隐私透明

- `PACKAGE_USAGE_STATS`：降级通道读取应用前台时长与时段分布。
- `Shizuku`（可选主通道）：本地读取系统屏幕会话与解锁/通知事件以提升统计完整度，不申请 root。
- `QUERY_ALL_PACKAGES`：仅用于将系统包名解析为可读的应用名称与图标，不离开本机。
- `POST_NOTIFICATIONS`：仅在用户主动开启周期总结提醒或 Shizuku 掉线提醒后使用。
- `INTERNET`：仅在用户主动配置 HTTPS WebDAV / Google Drive（`appDataFolder`）同步或手动触发 AI 分析（发送前弹窗预览确认）时直连用户指定接口；未配置时零网络请求。

应用内「设置 → 关于与诊断 → 查看隐私政策」可随时离线查阅完整说明。

## 关于数据口径

- **来源与降级**：主通道通过 Shizuku 解析 `dumpsys usagestats`（checkin + 明文双形态）；降级通道走 `UsageStatsManager` 且不伪造解锁/通知为 0。
- **「—」不是 0**：缺少事件源时显示「—」，与真实 0 次严格区分。
- **应用时长之和可能大于总时长**：包含分屏、画中画与并行前台窗口。

更多口径与工程细节见 [需求文档](docs/需求文档-屏幕使用时间App.md) 与 [变更日志](CHANGELOG.md)。

## 致谢

- [Shizuku](https://github.com/RikkaApps/Shizuku) —— 免 root 访问系统数据
- [nsh07/Tomato](https://github.com/nsh07/Tomato) 与 fushi —— 界面与交互设计参考（未复制源码）
- [Jetpack Compose](https://developer.android.com/jetpack/compose)、[Room](https://developer.android.com/training/data-storage/room)、[Glance](https://developer.android.com/develop/ui/compose/glance)、[Robolectric](https://robolectric.org/) —— 基础设施与测试框架

## License

[Apache License 2.0](LICENSE) © 2026 Sunbeam-5
