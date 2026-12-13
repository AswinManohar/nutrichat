package app.mealsy.android.design.components

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType

/** Horizontal space reserved for the curved tail on the bubble's outer edge. */
val CHAT_BUBBLE_TAIL_WIDTH: Dp = 8.dp

/**
 * Typography used inside chat bubbles: 16sp Geist with 22sp line height and
 * tabular numerals, matching Juno's conversational bubble legibility.
 */
val ChatBubbleTextStyle = MealsyType.body.copy(fontSize = 16.sp, lineHeight = 22.sp)

/** Who authored a [ChatBubble], driving its color and corner/tail treatment. */
enum class ChatBubbleAuthor {
    /** The coach ("Olli"): `surface` bg, `ink` text, aligned to the start. */
    Coach,

    /** The user: `userBubble` bg, `userBubbleText` text, aligned to the end. */
    User,
}

/**
 * Speech-bubble shape with rounded corners and an optional curved Juno/iMessage
 * tail on the bottom-start (Coach) or bottom-end (User) edge.
 *
 * The bubble body is always inset by [tailWidth] on the tail side, even when
 * [showTail] is `false`, so stacked bubbles in a consecutive run share an exact
 * vertical body edge while only the final bubble flares out into a tail.
 *
 * @param author Determines which side receives the tail and grouped corners.
 * @param showTail Whether to draw the curved tail at the bottom corner.
 * @param isFirstInRun Whether this bubble opens a run; continuation bubbles use
 *   [groupedCornerRadius] on the inner top corner facing the previous bubble.
 * @param tailWidth Width reserved for the tail flare.
 * @param cornerRadius Primary outer corner radius.
 * @param groupedCornerRadius Tighter corner radius between stacked bubbles.
 */
