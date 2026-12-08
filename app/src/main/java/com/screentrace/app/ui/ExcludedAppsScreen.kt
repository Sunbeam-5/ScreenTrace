package com.screentrace.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.screentrace.app.contract.AppCategoryRow
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.AppIcon
import com.screentrace.app.uikit.EmptyState
import com.screentrace.app.uikit.ErrorRetry
import com.screentrace.app.uikit.FreshCard
import com.screentrace.app.uikit.LoadingSkeleton

/**
 * 批 14d（2A）：统计排除列表管理页（设置 -> 采集与数据 -> 统计排除列表）。
 *
 * 排除仅影响应用维度展示（今日应用构成、排行、周期总结与长图的应用列表），
 * 不删改底层原始入库数据，也不扣减设备物理亮屏总时长；随时关闭开关即可恢复历史展示。
 */
@Composable
fun ExcludedAppsScreen(
    state: LoadState<List<AppCategoryRow>>,
    excludedPackages: Set<String>,
    onToggleExcluded: (String, Boolean) -> Unit,
    onOpenAppDetail: (String, String) -> Unit,
    onRetry: () -> Unit
) {
    val palette = LocalFreshPalette.current
    var query by rememberSaveable { mutableStateOf("") }

    when {
        state.data != null -> {
            val allRows = state.data
            if (allRows.isEmpty()) {
                EmptyState(
                    title = "暂无应用记录",
                    description = "完成首次拉取后，可以在这里配置不计入应用排行展示的排除名单"
                )
                return
            }
            val needle = query.trim().lowercase()
            val filtered = remember(allRows, excludedPackages, needle) {
                allRows
                    .filter { row ->
                        needle.isEmpty() ||
                            row.name.lowercase().contains(needle) ||
                            row.pkg.lowercase().contains(needle)
                    }
                    .sortedWith(
                        compareByDescending<AppCategoryRow> { it.pkg in excludedPackages }
                            .thenBy { it.name.lowercase() }
                    )
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FreshCard(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (excludedPackages.isEmpty()) {
                            "当前未排除任何应用"
                        } else {
                            "已排除 ${excludedPackages.size} 个应用"
                        },
                        style = FreshType.sectionTitle,
                        color = palette.onSurface
                    )
                    Text(
                        text = "仅隐藏于应用构成与排行列表，不删改底层原始数据，也不扣减设备物理总亮屏时长；随时可取消排除恢复历史展示。",
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    placeholder = { Text("搜索应用名称或包名", style = FreshType.label) }
                )

                if (filtered.isEmpty()) {
                    EmptyState(
                        title = "没有匹配的应用",
                        description = "试试其他关键词或清空搜索框"
                    )
                } else {
                    // 首帧仅组合可见的 12 行，等 240ms 转场动画落定后再补齐余下应用，保证进场顺滑不掉帧
                    var renderAll by remember { mutableStateOf(filtered.size <= 12) }
                    androidx.compose.runtime.LaunchedEffect(filtered.size) {
                        if (!renderAll) {
                            kotlinx.coroutines.delay(240)
                            renderAll = true
                        }
                    }
                    val visibleFiltered = if (renderAll || query.isNotBlank()) filtered else filtered.take(12)
                    FreshCard(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        visibleFiltered.forEach { row ->
                            val isExcluded = row.pkg in excludedPackages
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onOpenAppDetail(row.pkg, row.name) }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                AppIcon(pkg = row.pkg, name = row.name, size = 36.dp)
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = row.name,
                                        style = FreshType.body,
                                        color = palette.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${row.category.label} · ${row.pkg}",
                                        style = FreshType.label,
                                        color = palette.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = isExcluded,
                                    onCheckedChange = { checked -> onToggleExcluded(row.pkg, checked) }
                                )
                            }
                        }
                    }
                }
            }
        }
        state.loading -> LoadingSkeleton()
        state.error != null -> ErrorRetry(message = state.error, onRetry = onRetry)
        else -> EmptyState(title = "暂无应用记录")
    }
}
