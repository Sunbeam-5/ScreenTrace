package com.screentrace.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import com.screentrace.app.uikit.FreshTextField
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.screentrace.app.R
import com.screentrace.app.contract.DateSelection
import com.screentrace.app.theme.FreshType
import com.screentrace.app.theme.LocalFreshPalette
import com.screentrace.app.theme.ScreenTimeTheme
import com.screentrace.app.uikit.PrimaryButton
import com.screentrace.app.uikit.SegmentedControl
import com.screentrace.app.uikit.SelectableMonthGrid
import com.screentrace.app.uikit.SelectableMonthMath
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/**
 * CR-14：日期弹层按入口页面裁剪选项；**CR-16：裁剪判据统一为「归属状态」**。
 * - [DAY]：今天 / 昨天 / 指定单日（今日页、日历页，以及**从今日页进入**的排行 / 解锁详情 / 通知详情）；
 * - [RANGE]：近 7 天 / 近 30 天 / 本周 / 本月 / 自定义区间（统计页，以及**从统计页进入**的上述二级页）；
 * - [FULL]：无归属页面的兜底集合，正常不会被渲染（设置等页没有日期按钮）。
 * 所有选项按入口页归属写入 `todaySelection` 或 `statsSelection`（CR-15 B，§5.6）。
 */
enum class DateSheetMode { DAY, RANGE, FULL }

/**
 * 主页面/二级页入口 → 弹层模式。
 *
 * CR-16（负责人裁决评审 P1-1）：**与写回目标用同一条判据** `AppPage.mainOf(page)`
 * （即二级页的 `returnTo`）——归属今日的一律 DAY、归属统计的一律 RANGE。
 *
 * 残留收口（CR-18，负责人 2026-11-15 裁决）：排行页恒取「锚点单日」（§5.7 排行-2），
 * 弹层**恒为单日集合**、不吃区间量纲——从统计侧进排行也不会再给出「选了只挪锚点
 * 结束日」的区间项；周期口径下显式选日即退出周期窗口（`AppViewModel.applySelection`）。
 */
fun dateSheetModeFor(page: AppPage?): DateSheetMode = when {
    // CR-18：排行例外——无论从哪个主页面进入，弹层都只给单日集合
    page is AppPage.Ranking -> DateSheetMode.DAY
    else -> when (page?.let { AppPage.mainOf(it) }) {
        AppPage.Today, AppPage.Calendar -> DateSheetMode.DAY
        AppPage.Stats -> DateSheetMode.RANGE
        else -> DateSheetMode.FULL
    }
}