class ChatBubbleShape(
    private val author: ChatBubbleAuthor,
    private val showTail: Boolean = true,
    private val isFirstInRun: Boolean = true,
    private val tailWidth: Dp = CHAT_BUBBLE_TAIL_WIDTH,
    private val cornerRadius: Dp = 22.dp,
    private val groupedCornerRadius: Dp = 22.dp,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val tw = with(density) { tailWidth.toPx() }.coerceAtMost(size.width * 0.25f)
        val isCoach = author == ChatBubbleAuthor.Coach
        val left = if (isCoach) tw else 0f
        val right = if (isCoach) size.width else size.width - tw
        val w = size.width
        val h = size.height.coerceAtLeast(1f)
        val bodyW = (right - left).coerceAtLeast(1f)

        val r = minOf(with(density) { cornerRadius.toPx() }, bodyW / 2f, h / 2f)
        val gr = minOf(with(density) { groupedCornerRadius.toPx() }, r)

        val tl = if (isCoach && !isFirstInRun) gr else r
        val tr = if (!isCoach && !isFirstInRun) gr else r
        val br = if (!isCoach && !showTail) gr else r
        val bl = if (isCoach && !showTail) gr else r

        if (!showTail) {
            return Outline.Rounded(
                RoundRect(
                    left = left,
                    top = 0f,
                    right = right,
                    bottom = h,
                    topLeftCornerRadius = CornerRadius(tl),
                    topRightCornerRadius = CornerRadius(tr),
                    bottomRightCornerRadius = CornerRadius(br),
                    bottomLeftCornerRadius = CornerRadius(bl),
                ),
            )
        }

        val tailH = minOf(with(density) { 14.dp.toPx() }, h * 0.42f)
        val tuckLift = with(density) { 1.5.dp.toPx() }
        val tipLift = with(density) { 1.dp.toPx() }

        val path =
            Path().apply {
                if (isCoach) {
                    val tailBase =
                        minOf(
                            with(density) { 10.dp.toPx() },
                            (bodyW - br).coerceAtLeast(0f),
                        )
                    moveTo(left + tl, 0f)
                    lineTo(right - tr, 0f)
                    arcTo(
                        rect = Rect(right - 2 * tr, 0f, right, 2 * tr),
                        startAngleDegrees = -90f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(right, h - br)
                    arcTo(
                        rect = Rect(right - 2 * br, h - 2 * br, right, h),
                        startAngleDegrees = 0f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(left + tailBase, h)
                    cubicTo(
                        x1 = left + tailBase * 0.35f,
                        y1 = h - tuckLift,
                        x2 = left - tw * 0.15f,
                        y2 = h,
                        x3 = 0f,
                        y3 = h,
                    )
                    cubicTo(
                        x1 = left - tw * 0.55f,
                        y1 = h - tipLift,
                        x2 = left,
                        y2 = h - tailH * 0.35f,
                        x3 = left,
                        y3 = h - tailH,
                    )
                    lineTo(left, tl)
                    arcTo(
                        rect = Rect(left, 0f, left + 2 * tl, 2 * tl),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    close()
                } else {
                    val tailBase =
                        minOf(
                            with(density) { 10.dp.toPx() },
                            (bodyW - bl).coerceAtLeast(0f),
                        )
                    moveTo(tl, 0f)
                    lineTo(right - tr, 0f)
                    arcTo(
                        rect = Rect(right - 2 * tr, 0f, right, 2 * tr),
                        startAngleDegrees = -90f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(right, h - tailH)
                    cubicTo(
                        x1 = right,
                        y1 = h - tailH * 0.35f,
                        x2 = right + tw * 0.55f,
                        y2 = h - tipLift,
                        x3 = w,
                        y3 = h,
                    )
                    cubicTo(
                        x1 = right + tw * 0.15f,
                        y1 = h,
                        x2 = right - tailBase * 0.35f,
                        y2 = h - tuckLift,
                        x3 = right - tailBase,
                        y3 = h,
                    )
                    lineTo(bl, h)
                    arcTo(
                        rect = Rect(0f, h - 2 * bl, 2 * bl, h),
                        startAngleDegrees = 90f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    lineTo(0f, tl)
                    arcTo(
                        rect = Rect(0f, 0f, 2 * tl, 2 * tl),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = 90f,
                        forceMoveTo = false,
                    )
                    close()
                }
            }
        return Outline.Generic(path)
    }
}

/**
 * A plain-text chat message bubble with optional curved speech tail, stacked-run
 * corner grouping, pastel metadata tags, and tap-to-toggle or persistent
 * timestamp.
 *
 * @param text The message body.
 * @param author Who sent the message, driving color, alignment, and tail side.
 * @param modifier Modifier applied to the outer container.
 * @param timestamp Optional 11sp `inactive`-colored timestamp shown below the
 *   bubble, aligned to the bubble body edge.
 * @param showTail Whether to render the curved tail (true for the last bubble in
 *   a consecutive run).
 * @param isFirstInRun Whether this bubble starts a consecutive run.
 * @param maxWidthFraction Maximum fraction of available width the bubble may take.
 * @param onClick Optional click handler applied to the bubble surface.
 * @param tags Optional row of pastel `TagChip`s shown below the text.
 */
@Composable
fun ChatBubble(
    text: String,
    author: ChatBubbleAuthor,
    modifier: Modifier = Modifier,
    timestamp: String? = null,
    showTail: Boolean = true,
    isFirstInRun: Boolean = true,
    maxWidthFraction: Float = 0.82f,
    onClick: (() -> Unit)? = null,
    tags: @Composable (RowScope.() -> Unit)? = null,
) {
    val colors = MealsyTheme.colors
    val textColor = if (author == ChatBubbleAuthor.Coach) colors.ink else colors.userBubbleText
    ChatBubble(
        author = author,
        modifier = modifier,
        timestamp = timestamp,
        showTail = showTail,
        isFirstInRun = isFirstInRun,
        maxWidthFraction = maxWidthFraction,
        onClick = onClick,
        tags = tags,
    ) {
        Text(text = text, style = ChatBubbleTextStyle, color = textColor)
    }
}

/**
 * Rich-content [ChatBubble] overload that lets callers render custom body
 * content (such as `MarkdownText`) inside the styled, tailed bubble container.
 *
 * @param author Who sent the message, driving color, alignment, and tail side.
 * @param modifier Modifier applied to the outer container.
 * @param timestamp Optional 11sp `inactive`-colored timestamp shown below the
 *   bubble, aligned to the bubble body edge.
 * @param showTail Whether to render the curved tail (true for the last bubble in
 *   a consecutive run).
 * @param isFirstInRun Whether this bubble starts a consecutive run.
 * @param maxWidthFraction Maximum fraction of available width the bubble may take.
 * @param onClick Optional click handler applied to the bubble surface.
 * @param tags Optional row of pastel `TagChip`s shown below [content].
 * @param content The message body rendered inside the bubble.
 */
@Composable
fun ChatBubble(
    author: ChatBubbleAuthor,
    modifier: Modifier = Modifier,
    timestamp: String? = null,
    showTail: Boolean = true,
    isFirstInRun: Boolean = true,
    maxWidthFraction: Float = 0.82f,
    onClick: (() -> Unit)? = null,
    tags: @Composable (RowScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = MealsyTheme.colors
    val isCoach = author == ChatBubbleAuthor.Coach
    val bubbleColor = if (isCoach) colors.surface else colors.userBubble
    val shape =
        ChatBubbleShape(
            author = author,
            showTail = showTail,
            isFirstInRun = isFirstInRun,
        )
    val horizontalAlignment = if (isCoach) Alignment.Start else Alignment.End
    val startPad = if (isCoach) 16.dp + CHAT_BUBBLE_TAIL_WIDTH else 16.dp
    val endPad = if (isCoach) 16.dp else 16.dp + CHAT_BUBBLE_TAIL_WIDTH

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = horizontalAlignment,
    ) {
        Column(
            modifier =
                Modifier
                    .widthIn(max = 999.dp)
                    .fillMaxWidthFraction(maxWidthFraction)
                    .clip(shape)
                    .background(bubbleColor)
                    .then(
                        if (isCoach) {
                            Modifier.border(BorderStroke(1.dp, colors.divider), shape)
                        } else {
                            Modifier
                        },
                    )
                    .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                    .padding(start = startPad, end = endPad, top = 12.dp, bottom = 12.dp),
        ) {
            content()
            if (tags != null) {
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = tags,
                )
            }
        }
        if (timestamp != null) {
            Text(
                text = timestamp,
                style = MealsyType.label.copy(fontSize = 11.sp),
                color = colors.inactive,
                modifier =
                    Modifier.padding(
                        start = if (isCoach) CHAT_BUBBLE_TAIL_WIDTH + 4.dp else 0.dp,
                        end = if (isCoach) 0.dp else CHAT_BUBBLE_TAIL_WIDTH + 4.dp,
                        top = 4.dp,
                    ),
            )
        }
    }
}

/**
 * Constrains this composable to a fraction of its parent's max width,
 * matching CSS `max-width: N%` semantics (as opposed to [Modifier.fillMaxWidth]
 * which would also stretch a short message to the full fraction).
 */
private fun Modifier.fillMaxWidthFraction(fraction: Float): Modifier =
    this.layout { measurable, constraints ->
        val maxW = (constraints.maxWidth * fraction).toInt()
        val placeable = measurable.measure(constraints.copy(maxWidth = maxW))
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }

@Preview(name = "ChatBubble light", widthDp = 390)
@Composable
private fun ChatBubblePreviewLight() {
    MealsyTheme(darkTheme = false) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ChatBubble(
                    text = "Hi! Good to see you.",
                    author = ChatBubbleAuthor.Coach,
                    showTail = false,
                    isFirstInRun = true,
                )
                ChatBubble(
                    text = "Here's what I found for your lunch — 412 kcal, 28g protein.",
                    author = ChatBubbleAuthor.Coach,
                    showTail = true,
                    isFirstInRun = false,
                    timestamp = "07:39 PM",
                )
                ChatBubble(
                    text = "two eggs and toast",
                    author = ChatBubbleAuthor.User,
                    timestamp = "07:38 PM",
                )
            }
        }
    }
}

@Preview(name = "ChatBubble dark", widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ChatBubblePreviewDark() {
    MealsyTheme(darkTheme = true) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ChatBubble(
                    text = "Hi! Good to see you.",
                    author = ChatBubbleAuthor.Coach,
                    showTail = false,
                    isFirstInRun = true,
                )
                ChatBubble(
                    text = "Here's what I found for your lunch — 412 kcal, 28g protein.",
                    author = ChatBubbleAuthor.Coach,
                    showTail = true,
                    isFirstInRun = false,
                    timestamp = "07:39 PM",
                )
                ChatBubble(
                    text = "two eggs and toast",
                    author = ChatBubbleAuthor.User,
                    timestamp = "07:38 PM",
                )
            }
        }
    }
}
