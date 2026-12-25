package app.mealsy.android.design.components

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.mealsyTween

private val BadgeDigitStyle =
    MealsyType.badge.copy(
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
    )

private const val SEVERE_THRESHOLD = 7
private const val MILD_MAX = 3
private const val MODERATE_MAX = 6
private const val UNRATED_LABEL = "?"
private const val OUTER_BASE_DP = 82f
private const val OUTER_STEP_DP = 3.2f
private const val MID_BASE_DP = 58f
private const val MID_STEP_DP = 2.1f
private const val OUTER_UNRATED_DP = 88f
private const val MID_UNRATED_DP = 62f

/** Resolved pastel fill and matching dark ink color for a symptom severity circle. */
internal data class SeverityBadgeColors(
    val fill: Color,
    val text: Color,
)

/**
 * Resolves the flat pastel palette for [severity]:
 * - `null` (unrated): `powder`
 * - `1..3` (mild): `leaf`
 * - `4..6` (moderate): `butter`
 * - `7..10` (severe): `terracotta` (warm red, never pink)
 */
@Composable
internal fun resolveSeverityBadgeColors(severity: Int?): SeverityBadgeColors {
    val colors = MealsyTheme.colors
    return when {
        severity == null -> SeverityBadgeColors(colors.powder, colors.powderText)
        severity <= MILD_MAX -> SeverityBadgeColors(colors.leaf, colors.leafText)
        severity <= MODERATE_MAX -> SeverityBadgeColors(colors.butter, colors.butterText)
        else -> SeverityBadgeColors(colors.terracotta, colors.terracottaText)
    }
}

/**
 * Flat circular severity badge (`32–36dp`) displaying the tabular integer
 * severity `1..10`, or `"?"` when [severity] is `null`.
 *
 * Uses `leaf` (1–3), `butter` (4–6), `terracotta` (7–10), and `powder`
 * (unrated) strictly inside the small circle per `android/CLAUDE.md`.
 *
 * @param severity Severity value `1..10`, or `null` for an unrated entry.
 * @param modifier Modifier applied to the badge circle.
 * @param size Diameter of the circle (default `36.dp`).
 * @param contentDescription Optional accessibility description; cleared from
 *   semantics when `null` because sibling labels normally describe the row.
 */
@Composable
fun SeverityBadgeCircle(
    severity: Int?,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    contentDescription: String? = null,
) {
    val clamped = severity?.coerceIn(1, 10)
    val badgeColors = resolveSeverityBadgeColors(clamped)
    val semanticsModifier =
        if (contentDescription != null) {
            Modifier.semantics { this.contentDescription = contentDescription }
        } else {
            Modifier.clearAndSetSemantics {}
        }

    Box(
        modifier =
            modifier
                .size(size)
                .clip(CircleShape)
                .background(badgeColors.fill)
                .then(semanticsModifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = clamped?.toString() ?: UNRATED_LABEL,
            style = BadgeDigitStyle,
            color = badgeColors.text,
            maxLines = 1,
        )
    }
}

/**
 * Three flat concentric circles (no gradients, no shadows) centering a `36.dp`
 * [SeverityBadgeCircle].
 *
 * The outer and middle rings expand subtly from severity `1` to `10`, shifting
 * the middle ring to a muted `terracotta` tint at `7..10`. Ring transitions
 * snap immediately under [app.mealsy.android.design.theme.LocalReducedMotion].
 *
 * @param severity Current severity `1..10`, or `null` when unrated.
 * @param modifier Modifier applied to the fixed `120.dp` square container.
 * @param outerRingColor Fill for the outermost tonal ring. Defaults to
 *   `surface` for use on `canvas`; callers inside a `surface` dialog can pass
 *   a subtle tonal alternative such as `divider.copy(alpha = 0.55f)`.
 * @param contentDescription Optional accessibility label for the badge; cleared
 *   when `null` so an adjacent readout announces severity once.
 */
@Composable
fun SeverityConcentricBadge(
    severity: Int?,
    modifier: Modifier = Modifier,
    outerRingColor: Color = MealsyTheme.colors.surface,
    contentDescription: String? = null,
) {
    val colors = MealsyTheme.colors
    val clamped = severity?.coerceIn(1, 10)
    val isSevere = clamped != null && clamped >= SEVERE_THRESHOLD

    val targetOuter =
        if (clamped == null) OUTER_UNRATED_DP.dp else (OUTER_BASE_DP + clamped * OUTER_STEP_DP).dp
    val targetMid =
        if (clamped == null) MID_UNRATED_DP.dp else (MID_BASE_DP + clamped * MID_STEP_DP).dp
    val targetMidColor =
        if (isSevere) colors.terracotta.copy(alpha = 0.24f) else colors.oliveTrack

    val outerSize by animateDpAsState(
        targetValue = targetOuter,
        animationSpec = mealsyTween(180),
        label = "severity-ring-outer",
    )
    val midSize by animateDpAsState(
        targetValue = targetMid,
        animationSpec = mealsyTween(180),
        label = "severity-ring-mid",
    )
    val midColor by animateColorAsState(
        targetValue = targetMidColor,
        animationSpec = mealsyTween(180),
        label = "severity-ring-mid-color",
    )

    val semanticsModifier =
        if (contentDescription != null) {
            Modifier.semantics { this.contentDescription = contentDescription }
        } else {
            Modifier.clearAndSetSemantics {}
        }

    Box(
        modifier = modifier.size(120.dp).then(semanticsModifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(outerSize)
                    .clip(CircleShape)
                    .background(outerRingColor),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(midSize)
                        .clip(CircleShape)
                        .background(midColor),
                contentAlignment = Alignment.Center,
            ) {
                SeverityBadgeCircle(severity = clamped, size = 36.dp)
            }
        }
    }
}

@Preview(name = "SeverityConcentricBadge light", widthDp = 390)
@Composable
private fun SeverityConcentricBadgeLightPreview() {
    MealsyTheme(darkTheme = false) {
        Surface(color = MealsyTheme.colors.canvas) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SeverityConcentricBadge(severity = null)
                SeverityConcentricBadge(severity = 2)
                SeverityConcentricBadge(severity = 5)
            }
        }
    }
}

@Preview(
    name = "SeverityConcentricBadge dark",
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun SeverityConcentricBadgeDarkPreview() {
    MealsyTheme(darkTheme = true) {
        Surface(color = MealsyTheme.colors.canvas) {
            Row(
                modifier = Modifier.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SeverityConcentricBadge(severity = 2)
                SeverityConcentricBadge(severity = 5)
                SeverityConcentricBadge(severity = 8)
            }
        }
    }
}
