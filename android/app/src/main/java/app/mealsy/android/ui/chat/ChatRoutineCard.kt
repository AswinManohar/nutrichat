package app.mealsy.android.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mealsy.android.R
import app.mealsy.android.design.components.RoutineSummaryCard
import app.mealsy.android.design.components.RoutineSummaryItem
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.domain.CoachAction
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ROUTINE_CARD_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

private fun formatShortIsoDate(dateIso: String): String =
    runCatching { LocalDate.parse(dateIso).format(ROUTINE_CARD_DATE_FORMATTER) }.getOrDefault(dateIso)

/**
 * Renders an inline [RoutineSummaryCard] below Olli's coach bubble for habit
 * and routine side-effect actions (`RoutineSaved`, `HabitLogged`,
 * `HabitArchived`). Once undone, the secondary Undo pill is hidden and replaced
 * with a quiet muted "Undone" label.
 */
@Composable
internal fun RoutineActionCardRow(
    msg: ChatMsg.RoutineCard,
    onOpenPlan: () -> Unit,
    onUndo: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val eyebrow: String
    val items: List<RoutineSummaryItem>
    val undoable: Boolean

    when (val action = msg.action) {
        is CoachAction.RoutineSaved -> {
            val routineName = action.routineName?.takeIf { it.isNotBlank() }
            eyebrow =
                when {
                    msg.undone -> stringResource(R.string.chat_routine_undone_eyebrow)
                    routineName != null ->
                        stringResource(R.string.chat_routine_saved_named_eyebrow, routineName)
                    action.habits.isNotEmpty() ->
                        pluralStringResource(
                            R.plurals.chat_routine_saved_count_eyebrow,
                            action.habits.size,
                            action.habits.size,
                        )
                    else -> stringResource(R.string.chat_routine_saved_eyebrow)
                }
            items =
                remember(action.habits) {
                    action.habits.map { habit ->
                        RoutineSummaryItem(
                            title = habit.title,
                            scheduleLabel = habit.scheduleLabel,
                        )
                    }
                }
            undoable = true
        }
        is CoachAction.HabitLogged -> {
            eyebrow =
                if (msg.undone) {
                    stringResource(R.string.chat_habit_undone_eyebrow)
                } else {
                    stringResource(R.string.chat_habit_logged_eyebrow)
                }
            val shortDate = remember(action.logDate) { formatShortIsoDate(action.logDate) }
            val statusLabel =
                when (action.status.lowercase(Locale.US)) {
                    "done" -> stringResource(R.string.chat_habit_logged_done_date, shortDate)
                    "skipped" -> stringResource(R.string.chat_habit_logged_skipped_date, shortDate)
                    else -> shortDate
                }
            items = remember(action.title, statusLabel) { listOf(RoutineSummaryItem(title = action.title, scheduleLabel = statusLabel)) }
            undoable = true
        }
        is CoachAction.HabitArchived -> {
            eyebrow = stringResource(R.string.chat_habit_archived_eyebrow)
            val archivedStatus = stringResource(R.string.chat_habit_archived_status)
            items =
                remember(action.title, archivedStatus) {
                    listOf(
                        RoutineSummaryItem(
                            title = action.title,
                            scheduleLabel = archivedStatus,
                        ),
                    )
                }
            undoable = false
        }
        is CoachAction.SymptomLogged,
        is CoachAction.SymptomProposed,
        is CoachAction.MemorySaved,
        is CoachAction.MemoryRemoved,
        is CoachAction.DietSettingChanged,
        is CoachAction.Unknown,
        -> return
    }

    val undoLabel =
        when {
            !undoable || msg.undone -> null
            msg.undoing -> stringResource(R.string.chat_routine_undoing)
            else -> stringResource(R.string.chat_routine_undo)
        }

    Column(modifier = Modifier.fillMaxWidth()) {
        RoutineSummaryCard(
            eyebrow = eyebrow,
            items = items,
            openPlanLabel = stringResource(R.string.chat_routine_open_plan),
            onOpenPlan = onOpenPlan,
            undoLabel = undoLabel,
            onUndo = if (undoLabel != null) onUndo else null,
        )
        if (msg.undone) {
            Text(
                text = stringResource(R.string.chat_routine_undone),
                style = MealsyType.label,
                color = colors.muted,
                modifier = Modifier.padding(start = 8.dp, top = 8.dp),
            )
        }
    }
}
