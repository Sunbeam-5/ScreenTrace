package com.screentrace.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
import com.screentrace.app.contract.AppCategory
import com.screentrace.app.contract.AppCategoryRow
import com.screentrace.app.data.prefs.CustomCategoryRules
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.uikit.AppIcon
import com.screentrace.app.uikit.EmptyState
import com.screentrace.app.uikit.ErrorRetry
import com.screentrace.app.uikit.FreshCard
import com.screentrace.app.uikit.LoadingSkeleton
import com.screentrace.app.uikit.PrimaryButton
import com.screentrace.app.uikit.SecondaryButton

/**
 * §5.8「权限与数据」组：应用分类管理（二级页）。
 *
 * v1.1.0：支持自定义应用分类（新增 / 重命名 / 删除），分类覆盖值在读取层叠到
 * 排行、详情、排除页与 HTML 报告上，并随备份一起带走（§4）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AppCategoryScreen(
    state: LoadState<List<AppCategoryRow>>,
    customCategories: List<String> = emptyList(),
    onSetCategory: (String, AppCategory) -> Unit,
    onSetCustomCategory: (String, String) -> Unit = { _, _ -> },
    onAddCustomCategory: (String) -> Unit = {},
    onRenameCustomCategory: (String, String) -> Unit = { _, _ -> },
    onDeleteCustomCategory: (String) -> Unit = {},
    onRetry: () -> Unit
) {
    val palette = LocalFreshPalette.current
    var editing by remember { mutableStateOf<AppCategoryRow?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var managingCustom by remember { mutableStateOf<String?>(null) }
    var renamingCustom by remember { mutableStateOf<String?>(null) }
    var deletingCustom by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 自定义分类管理卡
        FreshCard(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.app_detail_custom_categories),
                    style = FreshType.sectionTitle,
                    color = palette.onSurface
                )
                Text(
                    text = "${customCategories.size}/${CustomCategoryRules.MAX_COUNT}",
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
            }
            Text(
                text = stringResource(
                    if (customCategories.isEmpty()) R.string.cat_custom_empty_hint
                    else R.string.cat_custom_manage_hint
                ),
                style = FreshType.label,
                color = palette.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                customCategories.forEach { name ->
                    val itemCd = stringResource(R.string.cat_custom_item_cd, name)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50.dp))
                            .background(palette.primaryContainer)
                            .semantics {
                                role = Role.Button
                                contentDescription = itemCd
                            }
                            .clickable { managingCustom = name }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = name,
                            style = FreshType.label,
                            color = palette.onPrimaryContainer
                        )
                    }
                }
                if (customCategories.size < CustomCategoryRules.MAX_COUNT) {
                    val addCd = stringResource(R.string.cat_custom_add_cd)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50.dp))
                            .background(palette.track)
                            .semantics {
                                role = Role.Button
                                contentDescription = addCd
                            }
                            .clickable { showAddDialog = true }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.cat_custom_add_btn),
                            style = FreshType.label,
                            color = palette.primary
                        )
                    }
                }
            }
        }

        when {
            state.data != null -> {
                val rows = state.data
                if (rows.isEmpty()) {
                    EmptyState(
                        title = stringResource(R.string.cat_apps_empty_title),
                        description = stringResource(R.string.cat_apps_empty_desc)
                    )
                } else {
                    var renderAll by remember { mutableStateOf(rows.size <= 12) }
                    androidx.compose.runtime.LaunchedEffect(rows.size) {
                        if (!renderAll) {
                            kotlinx.coroutines.delay(240)
                            renderAll = true
                        }
                    }
                    val visibleRows = if (renderAll) rows else rows.take(12)
                    Text(
                        text = stringResource(R.string.cat_apps_count_hint, rows.size),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant
                    )
                    visibleRows.forEach { row ->
                        CategoryRow(row = row, onClick = { editing = row })
                    }
                }
            }
            state.error != null -> ErrorRetry(message = state.error, onRetry = onRetry)
            else -> LoadingSkeleton()
        }
    }

    val target = editing
    if (target != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { editing = null },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = palette.panelSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(text = target.name, style = FreshType.sectionTitle, color = palette.onSurface)
                Text(
                    text = target.pkg,
                    style = FreshType.label,
                    color = palette.onSurfaceVariant
                )
                if (customCategories.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.cat_section_custom),
                        style = FreshType.label,
                        color = palette.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    customCategories.forEach { customName ->
                        CategoryOption(
                            label = customName,
                            selected = target.customCategoryName == customName,
                            onClick = {
                                onSetCustomCategory(target.pkg, customName)
                                editing = null
                            }
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.cat_section_builtin),
                    style = FreshType.label,
                    color = palette.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
                AppCategory.entries.forEach { category ->
                    CategoryOption(
                        label = category.localizedLabel(),
                        selected = target.customCategoryName == null && category == target.category,
                        onClick = {
                            onSetCategory(target.pkg, category)
                            editing = null
                        }
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        var input by remember { mutableStateOf("") }
        val error = remember(input, customCategories) {
            if (input.isEmpty()) null else CustomCategoryRules.validate(CustomCategoryRules.normalize(input), customCategories)
        }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            containerColor = palette.panelSurface,
            title = { Text(stringResource(R.string.cat_new_dialog_title), style = FreshType.sectionTitle, color = palette.onSurface) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { if (it.length <= CustomCategoryRules.MAX_LENGTH + 4) input = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.cat_new_input_label, CustomCategoryRules.MAX_LENGTH)) },
                        isError = error != null
                    )
                    if (error != null) {
                        Text(text = error, style = FreshType.label, color = palette.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = input.isNotBlank() && error == null,
                    onClick = {
                        onAddCustomCategory(input)
                        showAddDialog = false
                    }
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("取消") }
            }
        )
    }

    val currentCustom = managingCustom
    if (currentCustom != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { managingCustom = null },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = palette.panelSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "管理分类「$currentCustom」",
                    style = FreshType.sectionTitle,
                    color = palette.onSurface
                )
                PrimaryButton(
                    text = "重命名",
                    onClick = {
                        managingCustom = null
                        renamingCustom = currentCustom
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                SecondaryButton(
                    text = "删除分类",
                    onClick = {
                        managingCustom = null
                        deletingCustom = currentCustom
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    val toRename = renamingCustom
    if (toRename != null) {
        var input by remember(toRename) { mutableStateOf(toRename) }
        val error = remember(input, customCategories, toRename) {
            val clean = CustomCategoryRules.normalize(input)
            if (clean == toRename) null else CustomCategoryRules.validate(clean, customCategories, ignoreName = toRename)
        }
        AlertDialog(
            onDismissRequest = { renamingCustom = null },
            containerColor = palette.panelSurface,
            title = { Text("重命名分类", style = FreshType.sectionTitle, color = palette.onSurface) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { if (it.length <= CustomCategoryRules.MAX_LENGTH + 4) input = it },
                        singleLine = true,
                        label = { Text("新名称（1–${CustomCategoryRules.MAX_LENGTH} 字）") },
                        isError = error != null
                    )
                    if (error != null) {
                        Text(text = error, style = FreshType.label, color = palette.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = input.isNotBlank() && error == null,
                    onClick = {
                        onRenameCustomCategory(toRename, input)
                        renamingCustom = null
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renamingCustom = null }) { Text("取消") }
            }
        )
    }

    val toDelete = deletingCustom
    if (toDelete != null) {
        AlertDialog(
            onDismissRequest = { deletingCustom = null },
            containerColor = palette.panelSurface,
            title = { Text("删除「$toDelete」？", style = FreshType.sectionTitle, color = palette.onSurface) },
            text = {
                Text(
                    text = "删除后不会丢任何使用记录，原来归到该分类的应用会自动回到默认内置分类。",
                    style = FreshType.body,
                    color = palette.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteCustomCategory(toDelete)
                        deletingCustom = null
                    }
                ) { Text("删除", color = palette.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletingCustom = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun CategoryRow(row: AppCategoryRow, onClick: () -> Unit) {
    val palette = LocalFreshPalette.current
    val isCustom = row.customCategoryName != null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(palette.surface)
            .semantics {
                role = Role.Button
                contentDescription = "${row.name}，当前分类 ${row.categoryLabel}，点击修改"
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AppIcon(pkg = row.pkg, name = row.name, size = 34.dp)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.name,
                style = FreshType.body,
                color = palette.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = row.pkg,
                style = FreshType.label,
                color = palette.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50.dp))
                .background(if (isCustom) palette.primaryContainer else palette.track)
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text(
                text = row.categoryLabel,
                style = FreshType.label,
                color = if (isCustom) palette.onPrimaryContainer else palette.primary
            )
        }
    }
}

@Composable
private fun CategoryOption(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalFreshPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) palette.primaryContainer else palette.track)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            Modifier
                .size(if (selected) 10.dp else 6.dp)
                .clip(CircleShape)
                .background(if (selected) palette.primary else palette.onSurfaceVariant)
        )
        Text(
            text = label,
            style = FreshType.body,
            color = if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant
        )
    }
}