/**
 * §5.5/§5.6 日期 Modal Bottom Sheet：28dp 顶圆角、拖动条、点内部不误关（M3 默认行为）。
 * v1.1.0：用自研 [SelectableMonthGrid] 替换 M3 DatePicker / DateRangePicker，
 * 在有记录日期下方标注主题色指示点，彻底避免盲选空日期，且原生适配 360dp 窄屏。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateSheet(
    current: DateSelection,
    onApply: (DateSelection) -> Unit,
    onDismiss: () -> Unit,
    /** CR-14：按入口页裁剪的选项集；CR-16 起二级页也走 [dateSheetModeFor]，FULL 仅剩兜底语义。 */
    mode: DateSheetMode = DateSheetMode.FULL,
    /** v1.1.0：按月加载有记录的自然日集合（默认空集兼容 Preview 与旧调用）。 */
    loadRecordedDates: suspend (YearMonth) -> Set<LocalDate> = { emptySet() }
) {
    com.screentrace.app.uikit.PerfProbe.tick("Compose/DateSheet")
    val palette = LocalFreshPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var tab by rememberSaveable { mutableStateOf(0) }
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = palette.panelSurface,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = 12.dp)
                    .width(32.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(palette.onSurfaceVariant)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = screenHeight * 0.88f)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.date_sheet_title),
                style = FreshType.sectionTitle,
                color = palette.onSurface,
                modifier = Modifier.padding(horizontal = 20.dp)
            )

            when (mode) {
                DateSheetMode.DAY -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickChip(stringResource(R.string.action_today)) { onApply(DateSelection.today()) }
                        QuickChip(stringResource(R.string.date_yesterday)) { onApply(DateSelection.Day(LocalDate.now().minusDays(1))) }
                    }
                    Text(
                        text = stringResource(R.string.date_pick_single),
                        style = FreshType.sectionTitle,
                        color = palette.onSurface,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SingleDayPicker(
                            current = current,
                            loadRecordedDates = loadRecordedDates,
                            onApply = onApply
                        )
                    }
                }

                DateSheetMode.RANGE -> {
                    RangeQuickPresetRow(onApply = onApply)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RangePicker(
                            current = current,
                            loadRecordedDates = loadRecordedDates,
                            onApply = onApply
                        )
                    }
                }

                DateSheetMode.FULL -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickChip(stringResource(R.string.action_today)) { onApply(DateSelection.today()) }
                        QuickChip(stringResource(R.string.date_yesterday)) { onApply(DateSelection.Day(LocalDate.now().minusDays(1))) }
                    }
                    RangeQuickPresetRow(onApply = onApply)

                    SegmentedControl(
                        items = listOf(stringResource(R.string.date_pick_single), stringResource(R.string.date_custom_range)),
                        selectedIndex = tab,
                        onSelect = { tab = it },
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )

                    AnimatedContent(
                        targetState = tab,
                        transitionSpec = {
                            val forward = targetState > initialState
                            (
                                slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) { w ->
                                    if (forward) w / 4 else -w / 4
                                } + fadeIn(tween(160))
                            ).togetherWith(
                                slideOutHorizontally(tween(160)) { w ->
                                    if (forward) -w / 4 else w / 4
                                } + fadeOut(tween(120))
                            )
                        },
                        label = "pickerMode"
                    ) { t ->
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (t == 0) {
                                SingleDayPicker(
                                    current = current,
                                    loadRecordedDates = loadRecordedDates,
                                    onApply = onApply
                                )
                            } else {
                                RangePicker(
                                    current = current,
                                    loadRecordedDates = loadRecordedDates,
                                    onApply = onApply
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RangeQuickPresetRow(onApply: (DateSelection) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        QuickChip(stringResource(R.string.stats_last_7_days)) { onApply(DateSelection.lastDays(7)) }
        QuickChip(stringResource(R.string.stats_last_30_days)) { onApply(DateSelection.lastDays(30)) }
        QuickChip(stringResource(R.string.date_this_week)) { onApply(DateSelection.thisWeek()) }
        QuickChip(stringResource(R.string.date_this_month)) { onApply(DateSelection.thisMonth()) }
        QuickChip(stringResource(R.string.date_last_month)) { onApply(DateSelection.lastMonth()) }
        QuickChip(stringResource(R.string.date_this_year)) { onApply(DateSelection.thisYear()) }
    }
}

@Composable
private fun QuickChip(label: String, onClick: () -> Unit) {
    val palette = LocalFreshPalette.current
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(CircleShape)
            .background(palette.buttonSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = FreshType.button,
            color = palette.onSurface,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun SingleDayPicker(
    current: DateSelection,
    loadRecordedDates: suspend (YearMonth) -> Set<LocalDate>,
    onApply: (DateSelection) -> Unit
) {
    val today = remember { LocalDate.now() }
    var selectedDate by remember(current) {
        mutableStateOf(
            when (current) {
                is DateSelection.Day -> if (current.date.isAfter(today)) today else current.date
                is DateSelection.Range -> if (current.end.isAfter(today)) today else current.end
            }
        )
    }
    var displayedMonth by remember(current) {
        mutableStateOf(SelectableMonthMath.initialMonthFor(current, today))
    }
    var recordedDates by remember { mutableStateOf<Set<LocalDate>>(emptySet()) }
    LaunchedEffect(displayedMonth) {
        recordedDates = loadRecordedDates(displayedMonth)
    }

    SelectableMonthGrid(
        displayedMonth = displayedMonth,
        onMonthChange = { displayedMonth = it },
        recordedDates = recordedDates,
        selectedStart = selectedDate,
        selectedEnd = null,
        isRangeMode = false,
        onDateClick = { selectedDate = it },
        today = today,
        disableUnrecorded = true,
        modifier = Modifier.padding(horizontal = 16.dp)
    )

    PrimaryButton(
        text = stringResource(R.string.date_apply_fmt, localizedMonthDay(selectedDate)),
        onClick = { onApply(DateSelection.Day(selectedDate)) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
    )
}

@Composable
private fun RangePicker(
    current: DateSelection,
    loadRecordedDates: suspend (YearMonth) -> Set<LocalDate>,
    onApply: (DateSelection) -> Unit
) {
    val palette = LocalFreshPalette.current
    val today = remember { LocalDate.now() }
    val initialRange = current as? DateSelection.Range

    var rangeStart by remember(current) { mutableStateOf(initialRange?.start) }
    var rangeEnd by remember(current) { mutableStateOf(initialRange?.end) }
    var displayedMonth by remember(current) {
        mutableStateOf(SelectableMonthMath.initialMonthFor(current, today))
    }
    var recordedDates by remember { mutableStateOf<Set<LocalDate>>(emptySet()) }
    LaunchedEffect(displayedMonth) {
        recordedDates = loadRecordedDates(displayedMonth)
    }

    // §7-25 手输与日历点选双向同步
    var startText by remember(current) {
        val text = initialRange?.start?.let { DateInput.format(it) }.orEmpty()
        mutableStateOf(TextFieldValue(text, TextRange(text.length)))
    }
    var endText by remember(current) {
        val text = initialRange?.end?.let { DateInput.format(it) }.orEmpty()
        mutableStateOf(TextFieldValue(text, TextRange(text.length)))
    }

    var manualInputOpen by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    fun syncCalendarFromInputs() {
        val s = DateInput.parse(startText.text)
        val e = DateInput.parse(endText.text)
        rangeStart = s?.takeIf { it.year in DateInput.MIN_YEAR..DateInput.MAX_YEAR }
        rangeEnd = e?.takeIf { it.year in DateInput.MIN_YEAR..DateInput.MAX_YEAR }
        if (s != null && s.year in DateInput.MIN_YEAR..DateInput.MAX_YEAR && e == null) {
            val targetMonth = YearMonth.from(s)
            if (!targetMonth.isAfter(YearMonth.from(today))) displayedMonth = targetMonth
        }
        if (e != null && e.year in DateInput.MIN_YEAR..DateInput.MAX_YEAR) {
            val targetMonth = YearMonth.from(e)
            if (!targetMonth.isAfter(YearMonth.from(today))) displayedMonth = targetMonth
        }
    }

    fun padStartIfNeeded() {
        val padded = DateInput.autoPadTrailingDay(startText.text)
        if (padded != startText.text) {
            startText = TextFieldValue(padded, TextRange(padded.length))
            syncCalendarFromInputs()
        }
    }

    fun padEndIfNeeded() {
        val padded = DateInput.autoPadTrailingDay(endText.text)
        if (padded != endText.text) {
            endText = TextFieldValue(padded, TextRange(padded.length))
            syncCalendarFromInputs()
        }
    }

    // U-15：标题行 + 右上角手输切换铅笔按钮
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = stringResource(R.string.date_custom_range),
            style = FreshType.sectionTitle,
            color = palette.onSurface,
            modifier = Modifier.weight(1f)
        )
        val toggleCd = stringResource(
            if (manualInputOpen) R.string.date_hide_manual_cd else R.string.date_toggle_manual_cd
        )
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .semantics {
                    role = Role.Button
                    contentDescription = toggleCd
                }
                .clickable {
                    if (manualInputOpen) {
                        padStartIfNeeded()
                        padEndIfNeeded()
                        focusManager.clearFocus()
                    }
                    manualInputOpen = !manualInputOpen
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (manualInputOpen) palette.primaryContainer else palette.buttonSurface),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (manualInputOpen) Icons.Default.Close else Icons.Outlined.Edit,
                    contentDescription = null,
                    tint = if (manualInputOpen) palette.onPrimaryContainer else palette.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }

    // 默认展示双态只读胶囊；点铅笔或点胶囊按需切换为手输框（P2-2：AnimatedContent 避免收起动画叠加）
    AnimatedContent(
        targetState = manualInputOpen,
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
        label = "rangeInputMode"
    ) { editing ->
        if (!editing) {
            val awaitingEnd = rangeStart != null && rangeEnd == null
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RangeReadOnlyCapsule(
                    label = stringResource(R.string.date_start_label),
                    value = rangeStart?.toString()
                        ?: stringResource(R.string.date_pick_placeholder),
                    hasValue = rangeStart != null,
                    highlighted = rangeStart == null,
                    onClick = { manualInputOpen = true },
                    modifier = Modifier.weight(1f)
                )
                RangeReadOnlyCapsule(
                    label = stringResource(R.string.date_end_label),
                    value = rangeEnd?.toString()
                        ?: stringResource(R.string.date_pick_placeholder),
                    hasValue = rangeEnd != null,
                    highlighted = awaitingEnd,
                    onClick = { manualInputOpen = true },
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DateInputField(
                    label = stringResource(R.string.date_start_label),
                    value = startText,
                    error = dateErrorText(DateInput.errorKind(startText.text)),
                    imeAction = ImeAction.Next,
                    onImeAction = {
                        padStartIfNeeded()
                        focusManager.moveFocus(FocusDirection.Next)
                    },
                    onBlur = ::padStartIfNeeded,
                    modifier = Modifier.weight(1f),
                    onValueChange = { input ->
                        val (text, caret) = DateInput.normalizeInput(input.text)
                        startText = TextFieldValue(text, TextRange(caret))
                        syncCalendarFromInputs()
                    }
                )
                DateInputField(
                    label = stringResource(R.string.date_end_label),
                    value = endText,
                    error = dateErrorText(DateInput.errorKind(endText.text)),
                    imeAction = ImeAction.Done,
                    onImeAction = {
                        padEndIfNeeded()
                        focusManager.clearFocus()
                    },
                    onBlur = ::padEndIfNeeded,
                    modifier = Modifier.weight(1f),
                    onValueChange = { input ->
                        val (text, caret) = DateInput.normalizeInput(input.text)
                        endText = TextFieldValue(text, TextRange(caret))
                        syncCalendarFromInputs()
                    }
                )
            }
        }
    }

    SelectableMonthGrid(
        displayedMonth = displayedMonth,
        onMonthChange = { displayedMonth = it },
        recordedDates = recordedDates,
        selectedStart = rangeStart,
        selectedEnd = rangeEnd,
        isRangeMode = true,
        onDateClick = { tapped ->
            val (nextStart, nextEnd) = SelectableMonthMath.applyRangeTap(rangeStart, rangeEnd, tapped)
            rangeStart = nextStart
            rangeEnd = nextEnd
            val sText = DateInput.format(nextStart)
            startText = TextFieldValue(sText, TextRange(sText.length))
            if (nextEnd != null) {
                val eText = DateInput.format(nextEnd)
                endText = TextFieldValue(eText, TextRange(eText.length))
            } else {
                endText = TextFieldValue("", TextRange(0))
            }
        },
        today = today,
        modifier = Modifier.padding(horizontal = 16.dp)
    )

    val rangeRes = DateInput.resolveManualRange(startText.text, endText.text, DateSelection.MAX_DAYS)
    when {
        rangeRes.reversed -> Text(
            text = stringResource(R.string.date_err_reversed),
            style = FreshType.label,
            color = palette.error,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        rangeRes.overLimit -> Text(
            text = stringResource(R.string.date_err_over_limit, DateSelection.MAX_DAYS, rangeRes.days),
            style = FreshType.label,
            color = palette.error,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        rangeRes.incompleteHint -> Text(
            text = stringResource(
                if (manualInputOpen) R.string.date_err_incomplete else R.string.date_tap_end_hint
            ),
            style = FreshType.label,
            color = palette.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
    }
    PrimaryButton(
        text = if (rangeRes.complete && !rangeRes.overLimit) {
            stringResource(R.string.date_apply_days_fmt, rangeRes.days)
        } else {
            stringResource(R.string.date_apply_btn)
        },
        onClick = {
            val s = rangeRes.start
            val e = rangeRes.end
            if (s != null && e != null && rangeRes.complete && !rangeRes.overLimit) {
                onApply(DateSelection.Range.normalized(s, e))
            }
        },
        enabled = rangeRes.complete && !rangeRes.overLimit,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
    )
}

@Composable
private fun RangeReadOnlyCapsule(
    label: String,
    value: String,
    hasValue: Boolean,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    val bg = when {
        highlighted -> palette.primaryContainer.copy(alpha = 0.42f)
        else -> palette.buttonSurface
    }
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = FreshType.label,
            color = if (highlighted) palette.primary else palette.onSurfaceVariant,
            maxLines = 1
        )
        Text(
            text = value,
            style = FreshType.body,
            color = if (hasValue) palette.onSurface else palette.onSurfaceVariant.copy(alpha = 0.75f),
            maxLines = 1
        )
    }
}

@Composable
private fun dateErrorText(kind: DateInputError?): String = when (kind) {
    DateInputError.YEAR_OUT_OF_RANGE ->
        stringResource(R.string.date_err_year_range, DateInput.MIN_YEAR, DateInput.MAX_YEAR)
    DateInputError.INVALID_MONTH -> stringResource(R.string.date_err_month_range)
    DateInputError.INVALID_FORMAT -> stringResource(R.string.date_err_format)
    DateInputError.INVALID_DATE -> stringResource(R.string.date_err_invalid_date)
    null -> ""
}

/** 单个日期输入框：即时校验文案、数字键盘、单行。CR-15 A0 起用 TextFieldValue 管光标。 */
@Composable
private fun DateInputField(
    label: String,
    value: TextFieldValue,
    error: String,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: () -> Unit = {},
    onBlur: () -> Unit = {},
    modifier: Modifier = Modifier,
    onValueChange: (TextFieldValue) -> Unit
) {
    var wasFocused by remember { mutableStateOf(false) }
    FreshTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        placeholder = "2026-11-11",
        singleLine = true,
        isError = error.isNotEmpty(),
        errorText = error.takeIf { it.isNotEmpty() },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = imeAction
        ),
        keyboardActions = KeyboardActions(
            onNext = { onImeAction() },
            onDone = { onImeAction() }
        ),
        visualTransformation = DateInput.mask,
        onFocusChanged = { focused ->
            if (wasFocused && !focused) {
                onBlur()
            }
            wasFocused = focused
        },
        modifier = modifier
    )
}

/**
 * §5.6 筛选胶囊条「范围 · 共 N 天 · 有记录 X 天」+ 清除按钮。
 * 非今天筛选时显示，清除恢复今天。
 */
@Composable
fun FilterChipBar(
    selection: DateSelection,
    recordedDays: Int?,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalFreshPalette.current
    val visible = selection !is DateSelection.Day || selection.date != LocalDate.now()
    var shownSelection by remember { mutableStateOf(selection) }
    var shownDays by remember { mutableStateOf(recordedDays) }
    if (visible) {
        shownSelection = selection
        shownDays = recordedDays
    }
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(140)) + fadeIn(tween(140)),
        exit = shrinkVertically(tween(140)) + fadeOut(tween(100)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CircleShape)
                .background(palette.surfaceVariant)
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val rangeText = when (val shown = shownSelection) {
                is DateSelection.Day -> localizedMonthDay(shown.date)
                is DateSelection.Range ->
                    "${localizedMonthDay(shown.start)} – ${localizedMonthDay(shown.end)}"
            }
            val recordedText = shownDays?.let {
                stringResource(R.string.filter_recorded_days, it)
            } ?: stringResource(R.string.filter_recorded_none)
            Text(
                text = stringResource(R.string.filter_range_summary, rangeText, shownSelection.days, recordedText),
                style = FreshType.label,
                color = palette.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            val clearCd = stringResource(R.string.filter_clear_cd)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .semantics {
                        contentDescription = clearCd
                        role = Role.Button
                    }
                    .clickable(onClick = onClear),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    tint = palette.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Preview(widthDp = 360, showBackground = true)
@Composable
private fun FilterChipBarPreview() {
    ScreenTimeTheme {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FilterChipBar(
                selection = DateSelection.Range(LocalDate.now().minusDays(6), LocalDate.now()),
                recordedDays = 5,
                onClear = {}
            )
        }
    }
}

@Preview(widthDp = 360, showBackground = true, name = "RangePresets & Capsules")
@Composable
private fun RangePickerHeaderPreview() {
    ScreenTimeTheme {
        Column(
            modifier = Modifier.padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            RangeQuickPresetRow(onApply = {})
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RangeReadOnlyCapsule(
                    label = "Start Date",
                    value = "2026-12-16",
                    hasValue = true,
                    highlighted = false,
                    onClick = {},
                    modifier = Modifier.weight(1f)
                )
                RangeReadOnlyCapsule(
                    label = "End Date",
                    value = "Tap calendar",
                    hasValue = false,
                    highlighted = true,
                    onClick = {},
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
