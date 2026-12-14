package app.mealsy.android.design.components

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.mealsyTween

private const val COMPLETED_TITLE_ALPHA = 0.55f

/**
 * Daily checklist card row for one scheduled habit or daily-plan item.
 *
 * Renders a `surface` card (`1.dp` `divider` border, [MealsyShapes.card]) with
 * a 36dp [PastelIconCircle], title (soft strike-through and muted alpha when
 * [completed]), tabular-numeral schedule subtitle, and a right-side 28dp
 * circular check-off button inside a 48dp minimum touch target with a calm
 * 150ms fill transition to `ink` and full TalkBack [Role.Checkbox] /
 * [ToggleableState] semantics.
 *
 * @param title Habit or daily-plan item title.
 * @param scheduleLabel Schedule and time subtitle (e.g. `"Daily · 07:00"`).
 * @param icon Stroked icon from [MealsyIcons] rendered inside the 36dp pastel chip.
 * @param tone Pastel chip tone from [TagTone].
 * @param completed Whether the item is checked off for the displayed day.
 * @param onToggleCompleted Invoked when the right-side circular checkbox is tapped.
 * @param onClick Invoked when the row body is tapped (e.g. opens the habit action sheet).
 * @param toggleContentDescription Accessibility description for the circular check-off control.
 * @param modifier Modifier applied to the outer card.
 * @param onClickLabel Optional TalkBack action label for tapping the row body.
 */
@Composable
fun HabitPlanRow(
    title: String,
    scheduleLabel: String,
    icon: ImageVector,
    tone: TagTone,
    completed: Boolean,
    onToggleCompleted: () -> Unit,
    onClick: () -> Unit,
    toggleContentDescription: String,
    modifier: Modifier = Modifier,
    onClickLabel: String? = null,
) {
    val colors = MealsyTheme.colors
    val rowInteraction = remember { MutableInteractionSource() }
    val rowPressed by rowInteraction.collectIsPressedAsState()
    val checkInteraction = remember { MutableInteractionSource() }

    val cardBg = if (rowPressed) colors.surfacePressed else colors.surface
    val checkFill by animateColorAsState(
        targetValue = if (completed) colors.ink else Color.Transparent,
        animationSpec = mealsyTween(150),
        label = "habit-check-fill",
    )
    val checkBorder by animateColorAsState(
        targetValue = if (completed) colors.ink else colors.hairline,
        animationSpec = mealsyTween(150),
        label = "habit-check-border",
    )
    val titleColor = if (completed) colors.ink.copy(alpha = COMPLETED_TITLE_ALPHA) else colors.ink

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MealsyShapes.card,
        color = cardBg,
        border = BorderStroke(1.dp, colors.divider),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 64.dp)
                    .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable(
                            interactionSource = rowInteraction,
                            indication = null,
                            role = Role.Button,
                            onClickLabel = onClickLabel,
                            onClick = onClick,
                        ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PastelIconCircle(
                    icon = icon,
                    tone = tone,
                    size = 36.dp,
                    contentDescription = null,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style =
                            MealsyType.button.copy(
                                textDecoration =
                                    if (completed) {
                                        TextDecoration.LineThrough
                                    } else {
                                        TextDecoration.None
                                    },
                            ),
                        color = titleColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = scheduleLabel,
                        style = MealsyType.label,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .semantics { contentDescription = toggleContentDescription }
                        .triStateToggleable(
                            state = if (completed) ToggleableState.On else ToggleableState.Off,
                            interactionSource = checkInteraction,
                            indication = null,
                            role = Role.Checkbox,
                            onClick = onToggleCompleted,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(checkFill)
                            .border(width = 1.dp, color = checkBorder, shape = CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (completed) {
                        Icon(
                            imageVector = MealsyIcons.Check,
                            contentDescription = null,
                            tint = colors.canvas,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "HabitPlanRow light", widthDp = 390)
@Composable
private fun HabitPlanRowLightPreview() {
    MealsyTheme(darkTheme = false) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HabitPlanRow(
                    title = "Morning water",
                    scheduleLabel = "Daily · 07:00",
                    icon = MealsyIcons.Droplet,
                    tone = TagTone.Powder,
                    completed = true,
                    onToggleCompleted = {},
                    onClick = {},
                    toggleContentDescription = "Unmark Morning water",
                )
                HabitPlanRow(
                    title = "Evening walk",
                    scheduleLabel = "Every other day · 19:30",
                    icon = MealsyIcons.Walk,
                    tone = TagTone.Leaf,
                    completed = false,
                    onToggleCompleted = {},
                    onClick = {},
                    toggleContentDescription = "Mark Evening walk as done",
                )
            }
        }
    }
}

@Preview(name = "HabitPlanRow dark", widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun HabitPlanRowDarkPreview() {
    MealsyTheme(darkTheme = true) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HabitPlanRow(
                    title = "Morning water",
                    scheduleLabel = "Daily · 07:00",
                    icon = MealsyIcons.Droplet,
                    tone = TagTone.Powder,
                    completed = true,
                    onToggleCompleted = {},
                    onClick = {},
                    toggleContentDescription = "Unmark Morning water",
                )
                HabitPlanRow(
                    title = "Screens off",
                    scheduleLabel = "Daily · 22:00",
                    icon = MealsyIcons.Moon,
                    tone = TagTone.Pink,
                    completed = false,
                    onToggleCompleted = {},
                    onClick = {},
                    toggleContentDescription = "Mark Screens off as done",
                )
            }
        }
    }
}
