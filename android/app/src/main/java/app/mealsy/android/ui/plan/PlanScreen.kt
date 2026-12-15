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
import app.mealsy.android.design.components.HabitActionSheetContent
import app.mealsy.android.design.components.HabitActionSheetLabels
import app.mealsy.android.design.components.HabitHeatmapCell
import app.mealsy.android.design.components.InkToast
import app.mealsy.android.design.components.MealsyButton
import app.mealsy.android.design.components.MealsyButtonStyle
import app.mealsy.android.design.components.PlanWeekDay
import app.mealsy.android.design.components.SegmentedControl
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.mascot.Olli
import app.mealsy.android.design.mascot.OlliSize
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.domain.Habit
import kotlinx.coroutines.delay

private const val PLAN_TOAST_DURATION_MS = 2_600L
private val PLAN_TABS = listOf(PlanTab.Today, PlanTab.Habits)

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

    val onSelectDate = remember(viewModel) { { day: PlanWeekDay -> viewModel.selectDate(day.dateIso) } }
    val onOpenPlanWithOlli = remember(onPlanWithOlli, defaultOlliPrefill) { { onPlanWithOlli(defaultOlliPrefill) } }
    val onToggleHabit =
        remember(viewModel) {
            { habitId: String, completed: Boolean -> viewModel.toggleHabit(habitId, completed) }
        }
    val onAdjustWithOlli =
        remember(onPlanWithOlli, fadingOlliPrefillPattern) {
            { habit: Habit ->
                onPlanWithOlli(String.format(fadingOlliPrefillPattern, habit.title, habit.scheduleLabel))
            }
        }

    Box(modifier = Modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = { viewModel.refresh(showIndicator = true) },
            modifier = Modifier.fillMaxSize(),
        ) {
            PlanContent(
                state = state,
                onSelectTab = viewModel::selectTab,
                onSelectDate = onSelectDate,
                onPlanWithOlli = onOpenPlanWithOlli,
                onAddHabit = viewModel::openCreateEditor,
                onToggleHabit = onToggleHabit,
                onOpenActionSheet = viewModel::openActionSheet,
                onSelectHeatmapCell = viewModel::inspectCell,
                onDismissInspectedCell = viewModel::dismissInspectedCell,
                onAdjustWithOlli = onAdjustWithOlli,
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
        val closeLabel = stringResource(R.string.habit_sheet_close)
        val markDoneLabel = stringResource(R.string.habit_sheet_mark_done)
        val unmarkTodayLabel = stringResource(R.string.habit_sheet_unmark_today)
        val changeTimeLabel = stringResource(R.string.habit_sheet_change_time)
        val talkToOlliLabel = stringResource(R.string.habit_sheet_talk_to_olli)
        val editHabitLabel = stringResource(R.string.habit_sheet_edit_habit)
        val skipTodayLabel = stringResource(R.string.habit_sheet_skip_today)
        val pauseOrRemoveLabel = stringResource(R.string.habit_sheet_pause_or_remove)
        val sheetLabels =
            remember(
                closeLabel,
                markDoneLabel,
                unmarkTodayLabel,
                changeTimeLabel,
                talkToOlliLabel,
                editHabitLabel,
                skipTodayLabel,
                pauseOrRemoveLabel,
            ) {
                HabitActionSheetLabels(
                    closeContentDescription = closeLabel,
                    markDoneLabel = markDoneLabel,
                    unmarkTodayLabel = unmarkTodayLabel,
                    changeTimeLabel = changeTimeLabel,
                    talkToOlliLabel = talkToOlliLabel,
                    editHabitLabel = editHabitLabel,
                    skipTodayLabel = skipTodayLabel,
                    pauseOrRemoveLabel = pauseOrRemoveLabel,
                )
            }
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
                labels = sheetLabels,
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
    onSelectDate: (PlanWeekDay) -> Unit,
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
    val tabLabel =
        remember(todayTabLabel, habitsTabLabel) {
            { tab: PlanTab -> if (tab == PlanTab.Today) todayTabLabel else habitsTabLabel }
        }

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
        item(key = "header", contentType = "header") {
            PlanHeader(
                onPlanWithOlli = onPlanWithOlli,
                onAddHabit = onAddHabit,
            )
        }

        item(key = "segmented", contentType = "segmented") {
            SegmentedControl(
                options = PLAN_TABS,
                selected = state.tab,
                onSelect = onSelectTab,
                label = tabLabel,
            )
        }

        when (state.tab) {
            PlanTab.Today ->
                planTodaySection(
                    state = state,
                    onSelectDate = onSelectDate,
                    onPlanWithOlli = onPlanWithOlli,
                    onAddHabit = onAddHabit,
                    onToggleHabit = onToggleHabit,
                    onOpenActionSheet = onOpenActionSheet,
                    onRetry = onRetry,
                )

            PlanTab.Habits ->
                planHabitsSection(
                    state = state,
                    onPlanWithOlli = onPlanWithOlli,
                    onAddHabit = onAddHabit,
                    onOpenActionSheet = onOpenActionSheet,
                    onSelectHeatmapCell = onSelectHeatmapCell,
                    onDismissInspectedCell = onDismissInspectedCell,
                    onAdjustWithOlli = onAdjustWithOlli,
                    onPauseHabit = onPauseHabit,
                    onRetry = onRetry,
                )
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

@Composable
internal fun PlanEmptyState(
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
