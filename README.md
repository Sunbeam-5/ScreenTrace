<div align="center">

# 屏迹 · ScreenTrace

**把 Android 的屏幕使用时间，还给自己**

本地优先 · 零账号广告 · 中英双语 · 可选端到端加密云备份

[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![Release](https://img.shields.io/badge/Release-v1.2.0-0D9488)](https://github.com/Sunbeam-5/ScreenTrace/releases/tag/v1.2.0)
[![License](https://img.shields.io/github/license/Sunbeam-5/ScreenTrace?color=0877d2)](LICENSE)
[![Stars](https://img.shields.io/github/stars/Sunbeam-5/ScreenTrace?style=social)](https://github.com/Sunbeam-5/ScreenTrace/stargazers)

<p align="center">
  <img src="docs/assets/screenshots/home.png" width="30%" alt="今日概览" />
  <img src="docs/assets/screenshots/stats.png" width="30%" alt="趋势统计" />
  <img src="docs/assets/screenshots/calendar.png" width="30%" alt="日历热力图" />
</p>
<p align="center">
  <img src="docs/assets/screenshots/assistant.png" width="30%" alt="屏迹助手" />
  <img src="docs/assets/screenshots/poster.png" width="30%" alt="分享长图" />
  <img src="docs/assets/screenshots/appearance.png" width="30%" alt="双语与主题外观" />
</p>

</div>

## 简介

**屏迹（ScreenTrace）** 是一款开源、本地优先的 Android 屏幕使用时间统计应用。它通过 [Shizuku](https://shizuku.rikka.app/)（或降级使用系统 `UsageStatsManager`）读取使用记录，在本地逐日归档、跨设备合并取并集，清晰呈现每日亮屏、趋势对比、高频应用、解锁与通知打扰。

所有统计与事件明细默认只保存在你的设备本地：**无账号体系、无广告、无第三方埋点 SDK**，并已关闭 Android 系统自动云备份。

## 核心功能（v1.2.0）

- **今日概览** —— 双层目标进度圆环、实时使用时长、解锁次数、通知打扰 / 已查看、应用构成与日间 / 夜间占比。
- **趋势统计** —— 近 7 天 / 近 30 天统一坐标柱状图（Top 3 与今日构成严格对齐，精准小时刻度）、时段分布、最久 / 最少日、周期对比与占用时钟时长。
- **日历热力图与周期总结** —— 月视图与年视图热力图、带记录圆点与无记录日淡化的自研日期选择器（含快捷预设）、自定义低使用阈值、周 / 月 / 年总结与可勾选模块的实时预览分享长图（支持脱敏隐藏应用名）。
- **下钻明细与排除管理** —— 解锁详情、通知（打扰 / 已查看）详情、单应用详情页、自定义应用分类（最多 20 项）与统计排除名单。
- **屏迹助手与可选 AI 分析（BYOK）** —— 全屏对话式助手，离线状态下直接查询本地数据库即时回答 7 类高频问题（附一键配置云端 AI 胶囊）；可选接入 OpenAI / Anthropic / Gemini 兼容接口（默认关闭、密钥独立加密、首次联网弹窗预览确认、零包名零事件时间戳、流式剥离 `<think>` 等推理标签）。
- **中英双语（i18n）与 5 步首启引导** —— 内置简体中文（默认）与 English，**905 组对齐词条**，首次启动第 1 步即可选择语言；支持应用内「跟随系统 / 简体中文 / English」即时切换，界面、诊断页、后台通知与 Glance 小组件同步生效。
- **定制化设计系统与外观** —— 全应用统一自绘 `FreshSwitch` / `FreshSlider` / `FreshTextField` / `SubPageHeader` / `HelpSheetTrigger`；支持 9 套预设主题 × 日夜三态可视化预览卡 × 动态取色 × 自定义种子色 × 自定义壁纸（先裁切后应用、实时预览卡与暗化 / 模糊滑块）。
- **桌面小组件、提醒与权限巡检** —— Glance 2×2 / 4×2 响应式小组件；支持自定义时刻与测试通知的周 / 月总结提醒、Shizuku 掉线提醒（22:00–08:00 免打扰顺延）；内置后台与提醒权限巡检卡（含 OEM 设置页兜底，零 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`）。
- **轻量检查更新** —— 关于页支持手动检查 GitHub Releases 最新版本；冷启动自动检查**默认关闭**（开启后每 24 小时最多一次，网络异常不占用冷却）；仅接受 `https://` 链接并直接跳转浏览器下载，零 `REQUEST_INSTALL_PACKAGES`。
- **数据自持与端到端加密云备份** —— 本地 JSON 完整备份 / 按区间单文件 CSV ZIP 导出、App 内 JSON 核验与原子恢复；支持坚果云等主流 **HTTPS WebDAV** 多设备同步与 **PBKDF2-HMAC-SHA256（60 万次）+ AES-256-GCM** 客户端端到端加密（兼容历史明文备份，支持本地直接解密恢复）。Google Drive `appDataFolder`（零 GMS 纯 OAuth 2.0 PKCE）基础设施与 `BuildConfig.GOOGLE_DRIVE_CLIENT_ID` 钩子已内置预留，完整一键登录体验计划于 **`v1.3.0`** 收口。

## 安装

- 前往 [GitHub Releases](https://github.com/Sunbeam-5/ScreenTrace/releases) 下载最新 APK，并对照 `SHA256SUMS.txt` 校验完整性；也支持通过 [Obtainium](https://github.com/ImranR98/Obtainium) 订阅本仓库自动更新。
- 首次启动推荐安装并授权 [Shizuku](https://shizuku.rikka.app/)（未授权时自动降级到系统 `UsageStatsManager`，并在诊断页如实标注）。
- 系统要求：**Android 8.0（API 26）及以上**。

## 从源码构建

需要 JDK 17+ 与 Android SDK Platform 34：

```bash
git clone https://github.com/Sunbeam-5/ScreenTrace.git
cd ScreenTrace
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

运行全量单元测试（Debug / Release 双变体均包含 **146 个测试类、943 条 JVM/Robolectric 用例**，无需真机）：

```bash
./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest -Pksp.incremental=false
```

构建 Release 包（含 R8 代码与资源压缩；签名配置见 [开发与构建说明](docs/开发与构建说明.md)）：

```bash
./gradlew :app:assembleRelease -Pksp.incremental=false
```

## 权限与隐私透明

| 权限 / 能力 | 用途说明 |
| --- | --- |
| `PACKAGE_USAGE_STATS` | 降级通道读取应用前台时长与时段分布 |
| `Shizuku`（可选主通道） | 本地读取系统屏幕会话与解锁 / 通知事件，不申请 root |
| `QUERY_ALL_PACKAGES` | 仅用于将包名解析为应用名称与图标，不离开本机 |
| `POST_NOTIFICATIONS` | 仅在用户主动开启周期总结或掉线提醒后使用 |
| `INTERNET` | 仅在手动配置云同步、手动触发 AI 分析（首次弹窗确认）或手动 / 显式开启检查更新时直连目标地址；默认零后台静默联网 |

- 明确**不申请** `REQUEST_INSTALL_PACKAGES`（检查更新仅跳转浏览器下载）。
- 明确**不申请** `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`（权限巡检仅跳系统设置页）。
- 应用内「设置 → 关于与诊断 → 隐私政策与开源说明」可随时离线查阅完整说明。

## 关于数据口径

- **来源与降级**：主通道通过 Shizuku 解析 `dumpsys usagestats`（checkin + 明文双形态）；降级通道走 `UsageStatsManager` 且绝不把缺失的解锁 / 通知伪造为 0。
- **「—」不是 0**：缺少事件源时显示「—」，与真实 0 次严格区分。
- **应用时长之和可能大于总时长**：包含分屏、画中画与并行前台窗口。

更多口径与演进细节见 [需求文档](docs/需求文档-屏幕使用时间App.md)、[路线图](docs/TODO.md) 与 [变更日志](CHANGELOG.md)。

## 致谢

- [Shizuku](https://github.com/RikkaApps/Shizuku) —— 免 root 访问系统数据
- [nsh07/Tomato](https://github.com/nsh07/Tomato) 与 fushi —— 界面与交互设计参考（未复制源码）
- [Jetpack Compose](https://developer.android.com/jetpack/compose)、[Room](https://developer.android.com/training/data-storage/room)、[Glance](https://developer.android.com/develop/ui/compose/glance)、[Robolectric](https://robolectric.org/) —— 基础设施与测试框架

## License

[Apache License 2.0](LICENSE) © 2026 Sunbeam-5
