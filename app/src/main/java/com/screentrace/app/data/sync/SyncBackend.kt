package com.screentrace.app.data.sync

/**
 * 云同步后端标识（Phase 1B / P1-1）：将 WebDAV 与 Google Drive 物理隔离到独立实例，
 * 确保后续新增云端通道时配置、缓存与失败域互不耦合。
 */
enum class SyncBackend(val id: String) {
    WEBDAV("webdav"),
    GOOGLE_DRIVE("google_drive")
}
