package app.mealsy.android.ui.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mealsy.android.R
import app.mealsy.android.design.components.Eyebrow
import app.mealsy.android.design.components.HabitPlanRow
import app.mealsy.android.design.components.MealsyProgressBar
import app.mealsy.android.design.components.PlanWeekDay
import app.mealsy.android.design.components.PlanWeekStrip
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.ui.common.ErrorState
import app.mealsy.android.ui.common.LoadingState
import app.mealsy.domain.DailyPlan
import app.mealsy.domain.Habit

/** Appends the **Today** tab items (week strip, hero rhythm card, and scheduled habit rows) to [PlanContent]. */
internal fun LazyListScope.planTodaySection(
    state: PlanUiState,
    onSelectDate: (PlanWeekDay) -> Unit,
    onPlanWithOlli: () -> Unit,
    onAddHabit: () -> Unit,
    onToggleHabit: (habitId: String, completed: Boolean) -> Unit,
    onOpenActionSheet: (Habit) -> Unit,
    onRetry: () -> Unit,
) {
    item(key = "week_strip", contentType = "week_strip") {
        val dayDescPattern = stringResource(R.string.plan_week_day_description)
        val todayDescPattern = stringResource(R.string.plan_week_today_description)
        val dayContentDescription =
            remember(dayDescPattern, todayDescPattern) {
                { day: PlanWeekDay ->
                    val pattern = if (day.isToday) todayDescPattern else dayDescPattern
                    String.format(pattern, day.shortLabel, day.dayNumber)
                }
            }
        PlanWeekStrip(
            days = state.weekDays,
            selectedDateIso = state.selectedDateIso,
            onSelectDay = onSelectDate,
            dayContentDescription = dayContentDescription,
        )
    }

    when {
        state.planLoading -> {
            item(key = "today_loading", contentType = "loading") {
                LoadingState(
                    message = stringResource(R.string.plan_loading),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                )
            }
        }

        state.planError -> {
            item(key = "today_error", contentType = "error") {
                ErrorState(
                    message = stringResource(R.string.plan_error_load),
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                )
            }
        }

        state.plan == null || state.plan.items.isEmpty() -> {
            item(key = "today_empty", contentType = "empty") {
                PlanEmptyState(
                    title = stringResource(R.string.plan_empty_today_title),
                    body = stringResource(R.string.plan_empty_today_body),
                    onPlanWithOlli = onPlanWithOlli,
                    onAddHabit = onAddHabit,
                )
            }
        }

        else -> {
            item(key = "today_rhythm_hero", contentType = "today_rhythm_hero") {
                TodayRhythmHeroCard(
                    plan = state.plan,
                    isToday = state.isSelectedToday,
                )
            }

            items(
                items = state.plan.items,
                key = { item -> "plan_${item.habit.id}" },
                contentType = { "plan_row" },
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
                val onToggle = remember(item.habit.id, item.isDone, onToggleHabit) { { onToggleHabit(item.habit.id, item.isDone) } }
                val onOpen = remember(item.habit, onOpenActionSheet) { { onOpenActionSheet(item.habit) } }
                HabitPlanRow(
                    title = item.habit.title,
                    scheduleLabel = scheduleSubtitle,
                    icon = habitCategoryIcon(item.habit.category),
                    tone = habitCategoryTone(item.habit.category),
                    completed = item.isDone,
                    onToggleCompleted = onToggle,
                    onClick = onOpen,
                    toggleContentDescription = toggleDesc,
                    onClickLabel = stringResource(R.string.plan_row_open_actions, item.habit.title),
                )
            }
        }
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
