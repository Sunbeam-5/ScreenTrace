# Security & Privacy Policy

## 1. 安全与隐私架构原则

**ScreenTrace（屏迹）** 是一款本地优先、无账号体系、无广告及遥测 SDK 的开源 Android 应用：

- **本地数据存储**：统计汇总、应用时长、解锁/通知原始事件与会话区间均保存在应用私有 Room 数据库（`screentrace.db`）中，且已在 Manifest 与备份规则中关闭 Android 系统自动备份（`allowBackup="false"`）。
- **云端同步加密**：WebDAV / 云备份凭据保存在 `EncryptedSharedPreferences`；支持可选客户端端到端加密（`PBKDF2WithHmacSHA256` + `AES/GCM/NoPadding` 256-bit 与全头部 AAD 认证），并阻止 HTTPS 到 HTTP 的降级重定向。
- **最小网络边界**：除用户显式配置并触发的云备份同步与手动确认后的 AI 总结请求外，应用不发起任何后台网络请求。

## 2. 受支持的版本

| 版本线 | 安全更新支持 |
| --- | --- |
| `1.1.x`（当前稳定版） / `1.2.x`（开发中） | 支持 |
| `< 1.1.0` | 建议升级至最新正式版 |

## 3. 报告安全漏洞

如果你发现了安全漏洞（例如端到端加密实现缺陷、凭据泄露风险、WebDAV 重定向或本地备份注入问题）：

1. **请勿直接在公开 Issue 中披露利用细节或 PoC**。
2. 请优先通过 GitHub **Private Vulnerability Reporting**（仓库 **Security → Advisories → Report a vulnerability**）私密提交。
3. 请尽量包含：受影响的版本、复现步骤或影响分析，以及可选的修复建议。维护者确认后将在修复发布并在 Release 说明中致谢（除非你希望保持匿名）。
