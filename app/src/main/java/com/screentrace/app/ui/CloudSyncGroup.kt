package com.screentrace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import com.screentrace.app.uikit.DangerButton
import com.screentrace.app.uikit.FreshDivider
import com.screentrace.app.uikit.FreshSwitch
import com.screentrace.app.uikit.FreshTextField
import com.screentrace.app.uikit.PrimaryButton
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
import com.screentrace.app.data.backup.BackupFile
import com.screentrace.app.data.backup.BackupSummary
import com.screentrace.app.data.prefs.SyncFrequency
import com.screentrace.app.data.sync.BackupCrypto
import com.screentrace.app.data.sync.SyncFailure
import com.screentrace.app.data.sync.SyncManager
import com.screentrace.app.data.sync.SyncResult
import com.screentrace.app.data.sync.WebDavProvider
import com.screentrace.app.data.sync.assessWebDavSecurity
import com.screentrace.app.data.sync.deviceBackupSummary
import com.screentrace.app.data.sync.userMessage
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.theme.ScreenTimeTheme
import com.screentrace.app.uikit.SecondaryButton
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

/**
 * §5.10 设置页「云端同步 · WebDAV」卡片：配置、测试连接、手动上传、从云端恢复、
 * 自动同步频率与仅 Wi-Fi、上次同步时间与结果（失败静默展示不弹窗）。
 *
 * 恢复走**统一恢复流程**：下载 → 摘要 → 复用本地恢复的策略二选一 UI（覆盖红色警示 /
 * 合并默认）→ `BackupRepository.restore` 单事务（8b 硬原则：远端数据必过
 * IngestSanity，本组不直写库）。坚果云密码为「第三方应用授权密码」，存
 * EncryptedSharedPreferences，不进日志/备份。
 */
