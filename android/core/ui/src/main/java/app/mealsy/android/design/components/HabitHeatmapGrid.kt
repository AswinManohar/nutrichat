package app.mealsy.android.design.components

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import kotlin.math.roundToInt

/**
 * The completion state of one day cell in [HabitHeatmapGrid].
 */
enum class HabitCellState {
    /** Scheduled day completed by the user. */
    Done,

    /** Scheduled day left open or skipped. */
    Missed,

    /** Unscheduled rest day for alternate-day, weekly, or monthly habits. */
    Rest,

    /** Upcoming day after today. */
    Future,
}

/**
 * One day cell rendered in [HabitHeatmapGrid].
 *
 * @property dateIso ISO-8601 local date (`YYYY-MM-DD`).
 * @property label Human-readable date label (e.g. `"Dec 14"`) for inspection or TalkBack.
 * @property state Visual completion state for that day.
 */
@Immutable
data class HabitHeatmapCell(
    val dateIso: String,
    val label: String,
    val state: HabitCellState,
)

/**
 * The deterministic coaching pulse evaluated from a habit's recent rhythm.
 */
enum class HabitPulseKind {
    /** Consistent recent cadence; calm positive affirmation. */
    Steady,

    /** Building momentum toward the current period target. */
    Building,

    /** Repeated missed occurrences; offers gentle adjust/pause actions. */
    Fading,

    /** Newly added habit without enough history yet. */
    New,
}

/**
 * Inline pulse note rendered at the foot of [HabitConsistencyCard].
 *
 * @property kind Semantic pulse state controlling tone and fading actions.
 * @property message Calm, second-person inline copy supplied by the caller.
 */
@Immutable
data class HabitPulseUi(
    val kind: HabitPulseKind,
    val message: String,
)

private val HEATMAP_TILE_SIZE = 10.dp
private val HEATMAP_TILE_RADIUS = 3.dp
private val HEATMAP_GAP = 4.dp
private val HEATMAP_REST_DOT_RADIUS = 1.5.dp
private val HEATMAP_FUTURE_DOT_RADIUS = 2.dp
private val HEATMAP_FUTURE_STROKE = 1.dp
private const val HEATMAP_REST_ALPHA = 0.45f
private const val HEATMAP_FUTURE_ALPHA = 0.7f

/**
 * Pure hit-test mapping a tap [tapX]/[tapY] in canvas pixels to a cell index
 * in column-major order (`col * rows + row`), or `null` when outside the grid.
 */
internal fun hitTestHeatmapCellIndex(
    tapX: Float,
    tapY: Float,
    canvasWidth: Float,
    tileSizePx: Float,
    rowStepPx: Float,
    rows: Int,
    columns: Int,
    cellCount: Int,
): Int? {
    if (rows <= 0 || columns <= 0 || cellCount <= 0 || canvasWidth <= 0f) return null
    val colStep =
        if (columns > 1) {
            ((canvasWidth - tileSizePx) / (columns - 1)).coerceAtLeast(tileSizePx)
        } else {
            tileSizePx
        }
    val col =
        if (columns == 1) {
            0
        } else {
            ((tapX - tileSizePx / 2f) / colStep).roundToInt().coerceIn(0, columns - 1)
        }
    val row =
        if (rows == 1) {
            0
        } else {
            ((tapY - tileSizePx / 2f) / rowStepPx).roundToInt().coerceIn(0, rows - 1)
        }
    val index = col * rows + row
    return index.takeIf { it in 0 until cellCount }
}

/**
 * Compact, breathing consistency grid drawn on pure Compose [Canvas].
 *
 * Defaults to 3 rows x 14 columns (42 days), rendering 10dp rounded tiles with
 * 3dp corner radius and 4dp vertical gaps (~38dp tall) evenly distributed
 * across the full card width with zero horizontal scrolling. Unscheduled
 * [HabitCellState.Rest] days render as subtle 3dp muted dots so alternate-day
 * and weekly schedules look calm rather than full of misses.
 *
 * @param cells Chronologically ordered cells (oldest first). When more than
 *   `rows * columns` cells are supplied, the most recent window is displayed.
 * @param startCaption Start-date caption shown below the left edge of the grid.
 * @param endCaption End-date caption shown below the right edge of the grid.
 * @param contentDescription TalkBack summary describing the grid's recent rhythm.
 * @param modifier Modifier applied to the grid container.
 * @param rows Number of rows in each column (defaults to 3).
 * @param columns Number of columns across the width (defaults to 14).
 * @param onSelectCell Optional tap callback invoked with the tapped [HabitHeatmapCell].
 */
