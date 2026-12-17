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
import androidx.compose.ui.res.stringResource
import com.screentrace.app.R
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
            Text(text = stringResource(R.string.privacy_title), style = FreshType.sectionTitle, color = palette.onSurface)
            Text(
                text = stringResource(R.string.privacy_effective),
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
            PolicySection(
                title = stringResource(R.string.privacy_s1_title),
                body = stringResource(R.string.privacy_s1_body)
            )
            PolicySection(
                title = stringResource(R.string.privacy_s2_title),
                body = stringResource(R.string.privacy_s2_body)
            )
            PolicySection(
                title = stringResource(R.string.privacy_s3_title),
                body = stringResource(R.string.privacy_s3_body)
            )
            PolicySection(
                title = stringResource(R.string.privacy_s4_title),
                body = stringResource(R.string.privacy_s4_body)
            )
            PolicySection(
                title = stringResource(R.string.privacy_s5_title),
                body = stringResource(R.string.privacy_s5_body)
            )
            SecondaryButton(
                text = stringResource(R.string.privacy_ack),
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
