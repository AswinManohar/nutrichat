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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType

private val SymptomCardLabelStyle = MealsyType.body.copy(fontWeight = FontWeight.Medium)

/**
 * Inline chat card rendered below Olli's reply when a symptom has been logged.
 *
 * Mirrors [RoutineSummaryCard] (`surface` fill, `1.dp` `divider` border,
 * [MealsyShapes.card], uppercase `eyebrow`, primary `ink` pill button, and
 * optional outlined `hairline` Undo pill).
 *
 * @param eyebrow Eyebrow header copy (rendered uppercase via [MealsyType.eyebrow]).
 * @param label Symptom display name (e.g. `"Headache"`).
 * @param severity Severity value `1..10`, or `null` when unrated.
 * @param statusText Trailing muted status copy (e.g. `"Today · No severity"` or `"6/10 · Moderate"`).
 * @param modifier Modifier applied to the outer card.
 * @param undone Renders the symptom label struck through and muted when `true`.
 * @param primaryLabel Optional label for the primary `ink` pill button (e.g. `"Rate 1–10"` or `"View symptoms"`).
 * @param onPrimaryClick Optional click handler for the primary button.
 * @param undoLabel Optional label for the secondary outlined pill button.
 * @param onUndo Optional click handler for the secondary button.
 */
@Composable
fun SymptomSummaryCard(
    eyebrow: String,
    label: String,
    severity: Int?,
    statusText: String,
    modifier: Modifier = Modifier,
    undone: Boolean = false,
    primaryLabel: String? = null,
    onPrimaryClick: (() -> Unit)? = null,
    undoLabel: String? = null,
    onUndo: (() -> Unit)? = null,
) {
    val colors = MealsyTheme.colors
    val labelStyle =
        if (undone) {
            SymptomCardLabelStyle.copy(textDecoration = TextDecoration.LineThrough)
        } else {
            SymptomCardLabelStyle
        }
    val hasPrimary = primaryLabel != null && onPrimaryClick != null
    val hasUndo = undoLabel != null && onUndo != null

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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SeverityBadgeCircle(severity = severity, size = 32.dp)
                    Text(
                        text = label,
                        style = labelStyle,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.alpha(if (undone) 0.6f else 1f),
                    )
                }
                Text(
                    text = statusText,
                    style = MealsyType.label,
                    color = colors.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (hasPrimary || hasUndo) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (hasPrimary) {
                        CompactPillAction(
                            text = primaryLabel!!,
                            filled = true,
                            onClick = onPrimaryClick!!,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (hasUndo) {
                        CompactPillAction(
                            text = undoLabel!!,
                            filled = false,
                            onClick = onUndo!!,
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "SymptomSummaryCard light", widthDp = 390)
@Composable
private fun SymptomSummaryCardLightPreview() {
    MealsyTheme(darkTheme = false) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SymptomSummaryCard(
                    eyebrow = "Symptom logged by Olli",
                    label = "Headache",
                    severity = null,
                    statusText = "Today · No severity",
                    primaryLabel = "Rate 1–10",
                    onPrimaryClick = {},
                    undoLabel = "Undo",
                    onUndo = {},
                )
                SymptomSummaryCard(
                    eyebrow = "Symptom logged by Olli",
                    label = "Acid reflux",
                    severity = 8,
                    statusText = "8/10 · Severe",
                    primaryLabel = "View symptoms",
                    onPrimaryClick = {},
                    undoLabel = "Undo",
                    onUndo = {},
                )
            }
        }
    }
}

@Preview(
    name = "SymptomSummaryCard dark",
    widthDp = 390,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun SymptomSummaryCardDarkPreview() {
    MealsyTheme(darkTheme = true) {
        Surface(color = MealsyTheme.colors.canvas) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SymptomSummaryCard(
                    eyebrow = "Symptom logged by Olli",
                    label = "Headache",
                    severity = null,
                    statusText = "Today · No severity",
                    primaryLabel = "Rate 1–10",
                    onPrimaryClick = {},
                    undoLabel = "Undo",
                    onUndo = {},
                )
                SymptomSummaryCard(
                    eyebrow = "Symptom undone",
                    label = "Headache",
                    severity = null,
                    statusText = "Removed",
                    undone = true,
                )
            }
        }
    }
}
