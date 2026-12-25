package app.mealsy.android.design.components

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mealsy.android.design.theme.LocalReducedMotion
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.mealsyTween
import app.mealsy.android.design.theme.rememberMealsyHaptics
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val MIN_SEVERITY = 1
private const val MAX_SEVERITY = 10
private const val SEVERITY_SPAN = MAX_SEVERITY - MIN_SEVERITY
private const val SEVERE_THRESHOLD = 7
private const val TICK_PULSE_DURATION_MS = 110L

private val SLIDER_TOUCH_HEIGHT = 48.dp
private val TRACK_HEIGHT = 32.dp
private val THUMB_SIZE = 40.dp
private val THUMB_RADIUS = 20.dp
private val THUMB_BORDER_WIDTH = 2.5.dp
private val DOT_DIAMETER = 4.dp

private val ThumbDigitStyle =
    MealsyType.badge.copy(
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
    )

/**
 * Pure hit-testing helper converting a horizontal pointer coordinate inside
 * [SeverityCapsuleSlider] to a discrete severity stop in `1..10`.
 */
internal fun severityStepForPosition(
    xPx: Float,
    widthPx: Float,
    thumbRadiusPx: Float,
): Int {
    val usable = (widthPx - thumbRadiusPx * 2f).coerceAtLeast(1f)
    val fraction = ((xPx - thumbRadiusPx) / usable).coerceIn(0f, 1f)
    return (fraction * SEVERITY_SPAN).roundToInt().plus(MIN_SEVERITY).coerceIn(MIN_SEVERITY, MAX_SEVERITY)
}

/**
 * Dotted 1–10 capsule severity slider adapted to Mealsy's flat token system.
 *
 * Renders a `32.dp` pill track (`surface` fill + `1.dp` `divider` border)
 * inside a `48.dp` touch target, with 10 evenly spaced `4.dp` step dots and a
 * `40.dp` `canvas` thumb carrying the centered tabular digit.
 *
 * Color transitions from `olive` (`1..6`) to warm `terracotta` (`7..10`).
 * Dragging or tapping across any new integer stop fires
 * [app.mealsy.android.design.theme.MealsyHaptics.tick].
 *
 * @param value Current severity stop in `1..10`.
 * @param onValueChange Called when the user selects a different stop in `1..10`.
 * @param modifier Modifier applied to the `48.dp` touch container.
 * @param enabled Whether dragging, tapping, and accessibility adjustments work.
 * @param contentDescription Optional TalkBack label describing what is rated.
 * @param stateDescription Optional TalkBack value text (defaults to `"N of 10"`).
 */
