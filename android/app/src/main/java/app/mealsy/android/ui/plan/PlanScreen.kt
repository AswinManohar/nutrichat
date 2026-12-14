package app.mealsy.android.ui.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mealsy.android.R
import app.mealsy.android.design.components.CircleIconButton
import app.mealsy.android.design.components.Eyebrow
import app.mealsy.android.design.components.HabitActionSheetContent
import app.mealsy.android.design.components.HabitActionSheetLabels
import app.mealsy.android.design.components.HabitCellState
import app.mealsy.android.design.components.HabitConsistencyCard
import app.mealsy.android.design.components.HabitHeatmapCell
import app.mealsy.android.design.components.HabitPlanRow
import app.mealsy.android.design.components.HabitPulseKind
import app.mealsy.android.design.components.HabitPulseUi
import app.mealsy.android.design.components.InkToast
import app.mealsy.android.design.components.MealsyButton
import app.mealsy.android.design.components.MealsyButtonStyle
import app.mealsy.android.design.components.MealsyProgressBar
import app.mealsy.android.design.components.PlanWeekStrip
import app.mealsy.android.design.components.SegmentedControl
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.mascot.Olli
import app.mealsy.android.design.mascot.OlliSize
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.ui.common.ErrorState
import app.mealsy.android.ui.common.LoadingState
import app.mealsy.domain.DailyPlan
import app.mealsy.domain.Habit
import app.mealsy.domain.HabitCellStateDomain
import app.mealsy.domain.HabitPulseKindDomain
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val PLAN_TOAST_DURATION_MS = 2_600L
private val SHORT_MONTH_DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