@Composable
fun CloudSyncGroup(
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
    onConfigChange: (String, String, String) -> Unit,
    onPasswordSet: (String) -> Unit,
    onPassphraseSet: (String) -> Unit = {},
    onFrequencyChange: (SyncFrequency) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onTestConnection: suspend () -> SyncResult,
    onUpload: suspend () -> SyncResult,
    onDownload: suspend () -> SyncManager.DownloadedBackup,
    /** 下载成功后交给本地恢复的策略二选一流程（同一套 UI、同一入口）。 */
    onDownloadedReady: (BackupFile, BackupSummary) -> Unit,
    // CR-15 ③ 批 C：设备卡片（本机昵称可改，其它设备只读查看）
    deviceNickname: String,
    deviceIdShort: String,
    onDeviceNicknameChange: suspend (String) -> Unit,
    onListDevices: suspend () -> SyncManager.DevicesResult,
    onInspectDevice: suspend (String) -> SyncManager.DownloadedBackup,
    // CR-21 ①③：机型显示 + 当前设备标记；②③：两处入口共用的切换 / 合并逻辑
    currentDeviceId: String,
    onSwitchDevice: suspend (String) -> String,
    onMergeDevice: suspend (String) -> String,
    onNotice: (String) -> Unit
) {
    val palette = LocalFreshPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    // 真机反馈 #1：全局提示条被二级页覆盖层遮挡、看不见——操作结果必须**就地**显示
    var lastResult by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    // 批 C：设备列表只在用户点开时拉，不进页面就发网络请求（§5.10 网络边界）
    var editingName by remember { mutableStateOf(false) }
    var nameDraft by remember(deviceNickname) { mutableStateOf(deviceNickname) }
    var devices by remember { mutableStateOf<List<SyncManager.DeviceBackup>?>(null) }
    var devicesBusy by remember { mutableStateOf(false) }
    var deviceError by remember { mutableStateOf<String?>(null) }
    var inspectText by remember { mutableStateOf<String?>(null) }
    // CR-21 ②：合并确认弹层（与顶栏设备面板共用同一个）
    var mergeTarget by remember { mutableStateOf<SyncManager.DeviceBackup?>(null) }

    // 配置草稿：改动后需点「保存配置」落盘（避免每敲一个字符写 DataStore）
    val isConfigured = webdavUrl.isNotBlank() && webdavUsername.isNotBlank() && passwordSaved
    var editingConfig by remember(isConfigured) { mutableStateOf(!isConfigured) }
    var url by remember(webdavUrl) { mutableStateOf(webdavUrl) }
    var username by remember(webdavUsername) { mutableStateOf(webdavUsername) }
    var remoteDir by remember(webdavRemoteDir) { mutableStateOf(webdavRemoteDir) }
    var password by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var passphraseError by remember { mutableStateOf<String?>(null) }
    var pendingReplacePassphrase by remember { mutableStateOf<String?>(null) }
    var confirmClearPassphrase by remember { mutableStateOf(false) }

    // 卡片 1：连接状态卡（已配置默认折叠，U-06）或按需展开的编辑表单
    SettingsGroup(
        title = stringResource(R.string.sync_webdav_group_title),
        helpTitle = stringResource(R.string.sync_webdav_help_title),
        helpBody = stringResource(R.string.sync_webdav_help_body, WebDavProvider.JIANGUOYUN_URL)
    ) {
        if (isConfigured && !editingConfig) {
            val statusOk = lastOk != false
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surfaceVariant.copy(alpha = 0.55f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = maskWebDavEndpoint(webdavUrl),
                        style = FreshType.body,
                        color = palette.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (statusOk) palette.primaryContainer
                                else palette.error.copy(alpha = 0.14f)
                            )
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = stringResource(
                                if (statusOk) R.string.cloud_status_connected else R.string.cloud_status_fail
                            ),
                            style = FreshType.label,
                            color = if (statusOk) palette.onPrimaryContainer else palette.error
                        )
                    }
                }
                Text(
                    text = buildString {
                        append(maskAccountLabel(webdavUsername))
                        if (passphraseSaved) {
                            append(" · ")
                            append(stringResource(R.string.sync_e2e_badge))
                        }
                    },
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
                Text(
                    text = if (lastAt == null) {
                        stringResource(R.string.sync_never)
                    } else {
                        "${formatSyncTime(lastAt)} · ${lastMessage.ifEmpty { if (lastOk == true) "OK" else "Error" }}"
                    },
                    style = FreshType.label,
                    color = if (lastOk == false) palette.error else palette.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(
                    text = stringResource(R.string.sync_edit_config_btn),
                    onClick = { editingConfig = true },
                    modifier = Modifier.weight(1f)
                )
                SecondaryButton(
                    text = stringResource(if (busy) R.string.sync_please_wait else R.string.sync_test_btn),
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            val result = onTestConnection()
                            busy = false
                            if (result is SyncResult.Ok) {
                                lastResult = null
                                onNotice(context.getString(R.string.sync_test_ok))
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
            }
        } else {
            FreshTextField(
                value = url,
                onValueChange = { url = it },
                label = stringResource(R.string.sync_webdav_url_label),
                placeholder = WebDavProvider.JIANGUOYUN_URL,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            assessWebDavSecurity(url).warningMessage?.let { warning ->
                Text(
                    text = warning,
                    style = FreshType.label,
                    color = palette.overTarget
                )
            }
            FreshTextField(
                value = username,
                onValueChange = { username = it },
                label = stringResource(R.string.sync_webdav_user_label),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FreshTextField(
                value = password,
                onValueChange = { password = it },
                label = stringResource(
                    if (passwordSaved) R.string.sync_webdav_pwd_saved else R.string.sync_webdav_pwd_label
                ),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            FreshTextField(
                value = remoteDir,
                onValueChange = { remoteDir = it },
                label = stringResource(R.string.sync_webdav_dir_label),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FreshTextField(
                value = passphrase,
                onValueChange = {
                    passphrase = it
                    passphraseError = null
                },
                label = stringResource(
                    if (passphraseSaved) R.string.sync_passphrase_saved else R.string.sync_passphrase_label
                ),
                singleLine = true,
                isError = passphraseError != null,
                errorText = passphraseError,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    text = stringResource(R.string.sync_save_config_btn),
                    onClick = {
                        if (passphrase.isNotEmpty()) {
                            val err = BackupCrypto.validatePassphrase(passphrase)
                            if (err != null) {
                                passphraseError = err
                                onNotice(err)
                                return@PrimaryButton
                            }
                            if (passphraseSaved) {
                                pendingReplacePassphrase = passphrase
                                return@PrimaryButton
                            }
                            onPassphraseSet(passphrase)
                            passphrase = ""
                        }
                        onConfigChange(url, username, remoteDir)
                        val savedPwd = password.isNotEmpty()
                        if (savedPwd) {
                            onPasswordSet(password)
                            password = ""
                        }
                        if (url.isNotBlank() && username.isNotBlank() && (passwordSaved || savedPwd)) {
                            editingConfig = false
                        }
                        // CR-17：成功反馈走顶部自绘短时条（2.5s 自动消失）
                        onNotice(context.getString(R.string.sync_config_saved))
                    },
                    modifier = Modifier.weight(1f)
                )
                SecondaryButton(
                    text = stringResource(
                        if (busy) R.string.sync_please_wait
                        else R.string.sync_test_btn
                    ),
                    enabled = !busy,
                    onClick = {
                        val hasUnsavedPassphrase = passphrase.isNotEmpty()
                        scope.launch {
                            busy = true
                            onConfigChange(url, username, remoteDir)
                            if (password.isNotEmpty()) {
                                onPasswordSet(password)
                                password = ""
                            }
                            val result = onTestConnection()
                            busy = false
                            if (result is SyncResult.Ok) {
                                lastResult = null
                                onNotice(
                                    context.getString(
                                        if (hasUnsavedPassphrase) R.string.sync_test_ok_unsaved_pass
                                        else R.string.sync_test_ok
                                    )
                                )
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
            }
            if (passphraseSaved) {
                DangerButton(
                    text = stringResource(R.string.sync_clear_passphrase_btn),
                    onClick = { confirmClearPassphrase = true },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (isConfigured) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center
                ) {
                    TextButton(onClick = { editingConfig = false }) {
                        Text(
                            text = stringResource(R.string.sync_done_editing_btn),
                            style = FreshType.label,
                            color = palette.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    // 卡片 2：手动与自动同步（U-09 每卡单主按钮 + U-11 语义分组）
    SettingsGroup(stringResource(R.string.sync_manual_title)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(
                text = stringResource(
                    if (busy) R.string.sync_processing
                    else R.string.sync_upload_btn
                ),
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        val result = onUpload()
                        busy = false
                        if (result is SyncResult.Ok) {
                            lastResult = null
                            onNotice(context.getString(R.string.sync_upload_ok_webdav))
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
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        val downloaded = onDownload()
                        busy = false
                        val file = downloaded.file
                        val summary = downloaded.summary
                        if (file != null && summary != null) {
                            lastResult = null // 恢复策略弹层本身就是反馈，不重复提示
                            onDownloadedReady(file, summary)
                        } else {
                            val err = downloaded.error
                            val msg = if (err is SyncResult.Err) {
                                val reason = if (err.kind == SyncFailure.DECRYPT && err.detail.isNotBlank()) err.detail else err.kind.localizedMessage(context)
                                context.getString(R.string.sync_download_failed, reason)
                            } else context.getString(R.string.sync_remote_unavailable)
                            lastResult = msg to false
                            onNotice(msg)
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        // 失败详情就地保留
        lastResult?.let { (message, _) ->
            Text(
                text = message,
                style = FreshType.label,
                color = palette.error
            )
        }

        FreshDivider()

        // 自动同步（§5.10：默认关闭；仅 Wi-Fi 默认开）。真机反馈 #2：两行自适应宽度
        Text(
            text = stringResource(R.string.sync_auto_title),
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
                text = stringResource(R.string.sync_wifi_only),
                style = FreshType.body,
                color = palette.onSurface
            )
            FreshSwitch(checked = syncWifiOnly, onCheckedChange = onWifiOnlyChange)
        }

        FreshDivider()

        // 上次同步状态（失败静默展示，§5.10 不弹窗）
        Text(
            text = stringResource(R.string.sync_last_title),
            style = FreshType.body,
            color = palette.onSurface
        )
        Text(
            text = if (lastAt == null) {
                stringResource(R.string.sync_never)
            } else {
                "${formatSyncTime(lastAt)} · ${lastMessage.ifEmpty { if (lastOk == true) "OK" else "Error" }}"
            },
            style = FreshType.label,
            color = if (lastOk == false) palette.error else palette.onSurfaceVariant
        )
    }

    // 卡片 3：设备管理（U-11 独立分组卡片）
    SettingsGroup(stringResource(R.string.sync_devices_title)) {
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
            FreshTextField(
                value = nameDraft,
                onValueChange = { nameDraft = it },
                label = stringResource(R.string.sync_nickname_label),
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
                    devices == null -> R.string.sync_view_all_devices
                    else -> R.string.sync_refresh_devices
                }
            ),
            enabled = !devicesBusy,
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
                        // CR-21 ①：label 已是「机型优先」的显示名；LEGACY_LABEL 已含「旧备份」，
                        // 不再重复追加后缀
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
                            // §5.10 批 C / §5.2 批 D：云同步页卡片与顶栏设备面板共用一份只读摘要
                            inspectText = deviceBackupSummary(downloaded)
                        }
                    }
                )
            }
            // CR-21 ②③：与顶栏设备面板同一套动作（切换 / 合并，二次确认共用同一个弹层）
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
                // 与顶栏设备面板同口径：卡片窄，并排时「合并到本机 / 切换到此设备」会折行
                // （真机实测），纵向一行一个才不折
                stacked = true
            )
        }
        inspectText?.let {
            Text(text = it, style = FreshType.label, color = palette.onSurfaceVariant)
        }
        Text(
            text = stringResource(R.string.sync_legacy_note),
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }

    pendingReplacePassphrase?.let { newPass ->
        AlertDialog(
            onDismissRequest = { pendingReplacePassphrase = null },
            title = { Text(stringResource(R.string.sync_replace_pass_title), style = FreshType.sectionTitle) },
            text = {
                Text(
                    stringResource(R.string.sync_replace_pass_body),
                    style = FreshType.body
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val savedPwd = password.isNotEmpty()
                    onPassphraseSet(newPass)
                    onConfigChange(url, username, remoteDir)
                    if (savedPwd) {
                        onPasswordSet(password)
                        password = ""
                    }
                    passphrase = ""
                    pendingReplacePassphrase = null
                    if (url.isNotBlank() && username.isNotBlank() && (passwordSaved || savedPwd)) {
                        editingConfig = false
                    }
                    onNotice(context.getString(R.string.sync_replace_pass_done))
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
            title = { Text(stringResource(R.string.sync_clear_pass_title), style = FreshType.sectionTitle) },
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
                    onNotice(context.getString(R.string.sync_clear_pass_done))
                }) { Text(stringResource(R.string.sync_clear_pass_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearPassphrase = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // CR-21 ②：合并二次确认（与顶栏设备面板共用同一个弹层）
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

private fun formatSyncTime(ms: Long): String =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

@Preview(widthDp = 360, showBackground = true, name = "CloudSyncStatusCard")
@Composable
private fun CloudSyncStatusCardPreview() {
    ScreenTimeTheme {
        val palette = LocalFreshPalette.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surfaceVariant.copy(alpha = 0.55f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = maskWebDavEndpoint("https://dav.jianguoyun.com/dav/ScreenTrace/"),
                        style = FreshType.body,
                        color = palette.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(palette.primaryContainer)
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "已连接",
                            style = FreshType.label,
                            color = palette.onPrimaryContainer
                        )
                    }
                }
                Text(
                    text = "${maskAccountLabel("alice@example.com")} · 端到端加密",
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
                Text(
                    text = "2026-12-22 10:30 · 成功",
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(
                    text = "编辑配置",
                    onClick = {},
                    modifier = Modifier.weight(1f)
                )
                SecondaryButton(
                    text = "测试连接",
                    onClick = {},
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
