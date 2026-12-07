package com.screentrace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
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
    var url by remember(webdavUrl) { mutableStateOf(webdavUrl) }
    var username by remember(webdavUsername) { mutableStateOf(webdavUsername) }
    var remoteDir by remember(webdavRemoteDir) { mutableStateOf(webdavRemoteDir) }
    var password by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }
    var passphraseError by remember { mutableStateOf<String?>(null) }
    var pendingReplacePassphrase by remember { mutableStateOf<String?>(null) }
    var confirmClearPassphrase by remember { mutableStateOf(false) }

    SettingsGroup("云端同步 · WebDAV") {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("服务器地址", style = FreshType.label) },
            singleLine = true,
            supportingText = { Text("坚果云预置 ${WebDavProvider.JIANGUOYUN_URL}，可改任意 WebDAV", style = FreshType.label) },
            modifier = Modifier.fillMaxWidth()
        )
        assessWebDavSecurity(url).warningMessage?.let { warning ->
            Text(
                text = warning,
                style = FreshType.label,
                color = palette.overTarget
            )
        }
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("账号", style = FreshType.label) },
            singleLine = true,
            supportingText = { Text("坚果云为登录邮箱", style = FreshType.label) },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(if (passwordSaved) "授权密码（已保存，留空不改）" else "授权密码", style = FreshType.label) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = {
                Text("坚果云需在「安全选项」生成第三方应用授权密码，不是登录密码", style = FreshType.label)
            },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = remoteDir,
            onValueChange = { remoteDir = it },
            label = { Text("远端目录", style = FreshType.label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = passphrase,
            onValueChange = {
                passphrase = it
                passphraseError = null
            },
            label = {
                Text(
                    if (passphraseSaved) "云端加密口令（已启用，留空不改）" else "云端加密口令（可选，至少 8 位）",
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
                        ?: "设置后上传自动使用 PBKDF2-SHA256 + AES-256-GCM 端到端加密；跨设备恢复需输入同一口令，历史旧备份不会随口令更换而自动迁移",
                    style = FreshType.label
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (passphraseSaved) {
            SecondaryButton(
                text = "清除加密口令（改回明文上传）",
                onClick = { confirmClearPassphrase = true },
                modifier = Modifier.fillMaxWidth()
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = "保存配置",
                onClick = {
                    if (passphrase.isNotEmpty()) {
                        val err = BackupCrypto.validatePassphrase(passphrase)
                        if (err != null) {
                            passphraseError = err
                            onNotice(err)
                            return@SecondaryButton
                        }
                        if (passphraseSaved) {
                            pendingReplacePassphrase = passphrase
                            return@SecondaryButton
                        }
                        onPassphraseSet(passphrase)
                        passphrase = ""
                    }
                    onConfigChange(url, username, remoteDir)
                    if (password.isNotEmpty()) {
                        onPasswordSet(password)
                        password = ""
                    }
                    // CR-17：成功反馈走顶部自绘短时条（2.5s 自动消失）
                    onNotice("云端配置已保存")
                },
                modifier = Modifier.weight(1f)
            )
            SecondaryButton(
                text = if (busy) "请稍候…" else "测试连接",
                enabled = !busy,
                onClick = {
                    if (passphrase.isNotEmpty()) {
                        val err = BackupCrypto.validatePassphrase(passphrase)
                        if (err != null) {
                            passphraseError = err
                            onNotice(err)
                            return@SecondaryButton
                        }
                    }
                    scope.launch {
                        busy = true
                        onConfigChange(url, username, remoteDir)
                        if (password.isNotEmpty()) onPasswordSet(password)
                        if (passphrase.isNotEmpty() && !passphraseSaved) {
                            onPassphraseSet(passphrase)
                            passphrase = ""
                        }
                        val result = onTestConnection()
                        busy = false
                        if (result is SyncResult.Ok) {
                            lastResult = null
                            onNotice("连接成功")
                        } else {
                            val msg = "测试失败：${(result as SyncResult.Err).kind.userMessage()}"
                            lastResult = msg to false
                            onNotice(msg)
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // 手动上传 / 从云端恢复
        Text(text = "手动同步", style = FreshType.body, color = palette.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                text = if (busy) "处理中…" else "上传备份",
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        val result = onUpload()
                        busy = false
                        if (result is SyncResult.Ok) {
                            lastResult = null
                            onNotice("已上传到本设备目录 devices/")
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
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        val downloaded = onDownload()
                        busy = false
                        val file = downloaded.file
                        if (file != null && downloaded.summary != null) {
                            lastResult = null // 恢复策略弹层本身就是反馈，不重复提示
                            onDownloadedReady(file, downloaded.summary!!)
                        } else {
                            val err = downloaded.error
                            val msg = if (err is SyncResult.Err) {
                                val reason = if (err.kind == SyncFailure.DECRYPT && err.detail.isNotBlank()) err.detail else err.kind.userMessage()
                                "下载失败：$reason"
                            } else "远端备份不可用"
                            lastResult = msg to false
                            onNotice(msg)
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        // 失败详情就地保留（成功反馈已由 Toast 轻提示，不再留横幅）
        lastResult?.let { (message, _) ->
            Text(
                text = message,
                style = FreshType.label,
                color = palette.error
            )
        }

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // 自动同步（§5.10：默认关闭；仅 Wi-Fi 默认开）。真机反馈 #2：五个 chip
        // 强挤一行会把「每次成功拉取后」折成两行、卡片高矮不齐——改两行自适应宽度
        Text(text = "自动同步", style = FreshType.body, color = palette.onSurface)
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
        Text(
            text = "自动备份带时间戳与设备短 ID，仅保留最近 5 份（只清本设备目录）；手动上传的固定文件不受清理影响。",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // 上次同步状态（失败静默展示，§5.10 不弹窗）
        Text(text = "上次同步", style = FreshType.body, color = palette.onSurface)
        Text(
            text = if (lastAt == null) "从未同步" else "${formatSyncTime(lastAt)} · ${lastMessage.ifEmpty { if (lastOk == true) "成功" else "失败" }}",
            style = FreshType.label,
            color = if (lastOk == false) palette.error else palette.onSurfaceVariant
        )

        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.track)
        )

        // §5.10 批 C：设备卡片。切换查看只读——不写本机库、不自动合并、不提供跨设备恢复入口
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
                devices == null -> "查看所有设备的备份"
                else -> "刷新设备列表"
            },
            enabled = !devicesBusy,
            onClick = {
                scope.launch {
                    devicesBusy = true
                    val result = onListDevices()
                    devicesBusy = false
                    inspectText = null
                    if (result.error != null) {
                        deviceError = result.error?.kind?.userMessage() ?: "远端不可达"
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
                        // CR-21 ①：label 已是「机型优先」的显示名；LEGACY_LABEL 已含「旧备份」，
                        // 不再重复追加后缀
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
                            // §5.10 批 C / §5.2 批 D：云同步页卡片与顶栏设备面板共用一份只读摘要
                            inspectText = deviceBackupSummary(downloaded)
                        }
                    }
                )
            }
            // CR-21 ②③：与顶栏设备面板同一套动作（切换 / 合并，二次确认共用同一个弹层）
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
                // 与顶栏设备面板同口径：卡片窄，并排时「合并到本机 / 切换到此设备」会折行
                // （真机实测），纵向一行一个才不折
                stacked = true
            )
        }
        inspectText?.let {
            Text(text = it, style = FreshType.label, color = palette.onSurfaceVariant)
        }
        Text(
            text = "升级前的旧备份归「未知设备」，原地保留不迁移；「切换到此设备」把它的数据拉到本地并整页切换，「合并到本机」按累加口径并入本机数据（旧设备数据单独保留）。",
            style = FreshType.label,
            color = palette.onSurfaceVariant
        )
    }

    pendingReplacePassphrase?.let { newPass ->
        AlertDialog(
            onDismissRequest = { pendingReplacePassphrase = null },
            title = { Text("确认更换加密口令", style = FreshType.sectionTitle) },
            text = {
                Text(
                    "更换口令不会自动重新加密云端已有的旧备份；后续若需恢复旧备份，仍需输入原口令。确定替换为新口令吗？",
                    style = FreshType.body
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onPassphraseSet(newPass)
                    onConfigChange(url, username, remoteDir)
                    if (password.isNotEmpty()) {
                        onPasswordSet(password)
                        password = ""
                    }
                    passphrase = ""
                    pendingReplacePassphrase = null
                    onNotice("云端配置与新加密口令已保存")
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
            title = { Text("确认清除加密口令", style = FreshType.sectionTitle) },
            text = {
                Text(
                    "清除后后续上传将改为明文备份，但云端已有的加密备份不会被自动解密，恢复时仍需重新输入原口令。确定清除吗？",
                    style = FreshType.body
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    passphrase = ""
                    passphraseError = null
                    confirmClearPassphrase = false
                    onPassphraseSet("")
                    onNotice("已清除云端加密口令")
                }) { Text("确认清除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearPassphrase = false }) { Text("取消") }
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
