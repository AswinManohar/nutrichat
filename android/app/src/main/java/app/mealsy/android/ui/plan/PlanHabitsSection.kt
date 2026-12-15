package app.mealsy.android.ui.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mealsy.android.R
import app.mealsy.android.design.components.CircleIconButton
import app.mealsy.android.design.components.HabitCellState
import app.mealsy.android.design.components.HabitConsistencyCard
import app.mealsy.android.design.components.HabitHeatmapCell
import app.mealsy.android.design.components.HabitPulseKind
import app.mealsy.android.design.components.HabitPulseUi
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.ui.common.ErrorState
import app.mealsy.android.ui.common.LoadingState
import app.mealsy.domain.Habit
import app.mealsy.domain.HabitCellStateDomain
import app.mealsy.domain.HabitPulseKindDomain
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val SHORT_MONTH_DAY_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

/** Appends the **Habits** tab items (optional cell inspector banner and consistency cards) to [PlanContent]. */
internal fun LazyListScope.planHabitsSection(
    state: PlanUiState,
    onPlanWithOlli: () -> Unit,
    onAddHabit: () -> Unit,
    onOpenActionSheet: (Habit) -> Unit,
    onSelectHeatmapCell: (habitTitle: String, cell: HabitHeatmapCell) -> Unit,
    onDismissInspectedCell: () -> Unit,
    onAdjustWithOlli: (Habit) -> Unit,
    onPauseHabit: (habitId: String) -> Unit,
    onRetry: () -> Unit,
) {
    when {
        state.heatmapsLoading -> {
            item(key = "habits_loading", contentType = "loading") {
                LoadingState(
                    message = stringResource(R.string.plan_loading),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                )
            }
        }

        state.heatmapsError -> {
            item(key = "habits_error", contentType = "error") {
                ErrorState(
                    message = stringResource(R.string.plan_error_load),
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                )
            }
        }

        state.heatmaps.isNullOrEmpty() -> {
            item(key = "habits_empty", contentType = "empty") {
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
                item(key = "inspected_cell_banner", contentType = "inspected_cell_banner") {
                    InspectedCellBanner(
                        inspected = inspected,
                        onDismiss = onDismissInspectedCell,
                    )
                }
            }

            items(
                items = state.heatmaps,
                key = { heatmap -> "heatmap_${heatmap.habit.id}" },
                contentType = { "heatmap_card" },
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
                    remember(heatmap.pulse) {
                        HabitPulseUi(
                            kind = heatmap.pulse.kind.toUiPulseKind(),
                            message = heatmap.pulse.message,
                        )
                    }
                val frequencyLabel = remember(heatmap.habit) { heatmap.habit.frequencyChipLabel() }
                val onHeaderClick = remember(heatmap.habit, onOpenActionSheet) { { onOpenActionSheet(heatmap.habit) } }
                val onSelectCell =
                    remember(heatmap.habit.title, onSelectHeatmapCell) {
                        { cell: HabitHeatmapCell -> onSelectHeatmapCell(heatmap.habit.title, cell) }
                    }
                val onAdjust = remember(heatmap.habit, onAdjustWithOlli) { { onAdjustWithOlli(heatmap.habit) } }
                val onPause = remember(heatmap.habit.id, onPauseHabit) { { onPauseHabit(heatmap.habit.id) } }

                HabitConsistencyCard(
                    title = heatmap.habit.title,
                    rhythmLabel = heatmap.rhythmLabel,
                    frequencyLabel = frequencyLabel,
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
                    onHeaderClick = onHeaderClick,
                    headerClickLabel =
                        stringResource(R.string.plan_heatmap_card_open_actions, heatmap.habit.title),
                    onSelectCell = onSelectCell,
                    adjustWithOlliLabel = stringResource(R.string.plan_heatmap_adjust_with_olli),
                    onAdjustWithOlli = onAdjust,
                    pauseHabitLabel = stringResource(R.string.plan_heatmap_pause_habit),
                    onPauseHabit = onPause,
                )
            }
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
