# Changelog

All notable changes to **ScreenTrace（屏迹）** are documented in this file.

## [1.2.0] - 2026-12-23

Major feature & localization release (`versionCode = 120`, Room schema upgraded to `v13`, Backup protocol stays `schemaVersion = 7`).

### Added
- **ScreenTrace Assistant & Optional AI Analysis (BYOK)**: Full-screen conversational Assistant (`AssistantScreen`) with instant offline Room queries across 7 common intents (`LocalAssistantEngine`) and optional OpenAI/Anthropic/Gemini-compatible streaming BYOK analysis (`AssistantContextBuilder` + `AiProvider.chatStream`, per-profile encrypted keys in `EncryptedSharedPreferences`, HTTPS-only with redirects disabled, one-time data-scope confirmation preview, zero package names or raw event timestamps, and hardened `AiResponseSanitizer` stripping `<think>`/`<tool_call>` blocks).
- **Google Drive Cloud Sync (`appDataFolder`)**: Zero-GMS, zero-`androidx.browser` pure OAuth 2.0 PKCE (`S256` + constant-time `state` CSRF guard + `GoogleDriveAuthActivity`) syncing strictly inside hidden `appDataFolder` via REST v3 (`PATCH ?uploadType=media` in-place updates, duplicate cleanup, pagination, single-flight 401 token refresh), with an independent Google Drive E2E encryption passphrase and 6-layer isolation from WebDAV.
- **Full Bilingual Localization (`zh-CN` default + `en`)**: Zero-`androidx.appcompat` `AppLocale.wrap` covering `MainActivity.attachBaseContext`, WorkManager notifications (`PeriodReminderWorker` / `ShizukuDisconnectAlertNotifier` with channel-name refresh), and Glance widgets (`ScreenTraceWidget`), backed by **905 aligned string keys** in `values/strings.xml` and `values-en/strings.xml` (`StringResourcesParityTest` + `AppLocaleTest`) and explicit-Locale date/weekday/duration formatting.
- **5-Step Onboarding Language Picker**: Added a dedicated Step 1 ("Choose Language") in Onboarding so users can pick Chinese / English / System immediately before granting permissions.
- **Lightweight Update Checker & Permission Health Banner (`F-02` / `F-03`)**: Added manual "Check for Updates" in About plus a default-off startup auto-check toggle (24h cooldown, browser download with HTTPS-only `html_url`/`.apk` validation, zero `REQUEST_INSTALL_PACKAGES`, and `AlertDialog` themed with `palette.panelSurface` and bounded scrollable Release Notes). Added `PermissionHealthBanner` for notification/battery optimization checks with OEM settings fallback (zero `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`).

### Changed
- **Architecture Modularization (`TD-05` / `TD-06`)**: Decomposed `BackupRepository` (1,113 → 137 lines facade) into `BackupSourceRows` / `BackupExporter` / `BackupRestorer`, and decomposed `AppViewModel` (2,752 → 1,551 lines) into 7 focused controllers/builders with an explicit `SyncBackend` multi-cloud routing boundary.
- **Room `v12 → v13` Indices & Background Startup Maintenance**: Added 4 composite indices (`app_usage(pkg, date)`, `pull_log(sourceDeviceId, ok, pulledAt)`, `unlock_event(sourceDeviceId, occurredAtMs)`, `notification_event(sourceDeviceId, occurredAtMs)`) verified via `EXPLAIN QUERY PLAN` on-device, plus `EXISTS` preflight checks and staggered `StartupMaintenance` sharing `dbWriteMutex` with `PullCoordinator`.
- **Design System & UI Polish (Batch A / B / D)**: Unified custom `FreshSwitch` / `FreshSlider` (live track width & updated gesture callbacks) / `FreshTextField` (full-area tap-to-focus) / `SubPageHeader` / `HelpSheetTrigger` (48dp touch area), live wallpaper preview card, collapsible cloud sync status cards & masked URLs, `DateSheet` quick presets & unrecorded-day dimming, unified bar chart Y-axis formatting & precision, SharePoster masked rank badges (`App $rank`), Assistant offline quick-setup pill, and `BuildConfig.GOOGLE_DRIVE_CLIENT_ID` hook reservation (full Google Drive sign-in UX refinement deferred to `v1.3.0`).
- **Navigation Streamlining**: Top bar switches from device switcher to Assistant; device switching & multi-device merge moved into `Settings → Export & Backup`; `PeriodScreen` now offers a single inline link to ask the Assistant to interpret the active report.

### Fixed
- **Complete English Localization & Startup Sync Closure**: Closed remaining English leaks across Assistant quick prompts, SharePoster, `DataStatusStrip`, `CollectionDiagnosticsGroup`, FAQ controls, Notices, and `AboutGroup` (`SettingSwitchRow` accessibility semantics), fixed DataStore's initial `SYSTEM` emission from clobbering synced app language on cold start, and ensured update-check errors do not consume the 24h auto-check cooldown while preserving coroutine `CancellationException`.
- **On-Device i18n & Layout Polish (Phase 6 Acceptance)**: Fixed English-mode leaks found on vivo V2352A (Android 16) across Home progress ring (`Goal 8:00`), App Breakdown (`m` / `Other`), Stats `Time of Day` / Ranking / Assistant app chips (`localizedDuration`), Appearance Color Mode preview cards (`System / Light / Dark`), top-bar / Settings / Stats / Calendar / Month / Heatmap accessibility descriptions, `Language` chip wrapping via `FlowRow` (preventing `Engli…` truncation), single-line `Save ID` button in Google Drive settings, and immediate empty-Assistant welcome refresh on language switch.