/**
 * The Plan tab screen (Variant A): segmented **Today** and **Habits** tabs,
 * 7-day week strip, single olive hero rhythm card, one-tap optimistic habit
 * check-offs, compact 3x14 consistency grids with inline affirmations and
 * fading check-ins, Juno-inspired Habit Action Sheet, manual `+` Habit Editor
 * Sheet, and **Plan with Olli** chat handoff.
 *
 * @param onPlanWithOlli Navigates to Chat with an optional prefill prompt
 *   (used by header **Plan with Olli**, action sheet **Talk to Olli**, and
 *   fading **Adjust with Olli**).
 * @param viewModel Hilt-provided [PlanViewModel].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanScreen(
    onPlanWithOlli: (prefill: String?) -> Unit,
    viewModel: PlanViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var activeToast by remember { mutableStateOf<PlanToast?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.toasts.collect { toast ->
            activeToast = toast
        }
    }

    LaunchedEffect(activeToast) {
        if (activeToast != null) {
            delay(PLAN_TOAST_DURATION_MS)
            activeToast = null
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    viewModel.refresh(showIndicator = false)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val defaultOlliPrefill = stringResource(R.string.plan_olli_prefill_default)
    val habitOlliPrefillPattern = stringResource(R.string.plan_olli_prefill_habit)
    val fadingOlliPrefillPattern = stringResource(R.string.plan_olli_prefill_fading)

    Box(modifier = Modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = { viewModel.refresh(showIndicator = true) },
            modifier = Modifier.fillMaxSize(),
        ) {
            PlanContent(
                state = state,
                onSelectTab = viewModel::selectTab,
                onSelectDate = { day -> viewModel.selectDate(day.dateIso) },
                onPlanWithOlli = { onPlanWithOlli(defaultOlliPrefill) },
                onAddHabit = viewModel::openCreateEditor,
                onToggleHabit = { habitId, completed -> viewModel.toggleHabit(habitId, completed) },
                onOpenActionSheet = viewModel::openActionSheet,
                onSelectHeatmapCell = viewModel::inspectCell,
                onDismissInspectedCell = viewModel::dismissInspectedCell,
                onAdjustWithOlli = { habit ->
                    onPlanWithOlli(String.format(fadingOlliPrefillPattern, habit.title, habit.scheduleLabel))
                },
                onPauseHabit = viewModel::pauseHabit,
                onRetry = viewModel::retry,
                modifier = Modifier.fillMaxSize(),
            )
        }

        activeToast?.let { toast ->
            InkToast(
                text = stringResource(planToastLabelRes(toast)),
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 112.dp),
            )
        }
    }

    state.actionSheetTarget?.let { target ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = viewModel::dismissActionSheet,
            sheetState = sheetState,
            containerColor = MealsyTheme.colors.canvas,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        ) {
            HabitActionSheetContent(
                title = target.habit.title,
                scheduleLabel = target.habit.scheduleLabel,
                icon = habitCategoryIcon(target.habit.category),
                tone = habitCategoryTone(target.habit.category),
                completedToday = target.completed,
                timeLabel = target.habit.scheduledTimeHHmm(),
                labels =
                    HabitActionSheetLabels(
                        closeContentDescription = stringResource(R.string.habit_sheet_close),
                        markDoneLabel = stringResource(R.string.habit_sheet_mark_done),
                        unmarkTodayLabel = stringResource(R.string.habit_sheet_unmark_today),
                        changeTimeLabel = stringResource(R.string.habit_sheet_change_time),
                        talkToOlliLabel = stringResource(R.string.habit_sheet_talk_to_olli),
                        editHabitLabel = stringResource(R.string.habit_sheet_edit_habit),
                        skipTodayLabel = stringResource(R.string.habit_sheet_skip_today),
                        pauseOrRemoveLabel = stringResource(R.string.habit_sheet_pause_or_remove),
                    ),
                onClose = viewModel::dismissActionSheet,
                onToggleCompleted = viewModel::toggleFromActionSheet,
                onChangeTime = { viewModel.openTimePicker(target.habit) },
                onTalkToOlli = {
                    viewModel.dismissActionSheet()
                    onPlanWithOlli(
                        String.format(habitOlliPrefillPattern, target.habit.title, target.habit.scheduleLabel),
                    )
                },
                onEditHabit = { viewModel.openEditEditor(target.habit) },
                onSkipToday = viewModel::skipFromActionSheet,
                onPauseOrRemove = { viewModel.pauseHabit(target.habit.id) },
            )
        }
    }

    state.timePickerHabit?.let { habit ->
        HabitTimePickerSheet(
            habit = habit,
            onSave = { newTime -> viewModel.saveTimeChange(habit.id, newTime) },
            onDismiss = viewModel::dismissTimePicker,
        )
    }

    state.editorState?.let { editorState ->
        HabitEditorSheet(
            state = editorState,
            today = state.today,
            onUpdate = viewModel::updateEditor,
            onSave = viewModel::saveEditor,
            onDismiss = viewModel::dismissEditor,
        )
    }
}

/**
 * Decoupled [PlanScreen] body with no pull-to-refresh or ViewModel wiring,
 * allowing deterministic Roborazzi screenshot goldens across Today and Habits
 * states in both light and dark themes.
 */
