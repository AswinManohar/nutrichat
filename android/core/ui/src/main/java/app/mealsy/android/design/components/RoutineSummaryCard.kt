package app.mealsy.android.design.components

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType

private val RoutineItemTitleStyle = MealsyType.body.copy(fontWeight = FontWeight.Medium)

/**
 * One saved habit or plan entry summarized inside [RoutineSummaryCard].
 *
 * @property title Habit title (e.g. `"Morning water"`).
 * @property scheduleLabel Compact human schedule (e.g. `"Daily · 07:00"`).
 */
@Immutable
data class RoutineSummaryItem(
    val title: String,
    val scheduleLabel: String,
)

/**
 * Inline chat card rendered below Olli's reply when habits or a routine have
 * been created or updated.
 *
 * Uses `surface` with a `1.dp` `divider` border and [MealsyShapes.card],
 * displaying an uppercase [eyebrow], the saved [items], a primary `ink`
 * **Open Plan** pill, and an optional outlined **Undo** pill.
 *
 * @param eyebrow Eyebrow header copy (rendered uppercase via [MealsyType.eyebrow]).
 * @param items Saved habit summaries listed inside the card.
 * @param openPlanLabel Label for the primary ink button.
 * @param onOpenPlan Invoked when the primary button is tapped.
 * @param modifier Modifier applied to the outer card.
 * @param undoLabel Optional label for the secondary outlined button.
 * @param onUndo Optional callback invoked when the secondary button is tapped.
 */
@Composable
fun RoutineSummaryCard(
    eyebrow: String,
    items: List<RoutineSummaryItem>,
    openPlanLabel: String,
    onOpenPlan: () -> Unit,
    modifier: Modifier = Modifier,
    undoLabel: String? = null,
    onUndo: (() -> Unit)? = null,
) {
    val colors = MealsyTheme.colors

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MealsyShapes.card,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.divider),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = eyebrow.uppercase(),
                style = MealsyType.eyebrow,
                color = colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items.forEach { item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.title,
                            style = RoutineItemTitleStyle,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = item.scheduleLabel,
                            style = MealsyType.label,
                            color = colors.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompactPillAction(
                    text = openPlanLabel,
                    filled = true,
                    onClick = onOpenPlan,
                    modifier = Modifier.weight(1f),
                )
                if (undoLabel != null && onUndo != null) {
                    CompactPillAction(
                        text = undoLabel,
                        filled = false,
                        onClick = onUndo,
                    )
                }
            }
        }
    }
}

private val PreviewRoutineItems =
    listOf(
        RoutineSummaryItem("Morning water", "Daily · 07:00"),
        RoutineSummaryItem("Evening walk", "Every other day"),
        RoutineSummaryItem("Screens off", "Daily · 22:00"),
        RoutineSummaryItem("Pantry reset", "Monthly · 1st"),
    )

@Preview(name = "RoutineSummaryCard light", widthDp = 390)
@Composable
private fun RoutineSummaryCardLightPreview() {
    MealsyTheme(darkTheme = false) {
        Surface(color = MealsyTheme.colors.canvas) {
            RoutineSummaryCard(
                eyebrow = "Routine saved · 4 habits",
                items = PreviewRoutineItems,
                openPlanLabel = "Open Plan",
                onOpenPlan = {},
                undoLabel = "Undo",
                onUndo = {},
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Preview(
    name = "RoutineSummaryCard dark",
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun RoutineSummaryCardDarkPreview() {
    MealsyTheme(darkTheme = true) {
        Surface(color = MealsyTheme.colors.canvas) {
            RoutineSummaryCard(
                eyebrow = "Routine saved · 4 habits",
                items = PreviewRoutineItems,
                openPlanLabel = "Open Plan",
                onOpenPlan = {},
                undoLabel = "Undo",
                onUndo = {},
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}