@Composable
fun HabitHeatmapGrid(
    cells: List<HabitHeatmapCell>,
    startCaption: String,
    endCaption: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    rows: Int = 3,
    columns: Int = 14,
    onSelectCell: ((HabitHeatmapCell) -> Unit)? = null,
) {
    val colors = MealsyTheme.colors
    val safeRows = rows.coerceAtLeast(1)
    val safeColumns = columns.coerceAtLeast(1)
    val capacity = safeRows * safeColumns
    val displayCells = remember(cells, capacity) { cells.takeLast(capacity) }
    val gridHeight = HEATMAP_TILE_SIZE * safeRows + HEATMAP_GAP * (safeRows - 1)
    val doneColor = colors.olive
    val missedColor = colors.divider
    val restColor = remember(colors.inactive) { colors.inactive.copy(alpha = HEATMAP_REST_ALPHA) }
    val futureColor = remember(colors.hairline) { colors.hairline.copy(alpha = HEATMAP_FUTURE_ALPHA) }

    val tapModifier =
        if (onSelectCell != null) {
            Modifier.pointerInput(displayCells, safeRows, safeColumns, onSelectCell) {
                detectTapGestures { offset ->
                    val tilePx =
                        minOf(
                            HEATMAP_TILE_SIZE.toPx(),
                            (size.width.toFloat() - (safeColumns - 1) * HEATMAP_GAP.toPx()) / safeColumns,
                        ).coerceAtLeast(1f)
                    val rowStepPx = HEATMAP_TILE_SIZE.toPx() + HEATMAP_GAP.toPx()
                    val idx =
                        hitTestHeatmapCellIndex(
                            tapX = offset.x,
                            tapY = offset.y,
                            canvasWidth = size.width.toFloat(),
                            tileSizePx = tilePx,
                            rowStepPx = rowStepPx,
                            rows = safeRows,
                            columns = safeColumns,
                            cellCount = displayCells.size,
                        )
                    if (idx != null) {
                        onSelectCell(displayCells[idx])
                    }
                }
            }
        } else {
            Modifier
        }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(gridHeight)
                    .semantics { this.contentDescription = contentDescription }
                    .then(tapModifier),
        ) {
            val minGapPx = HEATMAP_GAP.toPx()
            val maxTilePx = HEATMAP_TILE_SIZE.toPx()
            val tileSizePx =
                minOf(
                    maxTilePx,
                    ((size.width - (safeColumns - 1) * minGapPx) / safeColumns).coerceAtLeast(2f),
                )
            val cornerRadiusPx = HEATMAP_TILE_RADIUS.toPx().coerceAtMost(tileSizePx / 2f)
            val colStepPx =
                if (safeColumns > 1) {
                    (size.width - tileSizePx) / (safeColumns - 1)
                } else {
                    0f
                }
            val rowStepPx = maxTilePx + minGapPx
            val verticalOffsetPx = (maxTilePx - tileSizePx) / 2f
            val restDotRadiusPx = HEATMAP_REST_DOT_RADIUS.toPx()
            val futureDotRadiusPx = HEATMAP_FUTURE_DOT_RADIUS.toPx()
            val futureStroke = Stroke(width = HEATMAP_FUTURE_STROKE.toPx())
            val tileSize = Size(tileSizePx, tileSizePx)
            val tileCornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx)

            for (index in displayCells.indices) {
                val cell = displayCells[index]
                val col = index / safeRows
                val row = index % safeRows
                val left = col * colStepPx
                val top = row * rowStepPx + verticalOffsetPx
                val center = Offset(left + tileSizePx / 2f, top + tileSizePx / 2f)

                when (cell.state) {
                    HabitCellState.Done -> {
                        drawRoundRect(
                            color = doneColor,
                            topLeft = Offset(left, top),
                            size = tileSize,
                            cornerRadius = tileCornerRadius,
                        )
                    }

                    HabitCellState.Missed -> {
                        drawRoundRect(
                            color = missedColor,
                            topLeft = Offset(left, top),
                            size = tileSize,
                            cornerRadius = tileCornerRadius,
                        )
                    }

                    HabitCellState.Rest -> {
                        drawCircle(
                            color = restColor,
                            radius = restDotRadiusPx,
                            center = center,
                        )
                    }

                    HabitCellState.Future -> {
                        drawCircle(
                            color = futureColor,
                            radius = futureDotRadiusPx,
                            center = center,
                            style = futureStroke,
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = startCaption,
                style = MealsyType.label,
                color = colors.inactive,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = endCaption,
                style = MealsyType.label,
                color = colors.inactive,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Consistency card for a single habit on the Habits tab.
 *
 * Renders a `surface` card (`1.dp` `divider` border, [MealsyShapes.card]) with
 * a clickable header (32dp [PastelIconCircle], title, human rhythm subtitle,
 * and outlined frequency chip), a swappable [visual] slot that defaults to
 * [HabitHeatmapGrid], a hairline divider, and the quiet inline [HabitPulseUi]
 * affirmation. When [pulse] is [HabitPulseKind.Fading], two calm pill actions
 * (**Adjust with Olli** ink pill and **Pause habit** hairline pill) appear.
 *
 * @param title Habit name shown in the card header.
 * @param rhythmLabel Human rhythm subtitle (e.g. `"6 of 7 days this week"`).
 * @param frequencyLabel Short recurrence badge (e.g. `"Daily"`, `"Every other day"`).
 * @param icon Stroked icon from [MealsyIcons] shown inside the 32dp pastel chip.
 * @param tone Pastel chip tone from [TagTone].
 * @param cells Chronological cells passed to the default [HabitHeatmapGrid].
 * @param startCaption Left caption beneath the default heatmap grid.
 * @param endCaption Right caption beneath the default heatmap grid.
 * @param gridContentDescription TalkBack summary for the default heatmap grid.
 * @param pulse Inline affirmation / fading check-in payload.
 * @param onHeaderClick Invoked when the user taps the habit header (typically opens the action sheet).
 * @param modifier Modifier applied to the outer card.
 * @param headerClickLabel Optional TalkBack action label for the clickable header.
 * @param onSelectCell Optional tap callback forwarded to the default [HabitHeatmapGrid].
 * @param adjustWithOlliLabel Label for the fading primary ink pill; rendered when [pulse] is [HabitPulseKind.Fading].
 * @param onAdjustWithOlli Callback for the fading primary ink pill.
 * @param pauseHabitLabel Label for the fading secondary outlined pill; rendered when [pulse] is [HabitPulseKind.Fading].
 * @param onPauseHabit Callback for the fading secondary outlined pill.
 * @param visual Swappable visual slot rendered between the header and pulse footer; defaults to [HabitHeatmapGrid].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HabitConsistencyCard(
    title: String,
    rhythmLabel: String,
    frequencyLabel: String,
    icon: ImageVector,
    tone: TagTone,
    cells: List<HabitHeatmapCell>,
    startCaption: String,
    endCaption: String,
    gridContentDescription: String,
    pulse: HabitPulseUi,
    onHeaderClick: () -> Unit,
    modifier: Modifier = Modifier,
    headerClickLabel: String? = null,
    onSelectCell: ((HabitHeatmapCell) -> Unit)? = null,
    adjustWithOlliLabel: String? = null,
    onAdjustWithOlli: (() -> Unit)? = null,
    pauseHabitLabel: String? = null,
    onPauseHabit: (() -> Unit)? = null,
    visual: @Composable () -> Unit = {
        HabitHeatmapGrid(
            cells = cells,
            startCaption = startCaption,
            endCaption = endCaption,
            contentDescription = gridContentDescription,
            onSelectCell = onSelectCell,
        )
    },
) {
    val colors = MealsyTheme.colors
    val headerInteraction = remember { MutableInteractionSource() }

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
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clickable(
                            interactionSource = headerInteraction,
                            indication = null,
                            role = Role.Button,
                            onClickLabel = headerClickLabel,
                            onClick = onHeaderClick,
                        ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PastelIconCircle(
                    icon = icon,
                    tone = tone,
                    size = 32.dp,
                    contentDescription = null,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style = MealsyType.button,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = rhythmLabel,
                        style = MealsyType.label,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    shape = MealsyShapes.pill,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, colors.hairline),
                ) {
                    Text(
                        text = frequencyLabel,
                        style = MealsyType.label,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            visual()

            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(colors.divider),
            )

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = pulse.message,
                    style = MealsyType.body,
                    color = if (pulse.kind == HabitPulseKind.Fading) colors.ink else colors.muted,
                )

                val showAdjust =
                    pulse.kind == HabitPulseKind.Fading &&
                        adjustWithOlliLabel != null &&
                        onAdjustWithOlli != null
                val showPause =
                    pulse.kind == HabitPulseKind.Fading &&
                        pauseHabitLabel != null &&
                        onPauseHabit != null

                if (showAdjust || showPause) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (showAdjust) {
                            CompactPillAction(
                                text = adjustWithOlliLabel!!,
                                filled = true,
                                onClick = onAdjustWithOlli!!,
                            )
                        }
                        if (showPause) {
                            CompactPillAction(
                                text = pauseHabitLabel!!,
                                filled = false,
                                onClick = onPauseHabit!!,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Compact calm pill action shared by [HabitConsistencyCard] fading prompts and [RoutineSummaryCard]. */
@Composable
internal fun CompactPillAction(
    text: String,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MealsyTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val background =
        when {
            filled && pressed -> colors.inkPressed
            filled -> colors.ink
            pressed -> colors.surfacePressed
            else -> Color.Transparent
        }
    val textColor = if (filled) colors.canvas else colors.muted
    val border = if (filled) null else BorderStroke(1.dp, colors.hairline)

    Surface(
        modifier =
            modifier
                .minimumInteractiveComponentSize()
                .heightIn(min = 36.dp)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ),
        shape = MealsyShapes.pill,
        color = background,
        border = border,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MealsyType.badge,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun previewHeatmapCells(pattern: String): List<HabitHeatmapCell> =
    List(42) { idx ->
        val state =
            when (pattern) {
                "alternate" ->
                    when {
                        idx == 41 -> HabitCellState.Future
                        idx % 2 == 1 -> HabitCellState.Rest
                        idx % 6 == 0 -> HabitCellState.Missed
                        else -> HabitCellState.Done
                    }

                "fading" ->
                    when {
                        idx >= 31 -> HabitCellState.Missed
                        idx % 3 == 0 -> HabitCellState.Missed
                        else -> HabitCellState.Done
                    }

                else ->
                    when {
                        idx % 7 == 4 -> HabitCellState.Missed
                        else -> HabitCellState.Done
                    }
            }
        HabitHeatmapCell(
            dateIso = "2026-11-${(idx + 1).toString().padStart(2, '0')}",
            label = "Day ${idx + 1}",
            state = state,
        )
    }

@Preview(name = "HabitConsistencyCard light", widthDp = 390)
@Composable
private fun HabitConsistencyCardLightPreview() {
    MealsyTheme(darkTheme = false) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HabitConsistencyCard(
                    title = "Morning water",
                    rhythmLabel = "6 of 7 days this week",
                    frequencyLabel = "Daily",
                    icon = MealsyIcons.Droplet,
                    tone = TagTone.Powder,
                    cells = previewHeatmapCells("daily"),
                    startCaption = "Nov 3",
                    endCaption = "Last 42 days · Dec 14",
                    gridContentDescription = "Morning water, 42-day consistency grid",
                    pulse =
                        HabitPulseUi(
                            kind = HabitPulseKind.Steady,
                            message = "You are keeping this up well. Morning water is sticking.",
                        ),
                    onHeaderClick = {},
                )
                HabitConsistencyCard(
                    title = "Screens off",
                    rhythmLabel = "Quiet for the last 10 days",
                    frequencyLabel = "Daily",
                    icon = MealsyIcons.Moon,
                    tone = TagTone.Pink,
                    cells = previewHeatmapCells("fading"),
                    startCaption = "Nov 3",
                    endCaption = "Last 42 days · Dec 14",
                    gridContentDescription = "Screens off, 42-day consistency grid",
                    pulse =
                        HabitPulseUi(
                            kind = HabitPulseKind.Fading,
                            message = "Skipped for 10 days. Still want to keep this, or shift the time?",
                        ),
                    onHeaderClick = {},
                    adjustWithOlliLabel = "Adjust with Olli",
                    onAdjustWithOlli = {},
                    pauseHabitLabel = "Pause habit",
                    onPauseHabit = {},
                )
            }
        }
    }
}

@Preview(
    name = "HabitConsistencyCard dark",
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun HabitConsistencyCardDarkPreview() {
    MealsyTheme(darkTheme = true) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HabitConsistencyCard(
                    title = "Evening walk",
                    rhythmLabel = "On rhythm this week",
                    frequencyLabel = "Every other day",
                    icon = MealsyIcons.Walk,
                    tone = TagTone.Leaf,
                    cells = previewHeatmapCells("alternate"),
                    startCaption = "Nov 3",
                    endCaption = "Last 42 days · Dec 14",
                    gridContentDescription = "Evening walk, 42-day consistency grid",
                    pulse =
                        HabitPulseUi(
                            kind = HabitPulseKind.Building,
                            message = "Steady alternate-day rhythm. Today is a walk day.",
                        ),
                    onHeaderClick = {},
                )
            }
        }
    }
}
