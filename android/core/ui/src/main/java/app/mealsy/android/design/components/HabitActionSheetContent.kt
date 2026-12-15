package app.mealsy.android.design.components

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType

private val ActionSheetRowLabelStyle = MealsyType.body.copy(fontWeight = FontWeight.Medium)

/**
 * Caller-supplied localized copy for [HabitActionSheetContent].
 *
 * Keeping all strings in this parameter object ensures `:core:ui` contains no
 * hardcoded user-facing literals and `:app` sources every string from
 * `strings.xml`.
 *
 * @property closeContentDescription Accessibility label for the top-right close button.
 * @property markDoneLabel Action row label when the habit is not yet done today.
 * @property unmarkTodayLabel Action row label when the habit is already done today.
 * @property changeTimeLabel Action row label for updating the habit's scheduled time.
 * @property talkToOlliLabel Action row label for opening Chat pre-seeded about this habit.
 * @property editHabitLabel Action row label for opening the full habit/frequency editor.
 * @property skipTodayLabel Action row label for marking today as skipped without deleting.
 * @property pauseOrRemoveLabel Destructive-toned action row label for pausing or removing.
 */
@Immutable
data class HabitActionSheetLabels(
    val closeContentDescription: String,
    val markDoneLabel: String,
    val unmarkTodayLabel: String,
    val changeTimeLabel: String,
    val talkToOlliLabel: String,
    val editHabitLabel: String,
    val skipTodayLabel: String,
    val pauseOrRemoveLabel: String,
)

/**
 * Three-group habit action sheet body rendered inside an `:app`-owned
 * `ModalBottomSheet` (or standalone in previews and goldens).
 *
 * Follows Mealsy's warm flat token system (no shadows, no gradients, no pure
 * black/white):
 * - Header: centered 48dp pastel icon circle, title, schedule subtitle, and
 *   top-right close [CircleIconButton].
 * - Group 1 (`surface` card): **Mark as done** / **Unmark today** and **Change time**.
 * - Group 2 (`surface` card): **Talk to Olli about it** and **Edit habit and frequency**.
 * - Group 3 (`surface` card): **Skip today** and **Pause or remove habit**
 *   (`terracottaOutlineText`).
 *
 * @param title Habit name shown in the sheet header.
 * @param scheduleLabel Schedule and time subtitle (e.g. `"Daily · 22:00"`).
 * @param icon Stroked icon from [MealsyIcons] shown inside the 48dp pastel circle.
 * @param tone Pastel tone from [TagTone] for the header icon circle.
 * @param completedToday Whether the habit is already completed today.
 * @param labels Localized labels and accessibility descriptions.
 * @param onClose Invoked when the close button is tapped.
 * @param onToggleCompleted Invoked when Mark as done / Unmark today is tapped.
 * @param onChangeTime Invoked when Change time is tapped.
 * @param onTalkToOlli Invoked when Talk to Olli about it is tapped.
 * @param onEditHabit Invoked when Edit habit and frequency is tapped.
 * @param onSkipToday Invoked when Skip today is tapped.
 * @param onPauseOrRemove Invoked when Pause or remove habit is tapped.
 * @param modifier Modifier applied to the root sheet column.
 * @param timeLabel Optional trailing time value shown on the Change time row (e.g. `"22:00"`).
 */