@Composable
internal fun PlanContent(
    state: PlanUiState,
    onSelectTab: (PlanTab) -> Unit,
    onSelectDate: (app.mealsy.android.design.components.PlanWeekDay) -> Unit,
    onPlanWithOlli: () -> Unit,
    onAddHabit: () -> Unit,
    onToggleHabit: (habitId: String, completed: Boolean) -> Unit,
    onOpenActionSheet: (Habit) -> Unit,
    onSelectHeatmapCell: (habitTitle: String, cell: HabitHeatmapCell) -> Unit,
    onDismissInspectedCell: () -> Unit,
    onAdjustWithOlli: (Habit) -> Unit,
    onPauseHabit: (habitId: String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MealsyTheme.colors
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val todayTabLabel = stringResource(R.string.plan_tab_today)
    val habitsTabLabel = stringResource(R.string.plan_tab_habits)

    LazyColumn(
        modifier = modifier.fillMaxSize().background(colors.canvas),
        contentPadding =
            PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = statusBarTop + 24.dp,
                bottom = 120.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "header") {
            PlanHeader(
                onPlanWithOlli = onPlanWithOlli,
                onAddHabit = onAddHabit,
            )
        }

        item(key = "segmented") {
            SegmentedControl(
                options = listOf(PlanTab.Today, PlanTab.Habits),
                selected = state.tab,
                onSelect = onSelectTab,
                label = { if (it == PlanTab.Today) todayTabLabel else habitsTabLabel },
            )
        }

        when (state.tab) {
            PlanTab.Today -> {
                item(key = "week_strip") {
                    val dayDescPattern = stringResource(R.string.plan_week_day_description)
                    val todayDescPattern = stringResource(R.string.plan_week_today_description)
                    PlanWeekStrip(
                        days = state.weekDays,
                        selectedDateIso = state.selectedDateIso,
                        onSelectDay = onSelectDate,
                        dayContentDescription = { day ->
                            val pattern = if (day.isToday) todayDescPattern else dayDescPattern
                            String.format(pattern, day.shortLabel, day.dayNumber)
                        },
                    )
                }

                when {
                    state.planLoading -> {
                        item(key = "today_loading") {
                            LoadingState(
                                message = stringResource(R.string.plan_loading),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            )
                        }
                    }

                    state.planError -> {
                        item(key = "today_error") {
                            ErrorState(
                                message = stringResource(R.string.plan_error_load),
                                onRetry = onRetry,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            )
                        }
                    }

                    state.plan == null || state.plan.items.isEmpty() -> {
                        item(key = "today_empty") {
                            PlanEmptyState(
                                title = stringResource(R.string.plan_empty_today_title),
                                body = stringResource(R.string.plan_empty_today_body),
                                onPlanWithOlli = onPlanWithOlli,
                                onAddHabit = onAddHabit,
                            )
                        }
                    }

                    else -> {
                        item(key = "today_rhythm_hero") {
                            TodayRhythmHeroCard(
                                plan = state.plan,
                                isToday = state.isSelectedToday,
                            )
                        }

                        items(
                            items = state.plan.items,
                            key = { item -> "plan_${item.habit.id}" },
                        ) { item ->
                            val scheduleSubtitle =
                                if (item.isSkipped) {
                                    stringResource(R.string.plan_row_skipped_prefix, item.habit.scheduleLabel)
                                } else {
                                    item.habit.scheduleLabel
                                }
                            val toggleDesc =
                                if (item.isDone) {
                                    stringResource(R.string.plan_row_unmark_done, item.habit.title)
                                } else {
                                    stringResource(R.string.plan_row_mark_done, item.habit.title)
                                }
                            HabitPlanRow(
                                title = item.habit.title,
                                scheduleLabel = scheduleSubtitle,
                                icon = habitCategoryIcon(item.habit.category),
                                tone = habitCategoryTone(item.habit.category),
                                completed = item.isDone,
                                onToggleCompleted = { onToggleHabit(item.habit.id, item.isDone) },
                                onClick = { onOpenActionSheet(item.habit) },
                                toggleContentDescription = toggleDesc,
                                onClickLabel = stringResource(R.string.plan_row_open_actions, item.habit.title),
                            )
                        }
                    }
                }
            }

            PlanTab.Habits -> {
                when {
                    state.heatmapsLoading -> {
                        item(key = "habits_loading") {
                            LoadingState(
                                message = stringResource(R.string.plan_loading),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            )
                        }
                    }

                    state.heatmapsError -> {
                        item(key = "habits_error") {
                            ErrorState(
                                message = stringResource(R.string.plan_error_load),
                                onRetry = onRetry,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            )
                        }
                    }

                    state.heatmaps.isNullOrEmpty() -> {
                        item(key = "habits_empty") {
                            PlanEmptyState(
                                title = stringResource(R.string.plan_empty_habits_title),
                                body = stringResource(R.string.plan_empty_habits_body),
                                onPlanWithOlli = onPlanWithOlli,
                                onAddHabit = onAddHabit,
                            )
                        }
                    }

                    else -> {
                        state.inspectedCell?.let { inspected ->
                            item(key = "inspected_cell_banner") {
                                InspectedCellBanner(
                                    inspected = inspected,
                                    onDismiss = onDismissInspectedCell,
                                )
                            }
                        }

                        items(
                            items = state.heatmaps,
                            key = { heatmap -> "heatmap_${heatmap.habit.id}" },
                        ) { heatmap ->
                            val uiCells =
                                remember(heatmap.cells) {
                                    heatmap.cells.takeLast(42).map { cell ->
                                        HabitHeatmapCell(
                                            dateIso = cell.date,
                                            label = formatShortMonthDay(cell.date),
                                            state = cell.state.toUiCellState(),
                                        )
                                    }
                                }
                            val startCaption = uiCells.firstOrNull()?.label.orEmpty()
                            val endLabel = uiCells.lastOrNull()?.label.orEmpty()
                            val endCaption =
                                if (uiCells.isNotEmpty()) {
                                    stringResource(R.string.plan_heatmap_end_caption, uiCells.size, endLabel)
                                } else {
                                    ""
                                }
                            val pulseUi =
                                HabitPulseUi(
                                    kind = heatmap.pulse.kind.toUiPulseKind(),
                                    message = heatmap.pulse.message,
                                )
                            HabitConsistencyCard(
                                title = heatmap.habit.title,
                                rhythmLabel = heatmap.rhythmLabel,
                                frequencyLabel = heatmap.habit.frequencyChipLabel(),
                                icon = habitCategoryIcon(heatmap.habit.category),
                                tone = habitCategoryTone(heatmap.habit.category),
                                cells = uiCells,
                                startCaption = startCaption,
                                endCaption = endCaption,
                                gridContentDescription =
                                    stringResource(
                                        R.string.plan_heatmap_a11y,
                                        heatmap.habit.title,
                                        heatmap.rhythmLabel,
                                        uiCells.size,
                                    ),
                                pulse = pulseUi,
                                onHeaderClick = { onOpenActionSheet(heatmap.habit) },
                                headerClickLabel =
                                    stringResource(R.string.plan_heatmap_card_open_actions, heatmap.habit.title),
                                onSelectCell = { cell -> onSelectHeatmapCell(heatmap.habit.title, cell) },
                                adjustWithOlliLabel = stringResource(R.string.plan_heatmap_adjust_with_olli),
                                onAdjustWithOlli = { onAdjustWithOlli(heatmap.habit) },
                                pauseHabitLabel = stringResource(R.string.plan_heatmap_pause_habit),
                                onPauseHabit = { onPauseHabit(heatmap.habit.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanHeader(
    onPlanWithOlli: () -> Unit,
    onAddHabit: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val olliInteraction = remember { MutableInteractionSource() }
    val olliPressed by olliInteraction.collectIsPressedAsState()

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.plan_title),
            style = MealsyType.display,
            color = colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        Surface(
            modifier =
                Modifier
                    .defaultMinSize(minHeight = 36.dp)
                    .clickable(
                        interactionSource = olliInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onPlanWithOlli,
                    ),
            shape = MealsyShapes.pill,
            color = if (olliPressed) colors.surfacePressed else colors.surface,
            border = BorderStroke(1.dp, colors.hairline),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = MealsyIcons.Chat,
                    contentDescription = null,
                    tint = colors.ink,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.plan_with_olli),
                    style = MealsyType.badge,
                    color = colors.ink,
                    maxLines = 1,
                )
            }
        }

        CircleIconButton(
            icon = MealsyIcons.Plus,
            contentDescription = stringResource(R.string.plan_add_habit_description),
            onClick = onAddHabit,
            size = 36.dp,
        )
    }
}

/**
 * The screen's single olive hero status card on the **Today** tab: warm rhythm
 * summary and a flat [MealsyProgressBar] (`olive` fill on `oliveTrack`).
 */
@Composable
private fun TodayRhythmHeroCard(
    plan: DailyPlan,
    isToday: Boolean,
) {
    val colors = MealsyTheme.colors
    val completed = plan.completedCount.coerceAtLeast(0)
    val total = plan.totalCount.coerceAtLeast(plan.items.size)
    val fraction = if (total > 0) completed.toFloat() / total.toFloat() else 0f
    val headlineRes =
        when {
            total > 0 && completed >= total -> R.string.plan_rhythm_copy_complete
            completed > 0 -> R.string.plan_rhythm_copy_progress
            else -> R.string.plan_rhythm_copy_start
        }
    val animate = !LocalInspectionMode.current

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MealsyShapes.card,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.divider),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Eyebrow(
                    text =
                        stringResource(
                            if (isToday) R.string.plan_rhythm_eyebrow else R.string.plan_rhythm_day_eyebrow,
                        ),
                )
                Text(
                    text = stringResource(R.string.plan_rhythm_count, completed, total),
                    style = MealsyType.label,
                    color = colors.muted,
                )
            }
            Text(
                text = stringResource(headlineRes),
                style = MealsyType.button,
                color = colors.ink,
            )
            MealsyProgressBar(
                progress = fraction,
                animate = animate,
                contentDescription = stringResource(R.string.plan_rhythm_progress_description, completed, total),
            )
        }
    }
}

@Composable
private fun InspectedCellBanner(
    inspected: InspectedHeatmapCell,
    onDismiss: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val stateLabel =
        stringResource(
            when (inspected.cell.state) {
                HabitCellState.Done -> R.string.plan_heatmap_cell_done
                HabitCellState.Missed -> R.string.plan_heatmap_cell_missed
                HabitCellState.Rest -> R.string.plan_heatmap_cell_rest
                HabitCellState.Future -> R.string.plan_heatmap_cell_future
            },
        )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MealsyShapes.card,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.divider),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text =
                    stringResource(
                        R.string.plan_heatmap_inspector_line,
                        inspected.habitTitle,
                        inspected.cell.label,
                        stateLabel,
                    ),
                style = MealsyType.label,
                color = colors.ink,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            CircleIconButton(
                icon = MealsyIcons.Close,
                contentDescription = stringResource(R.string.plan_heatmap_inspector_dismiss),
                onClick = onDismiss,
                size = 28.dp,
            )
        }
    }
}

