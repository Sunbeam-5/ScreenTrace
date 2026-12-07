package com.screentrace.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.backup.BackupSummary
import com.screentrace.app.data.prefs.SyncFrequency
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.SyncResult
import kotlinx.coroutines.launch

/**
 * §5.10 云端同步二级页（真机反馈 #3：配置项多，不平铺在设置页）。
 *
 * 页面 = WebDAV 配置与操作（[CloudSyncGroup]）+ 下载后的恢复策略（复用本地恢复的
 * 同一个 [RestoreSheet]，8b 硬原则：远端数据经 `BackupRepository.restore` 统一入口）。
 * 顶部「返回 + 标题」由 AppNav 的二级页壳提供；转场走容器变换（§5.5）。
 */
@Composable
fun CloudSyncScreen(
    webdavUrl: String,
    webdavUsername: String,
    webdavRemoteDir: String,
    passwordSaved: Boolean,
    passphraseSaved: Boolean = false,
    syncFrequency: SyncFrequency,
    syncWifiOnly: Boolean,
    lastAt: Long?,
    lastOk: Boolean?,
    lastMessage: String,
    appVersion: String,
    onConfigChange: (String, String, String) -> Unit,
    onPasswordSet: (String) -> Unit,
    onPassphraseSet: (String) -> Unit = {},
    onFrequencyChange: (SyncFrequency) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onTestConnection: suspend () -> SyncResult,
    onUpload: suspend () -> SyncResult,
    onDownload: suspend () -> SyncManager.DownloadedBackup,
    onRestore: suspend (BackupFile, Boolean, Boolean) -> BackupRepository.RestoreResult?,
    // CR-15 ③ 批 C：设备卡片（只读查看）
    deviceNickname: String,
    deviceIdShort: String,
    onDeviceNicknameChange: suspend (String) -> Unit,
    onListDevices: suspend () -> SyncManager.DevicesResult,
    onInspectDevice: suspend (String) -> SyncManager.DownloadedBackup,
    // CR-21 ②③：切换设备 / 合并到本机（与顶栏设备面板共用同一套逻辑）
    currentDeviceId: String,
    onSwitchDevice: suspend (String) -> String,
    onMergeDevice: suspend (String) -> String,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var candidate by remember { mutableStateOf<Pair<BackupFile, BackupSummary>?>(null) }

    CloudSyncGroup(
        webdavUrl = webdavUrl,
        webdavUsername = webdavUsername,
        webdavRemoteDir = webdavRemoteDir,
        passwordSaved = passwordSaved,
        passphraseSaved = passphraseSaved,
        syncFrequency = syncFrequency,
        syncWifiOnly = syncWifiOnly,
        lastAt = lastAt,
        lastOk = lastOk,
        lastMessage = lastMessage,
        onConfigChange = onConfigChange,
        onPasswordSet = onPasswordSet,
        onPassphraseSet = onPassphraseSet,
        onFrequencyChange = onFrequencyChange,
        onWifiOnlyChange = onWifiOnlyChange,
        onTestConnection = onTestConnection,
        onUpload = onUpload,
        onDownload = onDownload,
        onDownloadedReady = { file, summary -> candidate = file to summary },
        deviceNickname = deviceNickname,
        deviceIdShort = deviceIdShort,
        onDeviceNicknameChange = onDeviceNicknameChange,
        onListDevices = onListDevices,
        onInspectDevice = onInspectDevice,
        currentDeviceId = currentDeviceId,
        onSwitchDevice = onSwitchDevice,
        onMergeDevice = onMergeDevice,
        onNotice = onNotice
    )

    // 云端下载候选 → 同一套「摘要 → 策略二选一」恢复流程（与本地文件恢复一致）
    candidate?.let { (file, summary) ->
        RestoreSheet(
            summary = summary,
            appVersion = appVersion,
            onDismiss = { candidate = null },
            onConfirm = { overwrite, importSettings ->
                scope.launch {
                    val result = onRestore(file, overwrite, importSettings)
                    candidate = null
                    if (result == null) {
                        onNotice("恢复失败，本地数据未改动")
                    } else {
                        // CR-17：恢复摘要走顶部自绘短时条
                        onNotice(
                            "已恢复：新增 ${result.added} 条、更新 ${result.updated} 条、跳过 ${result.skipped} 条"
                        )
                    }
                }
            }
        )
    }
}