## [1.1.0] - 2026-12-10

Product & UX polish release (`versionCode = 110`, Room schema stays `v12`, Backup protocol stays `schemaVersion = 7`).

### Added
- **Date Picker Recorded Indicators**: Replaced Material 3 date pickers in `DateSheet` with custom `SelectableMonthGrid`, displaying subtle recorded-day dots on dates with local usage history across single-day and range selection modes.
- **Custom App Categories**: Create, rename, and delete up to 20 custom app categories stored in a DataStore overlay (zero Room schema migration), reflected across App Categories, App Detail, Ranking breakdown, Excluded Apps, CSV export, and backward-compatible v7 backups.
- **Custom Reminder Schedule & Test Notification**: Added `HH:mm` dual-wheel time picker (`TimeWheelSheet`) with quick presets for weekly/monthly summary reminders, cold-start minute restoration, backup persistence, and an in-app "Send Test Notification" button.
- **Scoped Data Export, Single-File CSV ZIP & In-App JSON Inspect**: Added date-range selection (All / 7d / 30d / Custom) for JSON and single-file CSV ZIP export (`overview.csv` + 6 bare-named UTF-8 BOM detail CSVs with cross-midnight session boundary clipping), plus an in-app JSON backup preview & structural verification sheet supporting both plaintext and E2EE backups.
- **Crop-First Custom Wallpaper Flow**: Picking a new wallpaper now opens `WallpaperEditorScreen` first so users can crop and position before applying, with accurate dim (0–60%) and blur (0–16dp) slider presets.

### Changed
- **Settings Redesign & Information Architecture**: Reorganized Settings into 5 clean grouped cards (`目标与采集`, `导出与备份`, `通知与提醒`, `外观与壁纸`, `关于与诊断`) with unified card styling, monochrome line icons, inline channel warning banner, 3-card Compose theme-mode previews, and removal of obsolete placeholder cards.
- **Adaptive Splash & Motion Polish**: Refined adaptive light/dark splash logo, smooth Share Poster enter/exit transitions with parallel range preloading, and wallpaper-safe container transform crossfade.
- **CI Maintenance**: Upgraded `actions/setup-java` to `v5` across CI and Release workflows.

### Removed
- **Offline HTML Report Export**: Removed redundant HTML report export to keep export paths focused on Share Poster (PNG), CSV ZIP, and JSON Backup.

### Fixed
- **App Breakdown & Stats Consistency**: Reconciled daily Top 3 app durations in Stats 7/30-day trend chart and Share Poster with Today's `reconcileToScreenCap` calculation so both screens match to the exact minute.
- **App Icon & Custom Theme Fixes**: Fixed `AppIcon` stale icon mismatch across row reorders; fixed custom theme seed color (`Color.toArgb()`) not taking effect and eliminated 1-frame flash-back when switching from wallpaper theme to preset/custom seed.
- **Navigation, Notices & Accessibility**: Fixed tapping the active bottom tab from a secondary page to return to the root tab (`returnToMain`); fixed 9 confirmation notices (category add/rename/delete, reminder time update, cloud sync/device switch) staying permanently instead of auto-dismissing in 2.5s; removed contradictory "该日无应用明细" copy on App Detail / Period charts; isolated underlying main-page accessibility nodes when secondary pages are open and added `stateDescription` to `SettingSwitchRow`.

## [1.0.0] - 2026-12-07

First public open-source release (`versionCode = 100`, Room schema `v12`, Backup `schemaVersion = 7`).

### Added
- **Core Screen Time Tracking**: Shizuku primary channel (`dumpsys usagestats` checkin + plain parser with cross-midnight attribution and active-session closure) and honest `UsageStatsManager` fallback channel.
- **Analytics & Views**: Today overview ring & breakdown, 7/30-day Trends & hourly distribution, Calendar month/year heatmaps with customizable low-usage threshold, Unlock & Notification (interruption / seen) detail drill-downs, App Ranking, Per-App Detail page, and Excluded Apps management.
- **Period Summaries & Sharing**: Weekly / Monthly / Yearly summaries with customizable shareable poster image preview & export.
- **Desktop Widgets & Local Reminders**: Glance 2×2 / 4×2 responsive widgets; optional Weekly/Monthly summary reminders and Shizuku disconnect alert (with 22:00–08:00 quiet-hours deferral to 08:00).
- **Themes & Visual Identity**: 9 preset palettes, Light/Dark/System modes, Dynamic Color, custom seed color & wallpaper palette extraction, adaptive brand icon (with Android 13+ monochrome layer), monochrome notification icon, and Android 12+ `SplashScreen`.
- **Backup & Encrypted WebDAV Sync**: Local JSON / CSV / HTML export and atomic restore; HTTPS-only WebDAV multi-device sync with anti-downgrade redirect protection and optional client-side end-to-end encryption (`PBKDF2WithHmacSHA256` 600,000 iterations + `AES/GCM/NoPadding` 256-bit with header AAD), plus local restore decryption support.
- **Offline Privacy Policy & Diagnostics**: Built-in offline privacy policy sheet and 8-state data collection diagnostics.
- **CI & Release Automation**: GitHub Actions Debug + Release R8 CI (`android-ci.yml`) and tag-triggered draft release workflow (`release.yml`) with `SHA256SUMS.txt`.

### Deferred to v1.1+
- Google Drive sync adapter (`8b-2`).
- Room `v13` SQLite indices on `app_usage` / `notification_event` and backgrounding cold-start rebuilds.
- String resource externalization & multi-language localization.
