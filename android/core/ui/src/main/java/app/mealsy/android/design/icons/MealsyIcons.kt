package app.mealsy.android.design.icons

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.theme.MealsyTheme

/**
 * Converts a `<circle cx cy r>` primitive into an equivalent two-arc path
 * string with explicit whitespace between arc flags and coordinates so
 * Compose's [PathParser] never mis-tokenizes flag-adjacent digits.
 */
private fun circlePath(
    cx: Float,
    cy: Float,
    r: Float,
): String = "M${cx - r} $cy A$r $r 0 1 0 ${cx + r} $cy A$r $r 0 1 0 ${cx - r} $cy Z"

/**
 * Builds a 24x24 stroked line icon from one or more SVG path strings, using
 * Mealsy's warm line-icon spec: 2dp stroke, round caps and joins, nominal
 * [Color.Black] tint that callers override via `Icon(tint = ...)`.
 */
private fun strokedIcon(
    name: String,
    strokeWidth: Float = 2f,
    vararg pathData: String,
): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        pathData.forEach { d ->
            addPath(
                pathData = PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

/**
 * Builds a 24x24 filled icon (used only for [MealsyIcons.Sparkle], which the
 * design renders as a solid organic shape rather than a stroked outline).
 */
private fun filledIcon(
    name: String,
    pathData: String,
): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        addPath(
            pathData = PathParser().parsePathString(pathData).toNodes(),
            fill = SolidColor(Color.Black),
        )
    }.build()

/**
 * Builds the 120x12 olive squiggle underline used under the onboarding
 * welcome headline. Unlike every other icon in this file it is not on the
 * 24-grid: its native size is 120dp x 12dp with a 3dp stroke.
 */
private fun squiggleIcon(): ImageVector =
    ImageVector.Builder(
        name = "Squiggle",
        defaultWidth = 120.dp,
        defaultHeight = 12.dp,
        viewportWidth = 120f,
        viewportHeight = 12f,
    ).apply {
        addPath(
            pathData =
                PathParser()
                    .parsePathString("M2 8c10-6 20 6 30 0s20 6 30 0 20 6 30 0 16 4 26 0")
                    .toNodes(),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 3f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }.build()

/**
 * The Mealsy icon set: a cohesive 24-grid, 2dp stroked line family (round caps
 * and joins, warm rounded Bézier silhouettes matching the food-category icons).
 *
 * Every path avoids concatenated SVG arc flags (preferring explicit cubic
 * Béziers or space-separated arcs) so Android Compose's [PathParser] renders
 * every curve faithfully. Every icon uses a nominal [Color.Black] tint —
 * callers supply the real token color via `Icon(imageVector = ..., tint = ...)`.
 * [Sparkle] is the single filled icon in the set.
 *
 * Icon accessors follow the PascalCase-property convention of
 * `androidx.compose.material.icons.Icons`, so ktlint's property-naming rule is
 * suppressed on this object.
 */
@Suppress("ktlint:standard:property-naming")
object MealsyIcons {
    private var _home: ImageVector? = null

    /** Bottom nav "Home" tab: cozy cottage with curved roof peak and arched doorway. */
    val Home: ImageVector
        get() =
            _home ?: strokedIcon(
                name = "Home",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M3.5 10.6 L10.7 4.4 C11.45 3.75 12.55 3.75 13.3 4.4 L20.5 10.6",
                        "M5.5 9.2 V18 C5.5 19.38 6.62 20.5 8 20.5 H16 C17.38 20.5 18.5 19.38 18.5 18 V9.2",
                        "M9.75 20.5 V15.25 C9.75 14.01 10.76 13 12 13 C13.24 13 14.25 14.01 14.25 15.25 V20.5",
                    ),
            ).also { _home = it }

    private var _bowl: ImageVector? = null

    /** Saved-meal / confirm-card bowl icon: softly rounded bowl with subtle base foot. */
    val Bowl: ImageVector
        get() =
            _bowl ?: strokedIcon(
                name = "Bowl",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M3.8 11 H20.2 C20.2 15.9 16.6 19.4 12 19.4 C7.4 19.4 3.8 15.9 3.8 11 Z",
                        "M8.8 19.4 H15.2",
                    ),
            ).also { _bowl = it }

    private var _bowlBars: ImageVector? = null

    /** Bottom nav "Meals" tab: warm meal bowl with three softly curving steam wisps. */
    val BowlBars: ImageVector
        get() =
            _bowlBars ?: strokedIcon(
                name = "BowlBars",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M4.2 12.4 H19.8 C19.8 16.9 16.4 20 12 20 C7.6 20 4.2 16.9 4.2 12.4 Z",
                        "M8.2 9.2 C7.7 8 8.7 7 8.2 5.8",
                        "M12 9 C11.5 7.6 12.5 6.4 12 4.8",
                        "M15.8 9.2 C15.3 8 16.3 7 15.8 5.8",
                    ),
            ).also { _bowlBars = it }

    private var _breakfast: ImageVector? = null

    /** Meal-type icon for breakfast: warm morning sunrise over a gentle horizon. */
    val Breakfast: ImageVector
        get() =
            _breakfast ?: strokedIcon(
                name = "Breakfast",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M3.5 17.2 H20.5",
                        "M7 17.2 C7 14.33 9.24 12 12 12 C14.76 12 17 14.33 17 17.2",
                        "M12 6 V8.5",
                        "M6.3 8.5 L8 10.2",
                        "M17.7 8.5 L16 10.2",
                    ),
            ).also { _breakfast = it }

    private var _lunch: ImageVector? = null

    /** Meal-type icon for lunch: cozy bowl with angled chopsticks tucked in. */
    val Lunch: ImageVector
        get() =
            _lunch ?: strokedIcon(
                name = "Lunch",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M4.2 12.5 H19.8 C19.8 16.8 16.4 20 12 20 C7.6 20 4.2 16.8 4.2 12.5 Z",
                        "M14.5 12.5 L17.8 5.2",
                        "M11.2 12.5 L13.4 6.2",
                    ),
            ).also { _lunch = it }

    private var _dinner: ImageVector? = null

    /** Meal-type icon for dinner: covered dinner cloche dome on a platter. */
    val Dinner: ImageVector
        get() =
            _dinner ?: strokedIcon(
                name = "Dinner",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M3.5 17.5 H20.5",
                        "M5 17.5 C5 12.53 8.13 9 12 9 C15.87 9 19 12.53 19 17.5",
                        "M12 9 V6.8",
                        "M10.4 6.5 H13.6",
                    ),
            ).also { _dinner = it }

    private var _snack: ImageVector? = null

    /** Meal-type icon for snacks: plump, smooth crescent moon. */
    val Snack: ImageVector
        get() =
            _snack ?: strokedIcon(
                name = "Snack",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M18.2 14.8 C16.9 17.9 13.4 19.6 10.1 18.7 C6.5 17.7 4.4 14.0 5.4 10.4 " +
                            "C6.1 7.8 8.2 5.9 10.8 5.3 C9.4 7.7 9.7 10.8 11.7 12.8 " +
                            "C13.5 14.6 16.0 15.3 18.2 14.8 Z",
                    ),
            ).also { _snack = it }

    private var _lineChart: ImageVector? = null

    /** Bottom nav "Trends" tab: softly rounded L-axis with smooth rising curve and arrowhead. */
    val LineChart: ImageVector
        get() =
            _lineChart ?: strokedIcon(
                name = "LineChart",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M4.5 5 V16.5 C4.5 18.16 5.84 19.5 7.5 19.5 H19.5",
                        "M8 15 L11.1 11.4 C11.55 10.9 12.3 10.9 12.75 11.4 L14.0 12.8 " +
                            "C14.45 13.3 15.2 13.25 15.6 12.7 L19.1 7.6",
                        "M16.2 7.4 H19.4 V10.6",
                    ),
            ).also { _lineChart = it }

    private var _chat: ImageVector? = null

    /** Bottom nav "Chat" tab: pillowy rounded speech bubble with curved bottom-left tail. */
    val Chat: ImageVector
        get() =
            _chat ?: strokedIcon(
                name = "Chat",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M5 18.8 L5.6 15.6 C4.45 14.45 3.75 12.95 3.75 11.3 " +
                            "C3.75 7.6 7.44 4.75 12 4.75 C16.56 4.75 20.25 7.6 20.25 11.3 " +
                            "C20.25 15.0 16.56 17.85 12 17.85 C10.75 17.85 9.55 17.63 8.48 17.24 " +
                            "L5 18.8 Z",
                    ),
            ).also { _chat = it }

    private var _plus: ImageVector? = null

    /** FAB "log a meal" glyph (Option A: bold, optically balanced warm plus). */
    val Plus: ImageVector
        get() =
            _plus ?: strokedIcon(
                name = "Plus",
                strokeWidth = 2.5f,
                pathData = arrayOf("M12 5.5 V18.5", "M5.5 12 H18.5"),
            ).also { _plus = it }

    private var _chevronRight: ImageVector? = null

    /** List-row disclosure chevron with softened apex. */
    val ChevronRight: ImageVector
        get() =
            _chevronRight ?: strokedIcon(
                name = "ChevronRight",
                strokeWidth = 2f,
                pathData = arrayOf("M9.5 6.5 L14.6 11.55 C14.85 11.8 14.85 12.2 14.6 12.45 L9.5 17.5"),
            ).also { _chevronRight = it }

    private var _chevronLeft: ImageVector? = null

    /** Circular back button chevron with softened apex. */
    val ChevronLeft: ImageVector
        get() =
            _chevronLeft ?: strokedIcon(
                name = "ChevronLeft",
                strokeWidth = 2f,
                pathData = arrayOf("M14.5 6.5 L9.4 11.55 C9.15 11.8 9.15 12.2 9.4 12.45 L14.5 17.5"),
            ).also { _chevronLeft = it }

    private var _check: ImageVector? = null

    /** Toggles, toasts, selection cards: rounded-bend checkmark. */
    val Check: ImageVector
        get() =
            _check ?: strokedIcon(
                name = "Check",
                strokeWidth = 2.4f,
                pathData = arrayOf("M5 12.5 L9.4 16.9 C9.8 17.3 10.45 17.3 10.85 16.9 L19 8.2"),
            ).also { _check = it }

    private var _close: ImageVector? = null

    /** Dismiss / close glyph: optically balanced rounded cross. */
    val Close: ImageVector
        get() =
            _close ?: strokedIcon(
                name = "Close",
                strokeWidth = 2f,
                pathData = arrayOf("M6.5 6.5 L17.5 17.5", "M17.5 6.5 L6.5 17.5"),
            ).also { _close = it }

    private var _trash: ImageVector? = null

    /** Swipe-to-delete and recording-discard bin glyph. */
    val Trash: ImageVector
        get() =
            _trash ?: strokedIcon(
                name = "Trash",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M4.5 7 H19.5",
                        "M9.5 7 V5.5 C9.5 4.67 10.17 4 11 4 H13 C13.83 4 14.5 4.67 14.5 5.5 V7",
                        "M6.5 7 L7.3 18.2 C7.4 19.5 8.48 20.5 9.8 20.5 H14.2 " +
                            "C15.52 20.5 16.6 19.5 16.7 18.2 L17.5 7",
                        "M10.2 11.2 V16.5",
                        "M13.8 11.2 V16.5",
                    ),
            ).also { _trash = it }

    private var _sparkle: ImageVector? = null

    /** Filled coach-note sparkle: soft curved four-point star. */
    val Sparkle: ImageVector
        get() =
            _sparkle ?: filledIcon(
                name = "Sparkle",
                pathData =
                    "M12 2.5 C12.4 8.2 15.8 11.6 21.5 12 C15.8 12.4 12.4 15.8 12 21.5 " +
                        "C11.6 15.8 8.2 12.4 2.5 12 C8.2 11.6 11.6 8.2 12 2.5 Z",
            ).also { _sparkle = it }

    private var _mic: ImageVector? = null

    /** Voice input microphone: rounded capsule, U-cradle, stem, and base. */
    val Mic: ImageVector
        get() =
            _mic ?: strokedIcon(
                name = "Mic",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M9 6 C9 4.34 10.34 3 12 3 C13.66 3 15 4.34 15 6 V11.5 " +
                            "C15 13.16 13.66 14.5 12 14.5 C10.34 14.5 9 13.16 9 11.5 Z",
                        "M6 11.2 C6 14.7 8.69 17.5 12 17.5 C15.31 17.5 18 14.7 18 11.2",
                        "M12 17.5 V21",
                        "M9 21 H15",
                    ),
            ).also { _mic = it }

    private var _send: ImageVector? = null

    /** Chat input send glyph: crisp upward arrow with softened tip. */
    val Send: ImageVector
        get() =
            _send ?: strokedIcon(
                name = "Send",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M12 18.5 V5.5",
                        "M6.5 11 L11.55 5.95 C11.8 5.7 12.2 5.7 12.45 5.95 L17.5 11",
                    ),
            ).also { _send = it }

    private var _gear: ImageVector? = null

    /** Home screen settings button: clean 6-tooth rounded cog with center bore. */
    val Gear: ImageVector
        get() =
            _gear ?: strokedIcon(
                name = "Gear",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        circlePath(cx = 12f, cy = 12f, r = 2.8f),
                        "M10.4 3.3 H13.6 L14.3 5.6 L16.4 6.8 L18.6 6.2 L20.2 9.0 " +
                            "L18.6 10.8 V13.2 L20.2 15.0 L18.6 17.8 L16.4 17.2 L14.3 18.4 " +
                            "L13.6 20.7 H10.4 L9.7 18.4 L7.6 17.2 L5.4 17.8 L3.8 15.0 " +
                            "L5.4 13.2 V10.8 L3.8 9.0 L5.4 6.2 L7.6 6.8 L9.7 5.6 Z",
                    ),
            ).also { _gear = it }

    private var _camera: ImageVector? = null

    /** Photo capture glyph: rounded camera silhouette with raised prism and circular lens. */
    val Camera: ImageVector
        get() =
            _camera ?: strokedIcon(
                name = "Camera",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M4 9.5 C4 8.12 5.12 7 6.5 7 H8.1 L9.4 5.2 " +
                            "C9.75 4.75 10.28 4.5 10.85 4.5 H13.15 C13.72 4.5 14.25 4.75 14.6 5.2 " +
                            "L15.9 7 H17.5 C18.88 7 20 8.12 20 9.5 V17 " +
                            "C20 18.38 18.88 19.5 17.5 19.5 H6.5 C5.12 19.5 4 18.38 4 17 Z",
                        circlePath(cx = 12f, cy = 13.2f, r = 3.3f),
                    ),
            ).also { _camera = it }

    private var _plan: ImageVector? = null

    /** Bottom nav "Plan" tab: softly rounded calendar with top pins and inner checkmark. */
    val Plan: ImageVector
        get() =
            _plan ?: strokedIcon(
                name = "Plan",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M4 7.5 C4 5.84 5.34 4.5 7 4.5 H17 C18.66 4.5 20 5.84 20 7.5 V17.5 " +
                            "C20 19.16 18.66 20.5 17 20.5 H7 C5.34 20.5 4 19.16 4 17.5 Z",
                        "M8.5 2.75 V5.75",
                        "M15.5 2.75 V5.75",
                        "M4 9.5 H20",
                        "M9 14.8 L11.1 16.9 C11.35 17.15 11.75 17.15 12 16.9 L15.5 13.1",
                    ),
            ).also { _plan = it }

    private var _droplet: ImageVector? = null

    /** Hydration habit glyph: smooth organic water droplet. */
    val Droplet: ImageVector
        get() =
            _droplet ?: strokedIcon(
                name = "Droplet",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M12 3.2 C12 3.2 6.2 10.1 6.2 14.4 C6.2 17.6 8.8 20.2 12 20.2 " +
                            "C15.2 20.2 17.8 17.6 17.8 14.4 C17.8 10.1 12 3.2 12 3.2 Z",
                    ),
            ).also { _droplet = it }

    private var _walk: ImageVector? = null

    /** Movement habit glyph: warm minimalist walking figure in mid-stride. */
    val Walk: ImageVector
        get() =
            _walk ?: strokedIcon(
                name = "Walk",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        circlePath(cx = 13.2f, cy = 5.2f, r = 1.9f),
                        "M12.2 9.2 L10.6 14.2 L8.2 20",
                        "M10.8 14.0 L14.4 16.0 L15.2 20",
                        "M7.2 12.6 L9.4 10.0 C9.9 9.4 10.7 9.1 11.5 9.2 L13.8 9.6 L16.5 12.2",
                    ),
            ).also { _walk = it }

    private var _moon: ImageVector? = null

    /** Sleep and screens-off habit glyph: calm crescent moon. */
    val Moon: ImageVector
        get() =
            _moon ?: strokedIcon(
                name = "Moon",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M19.5 13.4 C18.4 17.2 14.9 19.8 10.9 19.5 C6.7 19.2 3.7 15.4 4.1 11.2 " +
                            "C4.5 7.4 7.4 4.5 11.1 4.1 C9.7 6.7 10.1 10.0 12.2 12.1 " +
                            "C14.1 14.0 16.9 14.4 19.5 13.4 Z",
                    ),
            ).also { _moon = it }

    private var _wind: ImageVector? = null

    /** Mindfulness and breathwork habit glyph: three softly curling breeze lines. */
    val Wind: ImageVector
        get() =
            _wind ?: strokedIcon(
                name = "Wind",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M4 8.5 H14.5 C16.2 8.5 17.5 7.2 17.5 5.75 " +
                            "C17.5 4.4 16.4 3.5 15.1 3.5 C13.9 3.5 13 4.3 12.8 5.4",
                        "M4 12.5 H17.5 C19.2 12.5 20.5 13.8 20.5 15.25 " +
                            "C20.5 16.6 19.4 17.5 18.1 17.5 C16.9 17.5 16 16.7 15.8 15.6",
                        "M4 16.5 H10.5 C11.9 16.5 13 17.6 13 18.8 " +
                            "C13 19.8 12.2 20.5 11.2 20.5 C10.3 20.5 9.6 19.9 9.5 19.1",
                    ),
            ).also { _wind = it }

    private var _clock: ImageVector? = null

    /** Time-schedule glyph: round clock face with hour and minute hands. */
    val Clock: ImageVector
        get() =
            _clock ?: strokedIcon(
                name = "Clock",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        circlePath(cx = 12f, cy = 12f, r = 8.5f),
                        "M12 7.5 V12 L15 14",
                    ),
            ).also { _clock = it }

    private var _sliders: ImageVector? = null

    /** Edit-habit and frequency glyph: two horizontal slider tracks with round thumbs. */
    val Sliders: ImageVector
        get() =
            _sliders ?: strokedIcon(
                name = "Sliders",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M4 8.5 H6.8",
                        "M11.2 8.5 H20",
                        circlePath(cx = 9f, cy = 8.5f, r = 2.2f),
                        "M4 15.5 H12.8",
                        "M17.2 15.5 H20",
                        circlePath(cx = 15f, cy = 15.5f, r = 2.2f),
                    ),
            ).also { _sliders = it }

    private var _skipForward: ImageVector? = null

    /** Skip-day glyph: softly rounded forward triangle paired with an end bar. */
    val SkipForward: ImageVector
        get() =
            _skipForward ?: strokedIcon(
                name = "SkipForward",
                strokeWidth = 2f,
                pathData =
                    arrayOf(
                        "M5.5 6.8 C5.5 5.95 6.45 5.45 7.15 5.95 L13.85 10.95 " +
                            "C14.45 11.4 14.45 12.3 13.85 12.75 L7.15 17.75 " +
                            "C6.45 18.25 5.5 17.75 5.5 16.9 Z",
                        "M17.5 6.2 V17.5",
                    ),
            ).also { _skipForward = it }

    private var _squiggle: ImageVector? = null

    /**
     * Onboarding olive squiggle underline. Not a 24-grid icon: native size
     * is 120dp x 12dp with a 3dp stroke — size accordingly when placing it.
     */
    val Squiggle: ImageVector
        get() = _squiggle ?: squiggleIcon().also { _squiggle = it }

    /** All icons paired with their names, for the icon-grid preview. */
    internal val all: List<Pair<String, ImageVector>>
        get() =
            listOf(
                "Home" to Home,
                "Bowl" to Bowl,
                "BowlBars" to BowlBars,
                "Breakfast" to Breakfast,
                "Lunch" to Lunch,
                "Dinner" to Dinner,
                "Snack" to Snack,
                "LineChart" to LineChart,
                "Chat" to Chat,
                "Plus" to Plus,
                "ChevronRight" to ChevronRight,
                "ChevronLeft" to ChevronLeft,
                "Check" to Check,
                "Close" to Close,
                "Trash" to Trash,
                "Sparkle" to Sparkle,
                "Mic" to Mic,
                "Send" to Send,
                "Gear" to Gear,
                "Camera" to Camera,
                "Plan" to Plan,
                "Droplet" to Droplet,
                "Walk" to Walk,
                "Moon" to Moon,
                "Wind" to Wind,
                "Clock" to Clock,
                "Sliders" to Sliders,
                "SkipForward" to SkipForward,
            )
}

/** Renders every [MealsyIcons] entry at 24dp with its name, for visual review. */
@Composable
private fun MealsyIconsGrid() {
    Surface(color = MealsyTheme.colors.canvas) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
        ) {
            items(MealsyIcons.all) { (name, icon) ->
                androidx.compose.foundation.layout.Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = name,
                        tint = MealsyTheme.colors.ink,
                        modifier = Modifier.padding(4.dp),
                    )
                    Text(text = name, style = MaterialThemeLabel(), color = MealsyTheme.colors.muted)
                }
            }
        }
    }
}

/** Small helper so the preview grid doesn't need a MealsyType import cycle. */
@Composable
private fun MaterialThemeLabel() = androidx.compose.material3.MaterialTheme.typography.labelSmall

@Preview(name = "Icon grid light", widthDp = 390)
@Composable
private fun MealsyIconsGridPreviewLight() {
    MealsyTheme(darkTheme = false) { MealsyIconsGrid() }
}

@Preview(name = "Icon grid dark", widthDp = 390, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun MealsyIconsGridPreviewDark() {
    MealsyTheme(darkTheme = true) { MealsyIconsGrid() }
}
