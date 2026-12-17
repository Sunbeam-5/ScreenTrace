package com.screentrace.app.ui

import android.content.ActivityNotFoundException
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupSummary
import com.screentrace.app.data.prefs.SyncFrequency
import com.screentrace.app.data.sync.BackupCrypto
import com.screentrace.app.data.sync.GoogleDriveOAuth
import com.screentrace.app.data.sync.GoogleDriveTokenManager
import com.screentrace.app.data.sync.SyncFailure
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.SyncResult
import com.screentrace.app.data.sync.deviceBackupSummary
import com.screentrace.app.data.sync.userMessage
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.SecondaryButton
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

/**
 * 批 8b-2（A1 / A2 / P1-1）：云端同步 · Google Drive 卡片。
 *
 * 与 WebDAV 彻底隔离：独立 OAuth 2.0 PKCE 授权、独立 `appDataFolder` 隐藏应用数据区、
 * 独立可选端到端加密口令、独立自动同步频率与状态；恢复与多设备合并复用统一入口。
 */
@Composable
fun GoogleDriveSyncGroup(
    clientId: String,
    accountEmail: String,
    connected: Boolean,
    authBusy: Boolean,
    passphraseSaved: Boolean,
    syncFrequency: SyncFrequency,
    syncWifiOnly: Boolean,
    lastAt: Long?,
    lastOk: Boolean?,
    lastMessage: String,
    onClientIdSave: (String) -> Unit,
    onPrepareAuth: (String) -> GoogleDriveTokenManager.AuthStartResult,
    onDisconnect: suspend () -> Unit,
    onPassphraseSet: (String) -> Unit,
    onFrequencyChange: (SyncFrequency) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onTestConnection: suspend () -> SyncResult,
    onUpload: suspend () -> SyncResult,
    onDownload: suspend () -> SyncManager.DownloadedBackup,
    onDownloadedReady: (BackupFile, BackupSummary) -> Unit,
    deviceNickname: String,
    deviceIdShort: String,
    onDeviceNicknameChange: suspend (String) -> Unit,
    onListDevices: suspend () -> SyncManager.DevicesResult,
    onInspectDevice: suspend (String) -> SyncManager.DownloadedBackup,
    currentDeviceId: String,
    onSwitchDevice: suspend (String) -> String,
    onMergeDevice: suspend (String) -> String,
    onNotice: (String) -> Unit
) {
    val palette = LocalFreshPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var lastResult by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    var clientIdDraft by remember(clientId) { mutableStateOf(clientId) }
    var clientIdError by remember { mutableStateOf<String?>(null) }
    var showGuide by remember { mutableStateOf(false) }
    var confirmDisconnect by remember { mutableStateOf(false) }

    var passphrase by remember { mutableStateOf("") }
    var passphraseError by remember { mutableStateOf<String?>(null) }
    var pendingReplacePassphrase by remember { mutableStateOf<String?>(null) }
    var confirmClearPassphrase by remember { mutableStateOf(false) }

    var editingName by remember { mutableStateOf(false) }
    var nameDraft by remember(deviceNickname) { mutableStateOf(deviceNickname) }
    var devices by remember { mutableStateOf<List<SyncManager.DeviceBackup>?>(null) }
    var devicesBusy by remember { mutableStateOf(false) }
    var deviceError by remember { mutableStateOf<String?>(null) }
    var inspectText by remember { mutableStateOf<String?>(null) }
    var mergeTarget by remember { mutableStateOf<SyncManager.DeviceBackup?>(null) }

    SettingsGroup(stringResource(R.string.sync_gdrive_group_title)) {
        // ---- OAuth Client ID 配置与指引 ----
        OutlinedTextField(
            value = clientIdDraft,
            onValueChange = {
                clientIdDraft = it
                clientIdError = null
            },
            label = { Text("GCP Android OAuth Client ID", style = FreshType.label) },
            singleLine = true,
            isError = clientIdError != null,
            supportingText = {
                Text(
                    clientIdError ?: stringResource(R.string.sync_gdrive_client_hint),
                    style = FreshType.label
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = stringResource(R.string.sync_gdrive_save_client_id),
                onClick = {
                    val err = GoogleDriveOAuth.validateClientId(clientIdDraft)
                    if (err != null) {
                        clientIdError = err
                        onNotice(err)
                        return@SecondaryButton
                    }
                    onClientIdSave(clientIdDraft.trim())
                    onNotice(context.getString(R.string.sync_gdrive_client_saved))
                },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = stringResource(
                    if (showGuide) R.string.sync_gdrive_hide_guide else R.string.sync_gdrive_show_guide
                ),
                onClick = { showGuide = !showGuide },
                modifier = Modifier.weight(1f)
            )
        }
        if (showGuide) {
            Text(
                text = stringResource(R.string.sync_gdrive_guide_text, GoogleDriveOAuth.REDIRECT_URI),
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
        }

        // ---- 授权状态与登录/退出 ----
        Text(
            text = when {
                authBusy -> stringResource(R.string.sync_gdrive_status_busy)
                connected && accountEmail.isNotBlank() ->
                    stringResource(R.string.sync_gdrive_status_email, accountEmail)
                connected -> stringResource(R.string.sync_gdrive_status_connected)
                else -> stringResource(R.string.sync_gdrive_status_disconnected)
            },
            style = FreshType.body,
            color = if (connected) palette.primary else palette.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!connected) {
                SecondaryButton(
                    text = stringResource(
                        if (authBusy) R.string.sync_please_wait else R.string.sync_sign_in_google
                    ),
                    enabled = !busy && !authBusy,
                    onClick = {
                        when (val started = onPrepareAuth(clientIdDraft)) {
                            is GoogleDriveTokenManager.AuthStartResult.Invalid -> {
                                clientIdError = started.message
                                onNotice(started.message)
                            }
                            is GoogleDriveTokenManager.AuthStartResult.Ready -> {
                                try {
                                    context.startActivity(
                                        GoogleDriveOAuth.buildCustomTabsIntent(started.authUrl)
                                    )
                                } catch (_: ActivityNotFoundException) {
                                    onNotice(context.getString(R.string.sync_gdrive_no_browser))
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                SecondaryButton(
                    text = stringResource(
                        if (busy) R.string.sync_please_wait else R.string.sync_test_btn
                    ),
                    enabled = !busy && !authBusy,
                    onClick = {
                        scope.launch {
                            busy = true
                            val result = onTestConnection()
                            busy = false
                            if (result is SyncResult.Ok) {
                                lastResult = null
                                onNotice(context.getString(R.string.sync_gdrive_test_ok))
                            } else {
                                val msg = context.getString(
                                    R.string.sync_test_failed,
                                    (result as SyncResult.Err).kind.localizedMessage(context)
                                )
                                lastResult = msg to false
                                onNotice(msg)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                SecondaryButton(
                    text = stringResource(R.string.sync_sign_out),
                    enabled = !busy && !authBusy,
                    onClick = { confirmDisconnect = true },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // ---- Google Drive 独立端到端加密口令 ----
        OutlinedTextField(
            value = passphrase,
            onValueChange = {
                passphrase = it
                passphraseError = null
            },
            label = {
                Text(
                    stringResource(
                        if (passphraseSaved) R.string.sync_gdrive_pass_saved else R.string.sync_gdrive_pass_label
                    ),
                    style = FreshType.label
                )
            },
            singleLine = true,
            isError = passphraseError != null,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = {
                Text(
                    passphraseError ?: stringResource(R.string.sync_gdrive_pass_hint),
                    style = FreshType.label
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = stringResource(R.string.sync_gdrive_save_pass),
                enabled = passphrase.isNotEmpty(),
                onClick = {
                    val err = BackupCrypto.validatePassphrase(passphrase)
                    if (err != null) {
                        passphraseError = err
                        onNotice(err)
                        return@SecondaryButton
                    }
                    if (passphraseSaved) {
                        pendingReplacePassphrase = passphrase
                    } else {
                        onPassphraseSet(passphrase)
                        passphrase = ""
                        onNotice(context.getString(R.string.sync_gdrive_pass_saved_notice))
                    }
                },
                modifier = Modifier.weight(1f)
            )
            if (passphraseSaved) {
                SecondaryButton(
                    text = stringResource(R.string.sync_gdrive_clear_pass),
                    onClick = { confirmClearPassphrase = true },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // ---- 手动同步 ----
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.sync_manual_title),
            style = FreshType.body,
            color = palette.onSurface
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = androidx.compose.ui.res.stringResource(
                    if (busy) com.screentrace.app.R.string.sync_processing
                    else com.screentrace.app.R.string.sync_upload_btn
                ),
                enabled = connected && !busy && !authBusy,
                onClick = {
                    scope.launch {
                        busy = true
                        val result = onUpload()
                        busy = false
                        if (result is SyncResult.Ok) {
                            lastResult = null
                            onNotice(context.getString(R.string.sync_gdrive_upload_ok))
                        } else {
                            val msg = context.getString(
                                R.string.sync_upload_failed,
                                (result as SyncResult.Err).kind.localizedMessage(context)
                            )
                            lastResult = msg to false
                            onNotice(msg)
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = stringResource(R.string.sync_restore_btn),
                enabled = connected && !busy && !authBusy,
                onClick = {
                    scope.launch {
                        busy = true
                        val downloaded = onDownload()
                        busy = false
                        val file = downloaded.file
                        if (file != null && downloaded.summary != null) {
                            lastResult = null
                            onDownloadedReady(file, downloaded.summary)
                        } else {
                            val err = downloaded.error
                            val msg = if (err is SyncResult.Err) {
                                val reason = if (err.kind == SyncFailure.DECRYPT && err.detail.isNotBlank()) {
                                    err.detail
                                } else {
                                    err.kind.localizedMessage(context)
                                }
                                context.getString(R.string.sync_download_failed, reason)
                            } else {
                                context.getString(R.string.sync_remote_unavailable)
                            }
                            lastResult = msg to false
                            onNotice(msg)
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        lastResult?.let { (message, _) ->
            Text(text = message, style = FreshType.label, color = palette.error)
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // ---- 独立自动同步 ----
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.sync_auto_gdrive_title),
            style = FreshType.body,
            color = palette.onSurface
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SyncFrequency.entries.take(3).forEach { frequency ->
                ChoiceChip(
                    label = frequency.localizedLabel(),
                    selected = frequency == syncFrequency,
                    onClick = { onFrequencyChange(frequency) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SyncFrequency.entries.drop(3).forEach { frequency ->
                ChoiceChip(
                    label = frequency.localizedLabel(),
                    selected = frequency == syncFrequency,
                    onClick = { onFrequencyChange(frequency) }
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.sync_wifi_only),
                style = FreshType.body,
                color = palette.onSurface
            )
            Switch(checked = syncWifiOnly, onCheckedChange = onWifiOnlyChange)
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // ---- 上次同步 ----
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.sync_last_title),
            style = FreshType.body,
            color = palette.onSurface
        )
        Text(
            text = if (lastAt == null) {
                androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.sync_never)
            } else {
                "${formatDriveSyncTime(lastAt)} · ${lastMessage.ifEmpty { if (lastOk == true) "OK" else "Error" }}"
            },
            style = FreshType.label,
            color = if (lastOk == false) palette.error else palette.onSurfaceVariant
        )

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // ---- 多设备管理（路由至 Google Drive）----
        Text(
            text = androidx.compose.ui.res.stringResource(com.screentrace.app.R.string.sync_devices_title),
            style = FreshType.body,
            color = palette.onSurface
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        R.string.sync_local_device_label,
                        deviceNickname.ifBlank { stringResource(R.string.sync_unnamed_device) }
                    ),
                    style = FreshType.body,
                    color = palette.onSurface
                )
                Text(
                    text = stringResource(
                        R.string.sync_device_id_dir,
                        deviceIdShort.ifBlank { "—" }
                    ),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            SecondaryButton(
                text = stringResource(if (editingName) R.string.action_cancel else R.string.sync_rename_btn),
                onClick = {
                    nameDraft = deviceNickname
                    editingName = !editingName
                }
            )
        }
        if (editingName) {
            OutlinedTextField(
                value = nameDraft,
                onValueChange = { nameDraft = it },
                label = { Text(stringResource(R.string.sync_nickname_label), style = FreshType.label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            SecondaryButton(
                text = stringResource(if (devicesBusy) R.string.sync_saving else R.string.sync_save_nickname_btn),
                enabled = !devicesBusy,
                onClick = {
                    scope.launch {
                        devicesBusy = true
                        onDeviceNicknameChange(nameDraft)
                        devicesBusy = false
                        editingName = false
                    }
                }
            )
        }

        SecondaryButton(
            text = stringResource(
                when {
                    devicesBusy -> R.string.sync_loading
                    devices == null -> R.string.sync_gdrive_view_devices
                    else -> R.string.sync_refresh_devices
                }
            ),
            enabled = connected && !devicesBusy && !authBusy,
            onClick = {
                scope.launch {
                    devicesBusy = true
                    val result = onListDevices()
                    devicesBusy = false
                    inspectText = null
                    if (result.error != null) {
                        deviceError = result.error.kind.localizedMessage(context)
                    } else {
                        deviceError = null
                        devices = result.devices
                    }
                }
            }
        )
        deviceError?.let {
            Text(
                text = stringResource(R.string.sync_read_failed, it),
                style = FreshType.label,
                color = palette.error
            )
        }
        val tagLocal = stringResource(R.string.sync_tag_local)
        val tagCurrent = stringResource(R.string.sync_tag_current)
        val modelUnknown = stringResource(R.string.sync_model_unknown)
        val notUploaded = stringResource(R.string.sync_not_uploaded_yet)
        devices?.forEach { device ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = buildString {
                            append(device.label)
                            if (device.isLocal) append(tagLocal)
                            if (device.deviceId == currentDeviceId) append(tagCurrent)
                        },
                        style = FreshType.body,
                        color = palette.onSurface
                    )
                    Text(
                        text = (if (!device.isLegacy && device.model == null) modelUnknown else "") +
                            stringResource(
                                R.string.sync_backup_count_fmt,
                                device.fileCount,
                                device.latestName ?: notUploaded
                            ),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                }
                SecondaryButton(
                    text = stringResource(R.string.sync_view_summary),
                    enabled = !devicesBusy && device.fileCount > 0,
                    onClick = {
                        scope.launch {
                            devicesBusy = true
                            val downloaded = onInspectDevice(device.deviceId)
                            devicesBusy = false
                            inspectText = deviceBackupSummary(downloaded)
                        }
                    }
                )
            }
            DeviceActionRow(
                switchText = stringResource(
                    if (device.isLocal) R.string.sync_switch_local else R.string.sync_switch_device
                ),
                switchEnabled = !devicesBusy && (device.isLocal || device.fileCount > 0),
                mergeEnabled = !devicesBusy && !device.isLocal && device.fileCount > 0,
                onSwitch = {
                    scope.launch {
                        devicesBusy = true
                        val message = onSwitchDevice(device.deviceId)
                        devicesBusy = false
                        onNotice(message)
                    }
                },
                onMerge = { mergeTarget = device },
                stacked = true
            )
        }
        inspectText?.let {
            Text(text = it, style = FreshType.label, color = palette.onSurfaceVariant)
        }
    }

    if (confirmDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            containerColor = palette.panelSurface,
            title = { Text(stringResource(R.string.sync_gdrive_signout_title), style = FreshType.sectionTitle) },
            text = {
                Text(
                    stringResource(R.string.sync_gdrive_signout_body),
                    style = FreshType.body
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDisconnect = false
                    scope.launch {
                        busy = true
                        onDisconnect()
                        devices = null
                        inspectText = null
                        deviceError = null
                        lastResult = null
                        busy = false
                    }
                }) { Text(stringResource(R.string.sync_gdrive_signout_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisconnect = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    pendingReplacePassphrase?.let { newPass ->
        AlertDialog(
            onDismissRequest = { pendingReplacePassphrase = null },
            containerColor = palette.panelSurface,
            title = { Text(stringResource(R.string.sync_gdrive_replace_pass_title), style = FreshType.sectionTitle) },
            text = {
                Text(
                    stringResource(R.string.sync_replace_pass_body),
                    style = FreshType.body
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onPassphraseSet(newPass)
                    passphrase = ""
                    pendingReplacePassphrase = null
                    onNotice(context.getString(R.string.sync_gdrive_replace_pass_done))
                }) { Text(stringResource(R.string.sync_replace_pass_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingReplacePassphrase = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (confirmClearPassphrase) {
        AlertDialog(
            onDismissRequest = { confirmClearPassphrase = false },
            containerColor = palette.panelSurface,
            title = { Text(stringResource(R.string.sync_gdrive_clear_pass_title), style = FreshType.sectionTitle) },
            text = {
                Text(
                    stringResource(R.string.sync_clear_pass_body),
                    style = FreshType.body
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    passphrase = ""
                    passphraseError = null
                    confirmClearPassphrase = false
                    onPassphraseSet("")
                    onNotice(context.getString(R.string.sync_gdrive_clear_pass_done))
                }) { Text(stringResource(R.string.sync_clear_pass_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearPassphrase = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    mergeTarget?.let { target ->
        MergeConfirmSheet(
            deviceLabel = target.label,
            onDismiss = { mergeTarget = null },
            onConfirm = {
                mergeTarget = null
                scope.launch {
                    devicesBusy = true
                    val message = onMergeDevice(target.deviceId)
                    devicesBusy = false
                    onNotice(message)
                }
            }
        )
    }
}

private fun formatDriveSyncTime(ms: Long): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