@Composable
private fun PlanEmptyState(
    title: String,
    body: String,
    onPlanWithOlli: () -> Unit,
    onAddHabit: () -> Unit,
) {
    val colors = MealsyTheme.colors
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Olli(size = OlliSize.Done, bob = true)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = title,
            style = MealsyType.section,
            color = colors.ink,
            textAlign = TextAlign.Center,
        )
        Text(
            text = body,
            style = MealsyType.body,
            color = colors.muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(modifier = Modifier.height(4.dp))
        MealsyButton(
            text = stringResource(R.string.plan_with_olli),
            onClick = onPlanWithOlli,
            style = MealsyButtonStyle.Primary,
            modifier = Modifier.fillMaxWidth(),
        )
        MealsyButton(
            text = stringResource(R.string.plan_add_habit_cta),
            onClick = onAddHabit,
            style = MealsyButtonStyle.Secondary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

internal fun formatShortMonthDay(dateIso: String): String =
    runCatching { LocalDate.parse(dateIso).format(SHORT_MONTH_DAY_FORMATTER) }.getOrDefault(dateIso)

private fun HabitCellStateDomain.toUiCellState(): HabitCellState =
    when (this) {
        HabitCellStateDomain.Done -> HabitCellState.Done
        HabitCellStateDomain.Missed -> HabitCellState.Missed
        HabitCellStateDomain.Rest -> HabitCellState.Rest
        HabitCellStateDomain.Future -> HabitCellState.Future
    }

private fun HabitPulseKindDomain.toUiPulseKind(): HabitPulseKind =
    when (this) {
        HabitPulseKindDomain.Steady -> HabitPulseKind.Steady
        HabitPulseKindDomain.Building -> HabitPulseKind.Building
        HabitPulseKindDomain.Fading -> HabitPulseKind.Fading
        HabitPulseKindDomain.New -> HabitPulseKind.New
    }

private fun planToastLabelRes(toast: PlanToast): Int =
    when (toast) {
        PlanToast.HabitSaved -> R.string.plan_toast_saved
        PlanToast.HabitUpdated -> R.string.plan_toast_updated
        PlanToast.HabitPaused -> R.string.plan_toast_paused
        PlanToast.HabitSkipped -> R.string.plan_toast_skipped
        PlanToast.TimeUpdated -> R.string.plan_toast_time_updated
        PlanToast.ToggleFailed -> R.string.plan_toast_toggle_failed
        PlanToast.ActionFailed -> R.string.plan_toast_action_failed
    }
