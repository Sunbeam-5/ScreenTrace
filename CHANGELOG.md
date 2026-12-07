# Changelog

All notable changes to **ScreenTrace（屏迹）** are documented in this file.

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
