package app.mealsy.android.ui.symptoms

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mealsy.android.R
import app.mealsy.android.design.components.MealsyButton
import app.mealsy.android.design.components.MealsyButtonStyle
import app.mealsy.android.design.components.MealsyDialog
import app.mealsy.android.design.components.SeverityCapsuleSlider
import app.mealsy.android.design.components.SeverityConcentricBadge
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.rememberMealsyHaptics
import app.mealsy.domain.SeverityBand
import app.mealsy.domain.severityBandFor
import java.util.Locale

private const val DEFAULT_SEVERITY = 5
private const val SEVERE_THRESHOLD = 7

/** Formats a server-owned band label into sentence case (e.g. `"moderate"` -> `"Moderate"`). */
internal fun formatSeverityBand(band: String?): String? =
    band?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
        }

/**
 * Compact flat modal shared by `SymptomsScreen` and Chat's inline symptom card
 * to rate or update an entry's 1–10 severity using [SeverityConcentricBadge]
 * and [SeverityCapsuleSlider].
 */
@Composable
internal fun RateSeverityDialog(
    symptomLabel: String,
    initialSeverity: Int?,
    severityBands: List<SeverityBand>,
    saving: Boolean,
    errorText: String?,
    onSave: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val haptics = rememberMealsyHaptics()
    var severity by remember(initialSeverity) {
        mutableIntStateOf((initialSeverity ?: DEFAULT_SEVERITY).coerceIn(1, 10))
    }
    val bandLabel = formatSeverityBand(severityBandFor(severity, severityBands))
    val readoutColor = if (severity >= SEVERE_THRESHOLD) colors.terracotta else colors.ink

    MealsyDialog(
        onDismissRequest = onDismiss,
        title = symptomLabel,
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SeverityConcentricBadge(
                    severity = severity,
                    outerRingColor = colors.divider.copy(alpha = 0.55f),
                )
                Text(
                    text = bandLabel ?: stringResource(R.string.log_symptom_severity_value, severity),
                    style = MealsyType.display,
                    color = readoutColor,
                )
                if (bandLabel != null) {
                    Text(
                        text = stringResource(R.string.log_symptom_severity_value, severity),
                        style = MealsyType.label,
                        color = colors.muted,
                    )
                }
                SeverityCapsuleSlider(
                    value = severity,
                    onValueChange = { severity = it },
                    enabled = !saving,
                    contentDescription = stringResource(R.string.log_symptom_severity_cd),
                    stateDescription = stringResource(R.string.log_symptom_severity_state, severity),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.log_symptom_scale_low),
                        style = MealsyType.tinyTag,
                        color = colors.muted,
                    )
                    Text(
                        text = stringResource(R.string.log_symptom_scale_mid),
                        style = MealsyType.tinyTag,
                        color = colors.muted,
                    )
                    Text(
                        text = stringResource(R.string.log_symptom_scale_high),
                        style = MealsyType.tinyTag,
                        color = colors.muted,
                    )
                }
                if (errorText != null) {
                    Text(
                        text = errorText,
                        style = MealsyType.label,
                        color = colors.terracottaOutlineText,
                    )
                }
            }
        },
        buttons = {
            MealsyButton(
                text =
                    if (saving) {
                        stringResource(R.string.rate_symptom_saving)
                    } else {
                        stringResource(R.string.rate_symptom_save)
                    },
                onClick = {
                    haptics.confirm()
                    onSave(severity)
                },
                enabled = !saving,
                style = MealsyButtonStyle.Primary,
            )
            MealsyButton(
                text = stringResource(R.string.symptoms_cancel),
                onClick = onDismiss,
                enabled = !saving,
                style = MealsyButtonStyle.Secondary,
            )
        },
    )
}
