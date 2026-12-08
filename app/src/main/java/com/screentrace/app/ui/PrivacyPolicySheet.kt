package com.screentrace.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.SecondaryButton

/**
 * 批 14f（M4 P0-1）：离线内置隐私政策弹层，在「设置 → 关于与诊断」与首次引导页均可查阅。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivacyPolicySheet(onDismiss: () -> Unit) {
    val palette = LocalFreshPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.panelSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(text = "屏迹隐私政策", style = FreshType.sectionTitle, color = palette.onSurface)
            Text(
                text = "生效日期：2026 年 12 月 · 本页面完全离线可读，无需联网",
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
            PolicySection(
                title = "1. 本地优先与零第三方追踪",
                body = "屏迹（ScreenTrace）不接入任何广告、统计、埋点或第三方分析 SDK。" +
                    "你的屏幕使用时长、应用排行、解锁与通知计数全部存储在设备本地私有数据库中，" +
                    "并已禁用 Android 系统自动云备份（allowBackup=false）。"
            )
            PolicySection(
                title = "2. 所申请权限及最小用途",
                body = "• 使用情况访问（PACKAGE_USAGE_STATS）：读取应用前台时长与时段分布。\n" +
                    "• Shizuku 授权（可选主通道）：在本地以 shell 权限读取系统屏幕会话与解锁/通知事件，提升统计精度；不向外部传输任何系统日志。\n" +
                    "• 应用列表查询（QUERY_ALL_PACKAGES）：仅用于将系统包名解析为可读的应用名称与图标，不在本机外共享。\n" +
                    "• 通知权限（POST_NOTIFICATIONS）：仅在你主动开启周期总结提醒或 Shizuku 掉线提醒后发送本地通知。\n" +
                    "• 网络权限（INTERNET）：仅在你主动配置并触发 HTTPS WebDAV 云同步时直连你填写的个人云盘地址。"
            )
            PolicySection(
                title = "3. 云端同步与可选端到端加密",
                body = "云端同步默认关闭，仅支持 HTTPS 加密传输（如坚果云等主流 WebDAV 服务）。" +
                    "授权密码与可选端到端加密口令均通过 Android Keystore 加密存储在本机，不写入日志或备份文件。" +
                    "启用加密口令后，备份在离开设备前即使用 PBKDF2-SHA256 + AES-256-GCM 加密，云盘服务商无法读取明文内容。"
            )
            PolicySection(
                title = "4. 你的数据控制权",
                body = "你可以随时在「设置 → 备份与云端」导出 JSON/CSV/HTML 副本，或在「设置 → 采集与数据」管理统计排除名单；" +
                    "卸载应用即会清除本机全部本地数据库与加密凭据。"
            )
            PolicySection(
                title = "5. 开源项目与反馈渠道",
                body = "屏迹为个人维护的开源项目（Sunbeam-5/ScreenTrace），全部代码公开接受审计；" +
                    "如对数据口径或隐私边界有疑问，欢迎通过 GitHub Issues（github.com/Sunbeam-5/ScreenTrace/issues）反馈。"
            )
            SecondaryButton(
                text = "我知道了",
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 16.dp)
            )
        }
    }
}

@Composable
private fun PolicySection(title: String, body: String) {
    val palette = LocalFreshPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = title, style = FreshType.body, color = palette.onSurface)
        Text(text = body, style = FreshType.label, color = palette.onSurfaceVariant)
    }
}
