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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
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

    SettingsGroup("云端同步 · Google Drive") {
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
                    clientIdError
                        ?: "零 GMS 纯 OAuth 2.0 PKCE，备份仅存隐藏应用数据区（appDataFolder），不出现在网盘文件列表",
                    style = FreshType.label
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = "保存 Client ID",
                onClick = {
                    val err = GoogleDriveOAuth.validateClientId(clientIdDraft)
                    if (err != null) {
                        clientIdError = err
                        onNotice(err)
                        return@SecondaryButton
                    }
                    onClientIdSave(clientIdDraft.trim())
                    onNotice("Google Drive Client ID 已保存")
                },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = if (showGuide) "收起配置指引" else "查看配置指引",
                onClick = { showGuide = !showGuide },
                modifier = Modifier.weight(1f)
            )
        }
        if (showGuide) {
            Text(
                text = "1. 在 Google Cloud Console 启用 Google Drive API；\n" +
                    "2. 创建「Android」类型 OAuth 客户端 ID，包名填 com.screentrace.app；\n" +
                    "3. 签名指纹 SHA-1 必须与当前安装包一致（正式 Release 版请填 Release Keystore SHA-1）；\n" +
                    "4. 固定回调 URI：${GoogleDriveOAuth.REDIRECT_URI}（已内置，无需手动配置）。",
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
        }

        // ---- 授权状态与登录/退出 ----
        Text(
            text = when {
                authBusy -> "状态：正在完成 Google 授权…"
                connected && accountEmail.isNotBlank() -> "状态：已连接（$accountEmail）"
                connected -> "状态：已连接 Google Drive"
                else -> "状态：未连接"
            },
            style = FreshType.body,
            color = if (connected) palette.primary else palette.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!connected) {
                SecondaryButton(
                    text = if (authBusy) "授权中…" else "使用 Google 账号授权登录",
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
                                    onNotice("未检测到可用浏览器，无法发起 Google 授权")
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                SecondaryButton(
                    text = if (busy) "请稍候…" else "测试连接",
                    enabled = !busy && !authBusy,
                    onClick = {
                        scope.launch {
                            busy = true
                            val result = onTestConnection()
                            busy = false
                            if (result is SyncResult.Ok) {
                                lastResult = null
                                onNotice("Google Drive 连接成功")
                            } else {
                                val msg = "测试失败：${(result as SyncResult.Err).kind.userMessage()}"
                                lastResult = msg to false
                                onNotice(msg)
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
                SecondaryButton(
                    text = "退出登录",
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
                    if (passphraseSaved) "Google Drive 加密口令（已启用，留空不改）"
                    else "Google Drive 加密口令（可选，至少 8 位）",
                    style = FreshType.label
                )
            },
            singleLine = true,
            isError = passphraseError != null,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = {
                Text(
                    passphraseError
                        ?: "与 WebDAV 加密口令完全独立；设置后上传自动使用 PBKDF2-SHA256 + AES-256-GCM 端到端加密",
                    style = FreshType.label
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = "保存加密口令",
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
                        onNotice("Google Drive 加密口令已保存")
                    }
                },
                modifier = Modifier.weight(1f)
            )
            if (passphraseSaved) {
                SecondaryButton(
                    text = "清除口令",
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
        Text(text = "手动同步", style = FreshType.body, color = palette.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = if (busy) "处理中…" else "上传备份",
                enabled = connected && !busy && !authBusy,
                onClick = {
                    scope.launch {
                        busy = true
                        val result = onUpload()
                        busy = false
                        if (result is SyncResult.Ok) {
                            lastResult = null
                            onNotice("已上传到 Google Drive 应用数据区")
                        } else {
                            val msg = "上传失败：${(result as SyncResult.Err).kind.userMessage()}"
                            lastResult = msg to false
                            onNotice(msg)
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = "从云端恢复",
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
                                    err.kind.userMessage()
                                }
                                "下载失败：$reason"
                            } else {
                                "远端备份不可用"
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
        Text(text = "自动同步（独立于 WebDAV）", style = FreshType.body, color = palette.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SyncFrequency.entries.take(3).forEach { frequency ->
                ChoiceChip(
                    label = frequency.label,
                    selected = frequency == syncFrequency,
                    onClick = { onFrequencyChange(frequency) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SyncFrequency.entries.drop(3).forEach { frequency ->
                ChoiceChip(
                    label = frequency.label,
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
            Text(text = "仅 Wi-Fi 下同步", style = FreshType.body, color = palette.onSurface)
            Switch(checked = syncWifiOnly, onCheckedChange = onWifiOnlyChange)
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // ---- 上次同步 ----
        Text(text = "上次同步", style = FreshType.body, color = palette.onSurface)
        Text(
            text = if (lastAt == null) {
                "从未同步"
            } else {
                "${formatDriveSyncTime(lastAt)} · ${lastMessage.ifEmpty { if (lastOk == true) "成功" else "失败" }}"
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
        Text(text = "设备", style = FreshType.body, color = palette.onSurface)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "本机：${deviceNickname.ifBlank { "未命名" }}",
                    style = FreshType.body,
                    color = palette.onSurface
                )
                Text(
                    text = "ID ${deviceIdShort.ifBlank { "—" }} · 独立备份目录",
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            SecondaryButton(
                text = if (editingName) "取消" else "改昵称",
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
                label = { Text("设备昵称", style = FreshType.label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            SecondaryButton(
                text = if (devicesBusy) "保存中…" else "保存昵称",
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
            text = when {
                devicesBusy -> "读取中…"
                devices == null -> "查看 Google Drive 设备备份"
                else -> "刷新设备列表"
            },
            enabled = connected && !devicesBusy && !authBusy,
            onClick = {
                scope.launch {
                    devicesBusy = true
                    val result = onListDevices()
                    devicesBusy = false
                    inspectText = null
                    if (result.error != null) {
                        deviceError = result.error.kind.userMessage()
                    } else {
                        deviceError = null
                        devices = result.devices
                    }
                }
            }
        )
        deviceError?.let {
            Text(text = "读取失败：$it", style = FreshType.label, color = palette.error)
        }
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
                            if (device.isLocal) append(" · 本机")
                            if (device.deviceId == currentDeviceId) append(" · 当前")
                        },
                        style = FreshType.body,
                        color = palette.onSurface
                    )
                    Text(
                        text = buildString {
                            if (!device.isLegacy && device.model == null) append("机型未知 · ")
                            append("${device.fileCount} 份备份 · ${device.latestName ?: "尚未上传"}")
                        },
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                }
                SecondaryButton(
                    text = "查看摘要",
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
                switchText = if (device.isLocal) "切回本机" else "切换到此设备",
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
            title = { Text("确认退出 Google Drive", style = FreshType.sectionTitle) },
            text = {
                Text(
                    "退出登录将清除本机保存的 Google OAuth 令牌，不会删除 Google Drive 云端已有备份，也不会影响 WebDAV 配置。",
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
                }) { Text("确认退出") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisconnect = false }) { Text("取消") }
            }
        )
    }

    pendingReplacePassphrase?.let { newPass ->
        AlertDialog(
            onDismissRequest = { pendingReplacePassphrase = null },
            containerColor = palette.panelSurface,
            title = { Text("确认更换 Google Drive 加密口令", style = FreshType.sectionTitle) },
            text = {
                Text(
                    "更换口令不会自动重新加密云端已有的旧备份；后续若需恢复旧备份，仍需输入原口令。确定替换吗？",
                    style = FreshType.body
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onPassphraseSet(newPass)
                    passphrase = ""
                    pendingReplacePassphrase = null
                    onNotice("Google Drive 新加密口令已保存")
                }) { Text("确认更换") }
            },
            dismissButton = {
                TextButton(onClick = { pendingReplacePassphrase = null }) { Text("取消") }
            }
        )
    }

    if (confirmClearPassphrase) {
        AlertDialog(
            onDismissRequest = { confirmClearPassphrase = false },
            containerColor = palette.panelSurface,
            title = { Text("确认清除 Google Drive 加密口令", style = FreshType.sectionTitle) },
            text = {
                Text(
                    "清除后后续上传将改为明文备份，云端已有加密备份不会被自动解密。确定清除吗？",
                    style = FreshType.body
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    passphrase = ""
                    passphraseError = null
                    confirmClearPassphrase = false
                    onPassphraseSet("")
                    onNotice("已清除 Google Drive 加密口令")
                }) { Text("确认清除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearPassphrase = false }) { Text("取消") }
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