@Composable
fun HabitActionSheetContent(
    title: String,
    scheduleLabel: String,
    icon: ImageVector,
    tone: TagTone,
    completedToday: Boolean,
    labels: HabitActionSheetLabels,
    onClose: () -> Unit,
    onToggleCompleted: () -> Unit,
    onChangeTime: () -> Unit,
    onTalkToOlli: () -> Unit,
    onEditHabit: () -> Unit,
    onSkipToday: () -> Unit,
    onPauseOrRemove: () -> Unit,
    modifier: Modifier = Modifier,
    timeLabel: String? = null,
) {
    val colors = MealsyTheme.colors
    val resolvedTone = tone.resolve()

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(colors.canvas)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 48.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    modifier = Modifier.size(48.dp),
                    shape = CircleShape,
                    color = resolvedTone.fill,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = resolvedTone.text,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Text(
                    text = title,
                    style = MealsyType.section,
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = scheduleLabel,
                    style = MealsyType.label,
                    color = colors.muted,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            CircleIconButton(
                icon = MealsyIcons.Close,
                contentDescription = labels.closeContentDescription,
                onClick = onClose,
                size = 32.dp,
                modifier = Modifier.align(Alignment.TopEnd),
            )
        }

        ActionSheetGroupCard {
            ActionSheetRow(
                icon = MealsyIcons.Check,
                iconTint = colors.olive,
                label = if (completedToday) labels.unmarkTodayLabel else labels.markDoneLabel,
                labelColor = colors.ink,
                onClick = onToggleCompleted,
            )
            SheetGroupDivider()
            ActionSheetRow(
                icon = MealsyIcons.Clock,
                iconTint = colors.ink,
                label = labels.changeTimeLabel,
                labelColor = colors.ink,
                trailingText = timeLabel,
                showChevron = true,
                onClick = onChangeTime,
            )
        }

        ActionSheetGroupCard {
            ActionSheetRow(
                icon = MealsyIcons.Chat,
                iconTint = colors.ink,
                label = labels.talkToOlliLabel,
                labelColor = colors.ink,
                onClick = onTalkToOlli,
            )
            SheetGroupDivider()
            ActionSheetRow(
                icon = MealsyIcons.Sliders,
                iconTint = colors.ink,
                label = labels.editHabitLabel,
                labelColor = colors.ink,
                showChevron = true,
                onClick = onEditHabit,
            )
        }

        ActionSheetGroupCard {
            ActionSheetRow(
                icon = MealsyIcons.SkipForward,
                iconTint = colors.ink,
                label = labels.skipTodayLabel,
                labelColor = colors.ink,
                onClick = onSkipToday,
            )
            SheetGroupDivider()
            ActionSheetRow(
                icon = MealsyIcons.Trash,
                iconTint = colors.terracottaOutlineText,
                label = labels.pauseOrRemoveLabel,
                labelColor = colors.terracottaOutlineText,
                onClick = onPauseOrRemove,
            )
        }
    }
}

@Composable
private fun ActionSheetGroupCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MealsyTheme.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MealsyShapes.card,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.divider),
    ) {
        Column(content = content)
    }
}

@Composable
private fun SheetGroupDivider() {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MealsyTheme.colors.divider),
    )
}

@Composable
private fun ActionSheetRow(
    icon: ImageVector,
    iconTint: Color,
    label: String,
    labelColor: Color,
    onClick: () -> Unit,
    trailingText: String? = null,
    showChevron: Boolean = false,
) {
    val colors = MealsyTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val background = if (pressed) colors.surfacePressed else Color.Transparent

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .background(background)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = ActionSheetRowLabelStyle,
            color = labelColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailingText != null) {
            Text(
                text = trailingText,
                style = MealsyType.label,
                color = colors.muted,
                maxLines = 1,
            )
        }
        if (showChevron) {
            Icon(
                imageVector = MealsyIcons.ChevronRight,
                contentDescription = null,
                tint = colors.inactive,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

private val PreviewActionSheetLabels =
    HabitActionSheetLabels(
        closeContentDescription = "Close",
        markDoneLabel = "Mark as done",
        unmarkTodayLabel = "Unmark today",
        changeTimeLabel = "Change time",
        talkToOlliLabel = "Talk to Olli about it",
        editHabitLabel = "Edit habit and frequency",
        skipTodayLabel = "Skip today",
        pauseOrRemoveLabel = "Pause or remove habit",
    )

@Preview(name = "HabitActionSheetContent light", widthDp = 390)
@Composable
private fun HabitActionSheetContentLightPreview() {
    MealsyTheme(darkTheme = false) {
        HabitActionSheetContent(
            title = "Screens off",
            scheduleLabel = "Daily · 22:00",
            icon = MealsyIcons.Moon,
            tone = TagTone.Pink,
            completedToday = false,
            timeLabel = "22:00",
            labels = PreviewActionSheetLabels,
            onClose = {},
            onToggleCompleted = {},
            onChangeTime = {},
            onTalkToOlli = {},
            onEditHabit = {},
            onSkipToday = {},
            onPauseOrRemove = {},
        )
    }
}

@Preview(
    name = "HabitActionSheetContent dark",
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun HabitActionSheetContentDarkPreview() {
    MealsyTheme(darkTheme = true) {
        HabitActionSheetContent(
            title = "Morning water",
            scheduleLabel = "Daily · 07:00",
            icon = MealsyIcons.Droplet,
            tone = TagTone.Powder,
            completedToday = true,
            timeLabel = "07:00",
            labels = PreviewActionSheetLabels,
            onClose = {},
            onToggleCompleted = {},
            onChangeTime = {},
            onTalkToOlli = {},
            onEditHabit = {},
            onSkipToday = {},
            onPauseOrRemove = {},
        )
    }
}