@Composable
fun SeverityCapsuleSlider(
    value: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    stateDescription: String? = null,
) {
    val colors = MealsyTheme.colors
    val haptics = rememberMealsyHaptics()
    val reducedMotion = LocalReducedMotion.current
    val clamped = value.coerceIn(MIN_SEVERITY, MAX_SEVERITY)
    val isSevere = clamped >= SEVERE_THRESHOLD

    val latestValue by rememberUpdatedState(clamped)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    var tickSeq by remember { mutableIntStateOf(0) }
    var ticking by remember { mutableStateOf(false) }

    LaunchedEffect(tickSeq) {
        if (tickSeq == 0 || reducedMotion) return@LaunchedEffect
        ticking = true
        delay(TICK_PULSE_DURATION_MS)
        ticking = false
    }

    val activeColor by animateColorAsState(
        targetValue = if (isSevere) colors.terracotta else colors.olive,
        animationSpec = mealsyTween(160),
        label = "severity-slider-active",
    )
    val filledDotAlpha = if (colors.isDark) 0.42f else 0.32f
    val filledDotColor =
        (if (isSevere) colors.terracottaText else colors.oliveText).copy(alpha = filledDotAlpha)
    val emptyDotColor = colors.muted.copy(alpha = 0.30f)

    val thumbScale by animateFloatAsState(
        targetValue = if (ticking) 1.07f else 1f,
        animationSpec = mealsyTween(90),
        label = "severity-thumb-scale",
    )

    val emitStep = { next: Int ->
        if (next != latestValue) {
            tickSeq++
            haptics.tick()
            latestOnValueChange(next)
        }
    }

    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .height(SLIDER_TOUCH_HEIGHT)
                .alpha(if (enabled) 1f else 0.35f)
                .semantics {
                    if (contentDescription != null) {
                        this.contentDescription = contentDescription
                    }
                    this.stateDescription = stateDescription ?: "$clamped of $MAX_SEVERITY"
                    progressBarRangeInfo =
                        ProgressBarRangeInfo(
                            current = clamped.toFloat(),
                            range = MIN_SEVERITY.toFloat()..MAX_SEVERITY.toFloat(),
                            steps = SEVERITY_SPAN - 1,
                        )
                    setProgress { target ->
                        if (!enabled) return@setProgress false
                        val next = target.roundToInt().coerceIn(MIN_SEVERITY, MAX_SEVERITY)
                        if (next != latestValue) {
                            emitStep(next)
                            true
                        } else {
                            false
                        }
                    }
                },
        contentAlignment = Alignment.CenterStart,
    ) {
        val density = LocalDensity.current
        val trackWidth = maxWidth
        val travel = (trackWidth - THUMB_SIZE).coerceAtLeast(1.dp)
        val fraction = (clamped - MIN_SEVERITY).toFloat() / SEVERITY_SPAN.toFloat()
        val thumbCenterTarget = THUMB_RADIUS + travel * fraction
        val thumbCenter by animateDpAsState(
            targetValue = thumbCenterTarget,
            animationSpec = mealsyTween(90),
            label = "severity-thumb-offset",
        )

        val pointerModifier =
            if (enabled) {
                Modifier
                    .pointerInput(Unit) {
                        val radiusPx = THUMB_RADIUS.toPx()
                        detectTapGestures { offset ->
                            emitStep(severityStepForPosition(offset.x, size.width.toFloat(), radiusPx))
                        }
                    }
                    .pointerInput(Unit) {
                        val radiusPx = THUMB_RADIUS.toPx()
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                emitStep(severityStepForPosition(offset.x, size.width.toFloat(), radiusPx))
                            },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                emitStep(severityStepForPosition(change.position.x, size.width.toFloat(), radiusPx))
                            },
                        )
                    }
            } else {
                Modifier
            }

        Box(
            modifier = Modifier.fillMaxSize().then(pointerModifier),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(TRACK_HEIGHT)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(1.dp, colors.divider, CircleShape),
            ) {
                val radiusPx = with(density) { THUMB_RADIUS.toPx() }
                val fillWidthPx = with(density) { thumbCenter.toPx() }
                val dotRadiusPx = with(density) { (DOT_DIAMETER / 2).toPx() }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val corner = CornerRadius(size.height / 2f, size.height / 2f)
                    if (fillWidthPx > 0f) {
                        drawRoundRect(
                            color = activeColor,
                            topLeft = Offset.Zero,
                            size = Size(fillWidthPx.coerceAtMost(size.width), size.height),
                            cornerRadius = corner,
                        )
                    }
                    val usable = (size.width - radiusPx * 2f).coerceAtLeast(1f)
                    val cy = size.height / 2f
                    for (step in MIN_SEVERITY..MAX_SEVERITY) {
                        if (step == clamped) continue
                        val stepFrac = (step - MIN_SEVERITY).toFloat() / SEVERITY_SPAN.toFloat()
                        val cx = radiusPx + usable * stepFrac
                        val color = if (step < clamped) filledDotColor else emptyDotColor
                        drawCircle(
                            color = color,
                            radius = dotRadiusPx,
                            center = Offset(cx, cy),
                        )
                    }
                }
            }

            Box(
                modifier =
                    Modifier
                        .offset(x = thumbCenter - THUMB_RADIUS)
                        .size(THUMB_SIZE)
                        .scale(thumbScale)
                        .clip(CircleShape)
                        .background(colors.canvas)
                        .border(THUMB_BORDER_WIDTH, activeColor, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = clamped.toString(),
                    style = ThumbDigitStyle,
                    color = colors.ink,
                    maxLines = 1,
                )
            }
        }
    }
}

@Preview(name = "SeverityCapsuleSlider light", widthDp = 390)
@Composable
private fun SeverityCapsuleSliderLightPreview() {
    MealsyTheme(darkTheme = false) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SeverityCapsuleSlider(value = 2, onValueChange = {}, contentDescription = "Severity")
                SeverityCapsuleSlider(value = 5, onValueChange = {}, contentDescription = "Severity")
                SeverityCapsuleSlider(value = 8, onValueChange = {}, contentDescription = "Severity")
            }
        }
    }
}

@Preview(
    name = "SeverityCapsuleSlider dark",
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun SeverityCapsuleSliderDarkPreview() {
    MealsyTheme(darkTheme = true) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SeverityCapsuleSlider(value = 2, onValueChange = {}, contentDescription = "Severity")
                SeverityCapsuleSlider(value = 5, onValueChange = {}, contentDescription = "Severity")
                SeverityCapsuleSlider(value = 8, onValueChange = {}, contentDescription = "Severity")
            }
        }
    }
}
