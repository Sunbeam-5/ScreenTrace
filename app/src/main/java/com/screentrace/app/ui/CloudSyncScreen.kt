package com.screentrace.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupRepository
import com.screentrace.app.data.backup.BackupSummary
import com.screentrace.app.data.prefs.SyncFrequency
import com.screentrace.app.data.sync.GoogleDriveTokenManager
import com.screentrace.app.data.sync.SyncBackend
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.SyncResult
import kotlinx.coroutines.launch

/**
 * §5.10 云端同步二级页（真机反馈 #3：配置项多，不平铺在设置页）。
 *
 * Phase 4：顶部提供 WebDAV / Google Drive 双后端切换，两套配置、加密口令、自动同步频率、
 * 上次同步状态与设备列表完全隔离，下载后的恢复策略共用同一个 [RestoreSheet]（8b 硬原则）。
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
    // 批 8b-2：Google Drive 独立状态与回调
    googleDriveClientId: String = "",
    googleDriveAccountEmail: String = "",
    googleDriveConnected: Boolean = false,
    googleDriveAuthBusy: Boolean = false,
    googleDrivePassphraseSaved: Boolean = false,
    googleDriveFrequency: SyncFrequency = SyncFrequency.OFF,
    googleDriveWifiOnly: Boolean = true,
    googleDriveLastAt: Long? = null,
    googleDriveLastOk: Boolean? = null,
    googleDriveLastMessage: String = "",
    onGoogleDriveClientIdSave: (String) -> Unit = {},
    onPrepareGoogleDriveAuth: (String) -> GoogleDriveTokenManager.AuthStartResult = {
        GoogleDriveTokenManager.AuthStartResult.Invalid("Google Drive 模块未装配")
    },
    onDisconnectGoogleDrive: suspend () -> Unit = {},
    onGoogleDrivePassphraseSet: (String) -> Unit = {},
    onGoogleDriveFrequencyChange: (SyncFrequency) -> Unit = {},
    onGoogleDriveWifiOnlyChange: (Boolean) -> Unit = {},
    onTestGoogleDriveConnection: suspend () -> SyncResult = {
        SyncResult.Err(com.screentrace.app.data.sync.SyncFailure.UNKNOWN, "同步模块未装配")
    },
    onUploadGoogleDrive: suspend () -> SyncResult = {
        SyncResult.Err(com.screentrace.app.data.sync.SyncFailure.UNKNOWN, "同步模块未装配")
    },
    onDownloadGoogleDrive: suspend () -> SyncManager.DownloadedBackup = {
        SyncManager.DownloadedBackup()
    },
    onListGoogleDriveDevices: suspend () -> SyncManager.DevicesResult = {
        SyncManager.DevicesResult(emptyList())
    },
    onInspectGoogleDriveDevice: suspend (String) -> SyncManager.DownloadedBackup = {
        SyncManager.DownloadedBackup()
    },
    onSwitchGoogleDriveDevice: suspend (String) -> String = { "切换设备功能未装配" },
    onMergeGoogleDriveDevice: suspend (String) -> String = { "合并功能未装配" },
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
    var selectedBackendName by rememberSaveable { mutableStateOf(SyncBackend.WEBDAV.name) }
    val selectedBackend = SyncBackend.entries.firstOrNull { it.name == selectedBackendName }
        ?: SyncBackend.WEBDAV

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(
                label = "WebDAV",
                selected = selectedBackend == SyncBackend.WEBDAV,
                onClick = { selectedBackendName = SyncBackend.WEBDAV.name }
            )
            ChoiceChip(
                label = if (googleDriveConnected) {
                    androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.cloud_gdrive_connected_tab)
                } else {
                    "Google Drive"
                },
                selected = selectedBackend == SyncBackend.GOOGLE_DRIVE,
                onClick = { selectedBackendName = SyncBackend.GOOGLE_DRIVE.name }
            )
        }

        if (selectedBackend == SyncBackend.WEBDAV) {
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
        } else {
            GoogleDriveSyncGroup(
                clientId = googleDriveClientId,
                accountEmail = googleDriveAccountEmail,
                connected = googleDriveConnected,
                authBusy = googleDriveAuthBusy,
                passphraseSaved = googleDrivePassphraseSaved,
                syncFrequency = googleDriveFrequency,
                syncWifiOnly = googleDriveWifiOnly,
                lastAt = googleDriveLastAt,
                lastOk = googleDriveLastOk,
                lastMessage = googleDriveLastMessage,
                onClientIdSave = onGoogleDriveClientIdSave,
                onPrepareAuth = onPrepareGoogleDriveAuth,
                onDisconnect = onDisconnectGoogleDrive,
                onPassphraseSet = onGoogleDrivePassphraseSet,
                onFrequencyChange = onGoogleDriveFrequencyChange,
                onWifiOnlyChange = onGoogleDriveWifiOnlyChange,
                onTestConnection = onTestGoogleDriveConnection,
                onUpload = onUploadGoogleDrive,
                onDownload = onDownloadGoogleDrive,
                onDownloadedReady = { file, summary -> candidate = file to summary },
                deviceNickname = deviceNickname,
                deviceIdShort = deviceIdShort,
                onDeviceNicknameChange = onDeviceNicknameChange,
                onListDevices = onListGoogleDriveDevices,
                onInspectDevice = onInspectGoogleDriveDevice,
                currentDeviceId = currentDeviceId,
                onSwitchDevice = onSwitchGoogleDriveDevice,
                onMergeDevice = onMergeGoogleDriveDevice,
                onNotice = onNotice
            )
        }
    }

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
