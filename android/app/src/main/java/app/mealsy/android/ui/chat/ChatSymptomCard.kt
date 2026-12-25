package app.mealsy.android.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.mealsy.android.R
import app.mealsy.android.design.components.SymptomSummaryCard
import app.mealsy.android.ui.symptoms.RateSeverityDialog
import app.mealsy.android.ui.symptoms.formatSeverityBand
import app.mealsy.domain.SeverityBand
import app.mealsy.domain.severityBandFor

/**
 * Renders an inline [SymptomSummaryCard] below Olli's coach bubble for a
 * `CoachAction.SymptomLogged` side effect.
 *
 * - Unrated state: primary pill `"Rate 1–10"` opens [RateSeverityDialog] to
 *   call `PATCH /symptoms/{id}`; outlined `"Undo"` calls `DELETE /symptoms/{id}`.
 * - Rated state: primary pill switches to `"View symptoms"` navigating to
 *   `ROUTE_SYMPTOMS`.
 * - Undone state: eyebrow switches to `"SYMPTOM UNDONE"`, label is struck
 *   through, and action pills are hidden.
 */
@Composable
internal fun SymptomActionCardRow(
    msg: ChatMsg.SymptomCard,
    severityBands: List<SeverityBand>,
    onRequestBands: () -> Unit,
    onOpenSymptoms: () -> Unit,
    onRate: (Int, () -> Unit) -> Unit,
    onUndo: () -> Unit,
) {
    var showRateDialog by remember(msg.id) { mutableStateOf(false) }

    if (showRateDialog) {
        RateSeverityDialog(
            symptomLabel = msg.action.label,
            initialSeverity = msg.severity,
            severityBands = severityBands,
            saving = msg.rating,
            errorText =
                if (msg.rateError) {
                    stringResource(R.string.rate_symptom_error)
                } else {
                    null
                },
            onSave = { severity ->
                onRate(severity) { showRateDialog = false }
            },
            onDismiss = { showRateDialog = false },
        )
    }

    val eyebrow =
        if (msg.undone) {
            stringResource(R.string.chat_symptom_undone_eyebrow)
        } else {
            stringResource(R.string.chat_symptom_logged_eyebrow)
        }
    val bandLabel = formatSeverityBand(msg.severityBand)
    val statusText =
        when {
            msg.undone -> stringResource(R.string.chat_symptom_removed_status)
            msg.severity == null -> stringResource(R.string.chat_symptom_today_unrated)
            bandLabel != null ->
                stringResource(R.string.chat_symptom_rated_with_band, msg.severity, bandLabel)
            else -> stringResource(R.string.chat_symptom_rated_status, msg.severity)
        }
    val primaryLabel =
        when {
            msg.undone -> null
            msg.severity == null -> stringResource(R.string.chat_symptom_rate_cta)
            else -> stringResource(R.string.chat_symptom_view_all)
        }
    val onPrimary: (() -> Unit)? =
        when {
            msg.undone -> null
            msg.severity == null -> {
                {
                    onRequestBands()
                    showRateDialog = true
                }
            }
            else -> onOpenSymptoms
        }
    val undoLabel =
        when {
            msg.undone -> null
            msg.undoing -> stringResource(R.string.chat_symptom_undoing)
            else -> stringResource(R.string.chat_symptom_undo)
        }

    SymptomSummaryCard(
        eyebrow = eyebrow,
        label = msg.action.label,
        severity = msg.severity,
        statusText = statusText,
        undone = msg.undone,
        primaryLabel = primaryLabel,
        onPrimaryClick = onPrimary,
        undoLabel = undoLabel,
        onUndo = if (undoLabel != null) onUndo else null,
    )
}

/**
 * Renders an inline [SymptomSummaryCard] for a permission-first
 * `CoachAction.SymptomProposed` action.
 *
 * - Pending state: eyebrow `"LOG THIS SYMPTOM?"`, `"Log symptom"` opens the
 *   pre-filled [app.mealsy.android.ui.symptoms.LogSymptomSheet], and `"Dismiss"`
 *   collapses the card locally without saving.
 * - Dismissed state: muted `"SYMPTOM DISMISSED"` record with no action buttons.
 * - Logged state: flips to `"SYMPTOM LOGGED"` with `"View symptoms"` and `"Undo"`.
 * - Undone state: eyebrow switches to `"SYMPTOM UNDONE"` with no action buttons.
 */
@Composable
internal fun SymptomProposalCardRow(
    msg: ChatMsg.SymptomProposalCard,
    severityBands: List<SeverityBand>,
    onOpenSheet: () -> Unit,
    onDismiss: () -> Unit,
    onOpenSymptoms: () -> Unit,
    onUndo: () -> Unit,
) {
    val defaultLabel = stringResource(R.string.chat_symptom_proposal_default_label)
    val isLogged = msg.loggedSymptomId != null
    val label =
        when {
            isLogged -> msg.loggedLabel ?: msg.action.label ?: defaultLabel
            else -> msg.action.label ?: defaultLabel
        }
    val severity = if (isLogged) msg.loggedSeverity else msg.action.severity
    val bandLabel =
        if (isLogged) {
            formatSeverityBand(msg.loggedSeverityBand ?: severityBandFor(severity, severityBands))
        } else {
            formatSeverityBand(severityBandFor(severity, severityBands))
        }
    val eyebrow =
        when {
            msg.undone -> stringResource(R.string.chat_symptom_undone_eyebrow)
            msg.dismissed -> stringResource(R.string.chat_symptom_dismissed_eyebrow)
            isLogged -> stringResource(R.string.chat_symptom_proposal_logged_eyebrow)
            else -> stringResource(R.string.chat_symptom_proposal_eyebrow)
        }
    val statusText =
        when {
            msg.undone -> stringResource(R.string.chat_symptom_removed_status)
            msg.dismissed -> stringResource(R.string.chat_symptom_dismissed_status)
            isLogged && severity == null -> stringResource(R.string.chat_symptom_today_unrated)
            severity == null -> stringResource(R.string.chat_symptom_proposal_review_hint)
            bandLabel != null -> stringResource(R.string.chat_symptom_rated_with_band, severity, bandLabel)
            else -> stringResource(R.string.chat_symptom_rated_status, severity)
        }
    val primaryLabel =
        when {
            msg.undone || msg.dismissed -> null
            isLogged -> stringResource(R.string.chat_symptom_view_all)
            else -> stringResource(R.string.chat_symptom_proposal_log_cta)
        }
    val onPrimary: (() -> Unit)? =
        when {
            msg.undone || msg.dismissed -> null
            isLogged -> onOpenSymptoms
            else -> onOpenSheet
        }
    val secondaryLabel =
        when {
            msg.undone || msg.dismissed -> null
            isLogged && msg.undoing -> stringResource(R.string.chat_symptom_undoing)
            isLogged -> stringResource(R.string.chat_symptom_undo)
            else -> stringResource(R.string.chat_symptom_proposal_dismiss)
        }
    val onSecondary: (() -> Unit)? =
        when {
            msg.undone || msg.dismissed -> null
            isLogged -> onUndo
            else -> onDismiss
        }

    SymptomSummaryCard(
        eyebrow = eyebrow,
        label = label,
        severity = severity,
        statusText = statusText,
        undone = msg.undone || msg.dismissed,
        primaryLabel = primaryLabel,
        onPrimaryClick = onPrimary,
        undoLabel = secondaryLabel,
        onUndo = onSecondary,
    )
}
