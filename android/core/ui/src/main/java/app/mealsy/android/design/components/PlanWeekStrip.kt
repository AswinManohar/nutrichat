package app.mealsy.android.design.components

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.mealsyTween

/**
 * One day entry in [PlanWeekStrip].
 *
 * @property shortLabel Short two-letter weekday caption (e.g. `"Mo"`).
 * @property dayNumber Day of month rendered with tabular numerals.
 * @property dateIso ISO-8601 date identifier (`YYYY-MM-DD`).
 * @property isToday Whether this day represents the user's current local day.
 */
@Immutable
data class PlanWeekDay(
    val shortLabel: String,
    val dayNumber: Int,
    val dateIso: String,
    val isToday: Boolean,
)

/**
 * Seven-day Monday-Sunday week selector strip for the Plan screen.
 *
 * Highlights the selected day with an `ink` circular pill (`canvas` tabular
 * numeral) and outlines today with a subtle `hairline` ring when another day
 * is selected. Each day column is at least 48dp tall and exposes [Role.Tab],
 * `selected`, and a caller-supplied localized content description for TalkBack.
 *
 * @param days The week's days in display order (typically Monday through Sunday).
 * @param selectedDateIso The ISO date of the currently selected day.
 * @param onSelectDay Invoked when the user selects a day.
 * @param dayContentDescription Builds the accessible label for each [PlanWeekDay].
 * @param modifier Modifier applied to the strip row.
 */
@Composable
fun PlanWeekStrip(
    days: List<PlanWeekDay>,
    selectedDateIso: String,
    onSelectDay: (PlanWeekDay) -> Unit,
    dayContentDescription: (PlanWeekDay) -> String,
    modifier: Modifier = Modifier,
) {
    val colors = MealsyTheme.colors

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        days.forEach { day ->
            val isSelected = day.dateIso == selectedDateIso
            val interactionSource = remember(day.dateIso) { MutableInteractionSource() }
            val pillBg by animateColorAsState(
                targetValue = if (isSelected) colors.ink else Color.Transparent,
                animationSpec = mealsyTween(150),
                label = "week-day-bg",
            )
            val numberColor by animateColorAsState(
                targetValue = if (isSelected) colors.canvas else colors.ink,
                animationSpec = mealsyTween(150),
                label = "week-day-text",
            )
            val todayRingModifier =
                if (day.isToday && !isSelected) {
                    Modifier.border(width = 1.dp, color = colors.hairline, shape = CircleShape)
                } else {
                    Modifier
                }
            val accessibilityLabel = dayContentDescription(day)

            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelectDay(day) },
                        )
                        .semantics(mergeDescendants = true) {
                            role = Role.Tab
                            selected = isSelected
                            contentDescription = accessibilityLabel
                        }
                        .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = day.shortLabel,
                    style = MealsyType.label,
                    color = if (isSelected) colors.ink else colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
                Box(
                    modifier =
                        Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(pillBg)
                            .then(todayRingModifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = day.dayNumber.toString(),
                        style = MealsyType.badge,
                        color = numberColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private val PreviewWeekDays =
    listOf(
        PlanWeekDay("Mo", 14, "2026-12-14", isToday = true),
        PlanWeekDay("Tu", 15, "2026-12-15", isToday = false),
        PlanWeekDay("We", 16, "2026-12-16", isToday = false),
        PlanWeekDay("Th", 17, "2026-12-17", isToday = false),
        PlanWeekDay("Fr", 18, "2026-12-18", isToday = false),
        PlanWeekDay("Sa", 19, "2026-12-19", isToday = false),
        PlanWeekDay("Su", 20, "2026-12-20", isToday = false),
    )

@Preview(name = "PlanWeekStrip light", widthDp = 390)
@Composable
private fun PlanWeekStripLightPreview() {
    MealsyTheme(darkTheme = false) {
        Surface(color = MealsyTheme.colors.canvas) {
            PlanWeekStrip(
                days = PreviewWeekDays,
                selectedDateIso = "2026-12-14",
                onSelectDay = {},
                dayContentDescription = { "${it.shortLabel} ${it.dayNumber}" },
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Preview(name = "PlanWeekStrip dark", widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun PlanWeekStripDarkPreview() {
    MealsyTheme(darkTheme = true) {
        Surface(color = MealsyTheme.colors.canvas) {
            PlanWeekStrip(
                days = PreviewWeekDays,
                selectedDateIso = "2026-12-16",
                onSelectDay = {},
                dayContentDescription = { "${it.shortLabel} ${it.dayNumber}" },
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}
