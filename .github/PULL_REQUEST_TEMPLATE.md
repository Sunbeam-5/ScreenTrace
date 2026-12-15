## 变更说明

<!-- 简述本次 PR 解决的问题、改动范围及对应的 TODO / Issue 编号 -->

## 改动类型

- [ ] Bug 修复
- [ ] 新功能
- [ ] 架构重构 / 性能优化
- [ ] 文档 / CI 配置

## 自检清单

- [ ] 已本地跑通双变体单元测试：`./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest -Pksp.incremental=false --rerun-tasks`（0 fail / 0 error / 0 skip）
- [ ] 若修改了关键解析、聚合或策略逻辑，已补齐回归单测并确认变异能变红
- [ ] 未破坏 Room 数据库迁移链与备份 `schemaVersion = 7` 向后兼容性（如有表结构变更，已附 `Migration` 与导出的 schema JSON）
- [ ] 保持离线隐私边界，未引入遥测/广告 SDK 或未受控后台网络请求
- [ ] 未误提交大体积二进制（`*.mp4`、`*.apk`）、签名密钥或本地调试产物
