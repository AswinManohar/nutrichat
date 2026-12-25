package app.mealsy.android.ui.symptoms

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mealsy.android.R
import app.mealsy.android.design.components.Eyebrow
import app.mealsy.android.design.components.MealsyButton
import app.mealsy.android.design.components.MealsyButtonStyle
import app.mealsy.android.design.components.PillInput
import app.mealsy.android.design.components.SeverityCapsuleSlider
import app.mealsy.android.design.components.SeverityConcentricBadge
import app.mealsy.android.design.components.Stepper
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.rememberMealsyHaptics
import app.mealsy.domain.BodyRegion
import app.mealsy.domain.BodySide
import app.mealsy.domain.BodySite
import app.mealsy.domain.CoachAction
import app.mealsy.domain.NewSymptomLog
import app.mealsy.domain.PatchValue
import app.mealsy.domain.SymptomLog
import app.mealsy.domain.SymptomSuggestions
import app.mealsy.domain.SymptomUpdate
import app.mealsy.domain.severityBandFor
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val DEFAULT_SHEET_SEVERITY = 5
private const val SEVERE_THRESHOLD = 7
private const val DEFAULT_DURATION_MIN = 30
private const val MIN_DURATION_MIN = 5
private const val MAX_DURATION_MIN = 10080
private const val DURATION_STEP_MIN = 5
private const val MAX_QUICK_PICK_CHIPS = 12
private const val MAX_LABEL_CHARS = 300
private const val MAX_NOTE_CHARS = 2000

private val DATE_PILL_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())

private val PRIMARY_BODY_REGIONS =
    listOf(
        BodyRegion.Head,
        BodyRegion.Chest,
        BodyRegion.Abdomen,
        BodyRegion.UpperBack,
        BodyRegion.LowerBack,
        BodyRegion.Neck,
        BodyRegion.Shoulder,
        BodyRegion.WholeBody,
    )

/**
 * Full-height modal sheet for creating or editing a symptom log, matching the
 * approved Mealsy symptom prototype (`Cancel` | `Dec 25, 13:35 ▾`, concentric
 * severity emblem, dotted capsule slider, centered quick-pick chips, and
 * collapsible **More details** section).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LogSymptomSheet(
    editing: SymptomLog?,
    today: LocalDate,
    nowTime: LocalTime,
    suggestions: SymptomSuggestions?,
    saving: Boolean,
    saveError: SymptomSaveError?,
    onCreate: (NewSymptomLog) -> Unit,
    onUpdate: (symptomId: String, patch: SymptomUpdate) -> Unit,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
    prefill: CoachAction.SymptomProposed? = null,
    prefillKey: String? = null,
) {
    val colors = MealsyTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.canvas,
        contentColor = colors.ink,
        tonalElevation = 0.dp,
        dragHandle = null,
    ) {
        LogSymptomSheetContent(
            editing = editing,
            today = today,
            nowTime = nowTime,
            suggestions = suggestions,
            saving = saving,
            saveError = saveError,
            onCreate = onCreate,
            onUpdate = onUpdate,
            onClearError = onClearError,
            onCancel = onDismiss,
            prefill = prefill,
            prefillKey = prefillKey,
        )
    }
}

/** Pure sheet content extracted from [ModalBottomSheet] for deterministic previews and goldens. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LogSymptomSheetContent(
    editing: SymptomLog?,
    today: LocalDate,
    nowTime: LocalTime,
    suggestions: SymptomSuggestions?,
    saving: Boolean,
    saveError: SymptomSaveError?,
    onCreate: (NewSymptomLog) -> Unit,
    onUpdate: (symptomId: String, patch: SymptomUpdate) -> Unit,
    onClearError: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    prefill: CoachAction.SymptomProposed? = null,
    prefillKey: String? = null,
) {
    val colors = MealsyTheme.colors
    val haptics = rememberMealsyHaptics()

    val draft = if (editing == null) prefill else null
    val prefillRegion = remember(draft) { draft?.bodyRegion?.let(BodyRegion::fromWire) }
    val prefillSide = remember(draft) { draft?.bodySide?.let(BodySide::fromWire) ?: BodySide.Center }
    val key = editing?.symptomId ?: prefillKey ?: draft?.let { "proposal:${it.hashCode()}" } ?: "new"
    var label by remember(key) { mutableStateOf((editing?.label ?: draft?.label).orEmpty().take(MAX_LABEL_CHARS)) }
    var severity by remember(key) {
        mutableIntStateOf((editing?.severity ?: draft?.severity ?: DEFAULT_SHEET_SEVERITY).coerceIn(1, 10))
    }
    var severityTouched by remember(key) { mutableStateOf(draft?.severity != null) }
    var loggedOn by remember(key) { mutableStateOf(editing?.loggedOn ?: today) }
    var loggedAtTime by remember(key) { mutableStateOf(if (editing != null) editing.loggedAtTime else nowTime) }
    var whenMenuExpanded by remember(key) { mutableStateOf(false) }
    var showDatePicker by remember(key) { mutableStateOf(false) }
    var moreExpanded by remember(key) {
        mutableStateOf(
            (
                editing != null && (
                    editing.bodySites.isNotEmpty() ||
                        editing.durationMin != null ||
                        !editing.note.isNullOrBlank()
                )
            ) || (
                draft != null && (
                    prefillRegion != null ||
                        draft.durationMin != null ||
                        !draft.note.isNullOrBlank()
                )
            ),
        )
    }
    var selectedRegion by remember(key) { mutableStateOf(editing?.bodySites?.firstOrNull()?.region ?: prefillRegion) }
    var selectedSide by remember(key) {
        mutableStateOf(editing?.bodySites?.firstOrNull()?.side ?: if (prefillRegion != null) prefillSide else BodySide.Center)
    }
    var bodySitesTouched by remember(key) { mutableStateOf(false) }
    var durationMin by remember(key) {
        mutableStateOf(editing?.durationMin ?: draft?.durationMin?.coerceIn(MIN_DURATION_MIN, MAX_DURATION_MIN))
    }
    var note by remember(key) { mutableStateOf((editing?.note ?: draft?.note).orEmpty().take(MAX_NOTE_CHARS)) }
    var localBlankError by remember(key) { mutableStateOf(false) }

    val displayedBodyRegions =
        remember(editing, prefillRegion) {
            (PRIMARY_BODY_REGIONS + editing?.bodySites.orEmpty().map { it.region } + listOfNotNull(prefillRegion)).distinct()
        }
    val quickPickLabels =
        remember(suggestions) {
            if (suggestions == null) {
                emptyList()
            } else {
                buildList {
                    val seen = HashSet<String>()
                    suggestions.recent.forEach { if (seen.add(it.slug)) add(it.label) }
                    suggestions.catalog.values.flatten().forEach {
                        if (size < MAX_QUICK_PICK_CHIPS && seen.add(it.slug)) add(it.label)
                    }
                }
            }
        }
    val showUnrated = editing != null && editing.severity == null && !severityTouched
    val bands = suggestions?.severityBands.orEmpty()
    val bandLabel = if (showUnrated) null else formatSeverityBand(severityBandFor(severity, bands))
    val readoutColor = if (!showUnrated && severity >= SEVERE_THRESHOLD) colors.terracotta else colors.ink
    val whenPillText = formatDateTimePill(loggedOn, loggedAtTime, whenMenuExpanded)
    val whenPillCd =
        stringResource(R.string.log_symptom_when_cd, formatDateTimeLabel(loggedOn, loggedAtTime))
    val detailsExpandedLabel = stringResource(R.string.log_symptom_details_expanded)
    val detailsCollapsedLabel = stringResource(R.string.log_symptom_details_collapsed)

    if (showDatePicker) {
        SymptomDatePickerDialog(
            initialDate = loggedOn,
            maxDate = today,
            onConfirm = { picked ->
                loggedOn = picked
                showDatePicker = false
                whenMenuExpanded = false
            },
            onDismiss = { showDatePicker = false },
        )
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(colors.canvas)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        // Top bar: Cancel | Dec 25, 13:35 ▾
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.symptoms_cancel),
                style = MealsyType.button,
                color = colors.muted,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onCancel,
                        )
                        .padding(end = 12.dp, top = 12.dp, bottom = 12.dp),
            )
            Surface(
                shape = MealsyShapes.pill,
                color = colors.surface,
                border = BorderStroke(1.dp, colors.divider),
                modifier =
                    Modifier
                        .heightIn(min = 36.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = { whenMenuExpanded = !whenMenuExpanded },
                        )
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = whenPillCd
                            stateDescription = if (whenMenuExpanded) detailsExpandedLabel else detailsCollapsedLabel
                        },
            ) {
                Text(
                    text = whenPillText,
                    style = MealsyType.badge,
                    color = colors.ink,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        Column(
            modifier =
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AnimatedVisibility(visible = whenMenuExpanded) {
                Surface(
                    shape = MealsyShapes.card,
                    color = colors.surface,
                    border = BorderStroke(1.dp, colors.divider),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SheetChoiceChip(
                                text = stringResource(R.string.log_symptom_when_today),
                                selected = loggedOn == today,
                                onClick = {
                                    loggedOn = today
                                    whenMenuExpanded = false
                                },
                            )
                            SheetChoiceChip(
                                text = stringResource(R.string.log_symptom_when_yesterday),
                                selected = loggedOn == today.minusDays(1),
                                onClick = {
                                    loggedOn = today.minusDays(1)
                                    whenMenuExpanded = false
                                },
                            )
                            SheetChoiceChip(
                                text = stringResource(R.string.log_symptom_when_pick_date),
                                selected = loggedOn != today && loggedOn != today.minusDays(1),
                                onClick = { showDatePicker = true },
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SheetChoiceChip(
                                text = stringResource(R.string.log_symptom_time_now),
                                selected = loggedAtTime != null,
                                onClick = { loggedAtTime = nowTime },
                            )
                            SheetChoiceChip(
                                text = stringResource(R.string.log_symptom_time_clear),
                                selected = loggedAtTime == null,
                                onClick = { loggedAtTime = null },
                            )
                        }
                    }
                }
            }

            // Concentric severity emblem + centered title & band readout
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SeverityConcentricBadge(severity = if (showUnrated) null else severity)
                Text(
                    text = label.trim().ifEmpty { stringResource(R.string.log_symptom_default_title) },
                    style = MealsyType.section,
                    color = colors.muted,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text =
                        when {
                            showUnrated -> stringResource(R.string.log_symptom_unrated)
                            bandLabel != null -> bandLabel
                            else -> stringResource(R.string.log_symptom_severity_value, severity)
                        },
                    style = MealsyType.display,
                    color = readoutColor,
                    textAlign = TextAlign.Center,
                )
                if (!showUnrated && bandLabel != null) {
                    Text(
                        text = stringResource(R.string.log_symptom_severity_value, severity),
                        style = MealsyType.label,
                        color = colors.muted,
                    )
                }
            }

            // Slim dotted capsule slider + scale captions
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SeverityCapsuleSlider(
                    value = severity,
                    onValueChange = {
                        severity = it
                        severityTouched = true
                    },
                    enabled = !saving,
                    contentDescription = stringResource(R.string.log_symptom_severity_cd),
                    stateDescription =
                        if (showUnrated) {
                            stringResource(R.string.log_symptom_unrated)
                        } else {
                            stringResource(R.string.log_symptom_severity_state, severity)
                        },
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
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
            }

            // Centered quick-pick symptom pills + custom input
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (quickPickLabels.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        quickPickLabels.forEach { suggestion ->
                            val isSelected = label.equals(suggestion, ignoreCase = true)
                            SheetChoiceChip(
                                text = suggestion,
                                selected = isSelected,
                                onClick = {
                                    label = suggestion
                                    localBlankError = false
                                    onClearError()
                                },
                            )
                        }
                    }
                }
                PillInput(
                    value = label,
                    onValueChange = {
                        label = it.take(MAX_LABEL_CHARS)
                        localBlankError = false
                        onClearError()
                    },
                    placeholder = stringResource(R.string.log_symptom_custom_placeholder),
                    enabled = !saving,
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            imeAction = ImeAction.Done,
                        ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Collapsible More details (body site, duration, note)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(colors.divider),
                )
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = { moreExpanded = !moreExpanded },
                            )
                            .semantics {
                                stateDescription =
                                    if (moreExpanded) detailsExpandedLabel else detailsCollapsedLabel
                            },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.log_symptom_more_details),
                        style = MealsyType.label.copy(fontWeight = FontWeight.Medium),
                        color = colors.muted,
                    )
                    Text(
                        text = if (moreExpanded) "−" else "+",
                        style = MealsyType.section,
                        color = colors.muted,
                    )
                }

                AnimatedVisibility(visible = moreExpanded) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Eyebrow(text = stringResource(R.string.log_symptom_body_region))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            displayedBodyRegions.forEach { region ->
                                val active = selectedRegion == region
                                SheetChoiceChip(
                                    text = stringResource(bodyRegionLabelRes(region)),
                                    selected = active,
                                    onClick = {
                                        selectedRegion = if (active) null else region
                                        bodySitesTouched = true
                                    },
                                )
                            }
                        }

                        if (selectedRegion != null) {
                            Eyebrow(text = stringResource(R.string.log_symptom_body_side))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                BodySide.entries.forEach { side ->
                                    SheetChoiceChip(
                                        text = stringResource(bodySideLabelRes(side)),
                                        selected = selectedSide == side,
                                        onClick = {
                                            selectedSide = side
                                            bodySitesTouched = true
                                        },
                                    )
                                }
                            }
                        }

                        Surface(
                            shape = MealsyShapes.card,
                            color = colors.surface,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.log_symptom_duration),
                                    style = MealsyType.body,
                                    color = colors.muted,
                                )
                                val currentDuration = durationMin
                                if (currentDuration == null) {
                                    SheetChoiceChip(
                                        text = stringResource(R.string.log_symptom_duration_add),
                                        selected = false,
                                        onClick = { durationMin = DEFAULT_DURATION_MIN },
                                    )
                                } else {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val valuePattern = stringResource(R.string.log_symptom_duration_value)
                                        Stepper(
                                            value = currentDuration,
                                            onValueChange = { durationMin = it },
                                            step = DURATION_STEP_MIN,
                                            min = MIN_DURATION_MIN,
                                            max = MAX_DURATION_MIN,
                                            label = stringResource(R.string.log_symptom_duration_cd),
                                            valueLabel = { String.format(Locale.getDefault(), valuePattern, it) },
                                        )
                                        Text(
                                            text = stringResource(R.string.log_symptom_duration_clear),
                                            style = MealsyType.label,
                                            color = colors.muted,
                                            modifier =
                                                Modifier
                                                    .clickable(role = Role.Button) { durationMin = null }
                                                    .padding(4.dp),
                                        )
                                    }
                                }
                            }
                        }

                        PillInput(
                            value = note,
                            onValueChange = { note = it.take(MAX_NOTE_CHARS) },
                            placeholder = stringResource(R.string.log_symptom_note_placeholder),
                            enabled = !saving,
                            singleLine = false,
                            keyboardOptions =
                                KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Sentences,
                                    imeAction = ImeAction.Default,
                                ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (localBlankError || saveError != null) {
                val errorRes =
                    when {
                        localBlankError || saveError == SymptomSaveError.BlankLabel ->
                            R.string.log_symptom_error_label_blank
                        else -> R.string.log_symptom_error_save_failed
                    }
                Text(
                    text = stringResource(errorRes),
                    style = MealsyType.label,
                    color = colors.terracottaOutlineText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        val ctaText =
            when {
                saving -> stringResource(R.string.log_symptom_saving)
                editing != null -> stringResource(R.string.log_symptom_update)
                else -> stringResource(R.string.log_symptom_save)
            }
        MealsyButton(
            text = ctaText,
            enabled = !saving,
            style = MealsyButtonStyle.Primary,
            onClick = {
                val trimmedLabel = label.trim().take(MAX_LABEL_CHARS)
                if (trimmedLabel.isEmpty()) {
                    localBlankError = true
                    return@MealsyButton
                }
                haptics.confirm()
                val sites = selectedRegion?.let { listOf(BodySite(it, selectedSide)) }.orEmpty()
                val trimmedNote = note.trim().take(MAX_NOTE_CHARS).takeIf { it.isNotEmpty() }
                if (editing == null) {
                    onCreate(
                        NewSymptomLog(
                            label = trimmedLabel,
                            severity = severity,
                            loggedOn = loggedOn,
                            loggedAtTime = loggedAtTime,
                            durationMin = durationMin,
                            bodySites = sites,
                            note = trimmedNote,
                        ),
                    )
                } else {
                    onUpdate(
                        editing.symptomId,
                        buildSymptomUpdate(
                            original = editing,
                            label = trimmedLabel,
                            severity = severity,
                            severityTouched = severityTouched,
                            loggedOn = loggedOn,
                            loggedAtTime = loggedAtTime,
                            durationMin = durationMin,
                            bodySites = sites,
                            bodySitesTouched = bodySitesTouched,
                            note = trimmedNote,
                        ),
                    )
                }
            },
        )
    }
}

internal fun buildSymptomUpdate(
    original: SymptomLog,
    label: String,
    severity: Int,
    severityTouched: Boolean,
    loggedOn: LocalDate,
    loggedAtTime: LocalTime?,
    durationMin: Int?,
    bodySites: List<BodySite>,
    bodySitesTouched: Boolean,
    note: String?,
): SymptomUpdate =
    SymptomUpdate(
        label = if (label != original.label) PatchValue.Set(label) else PatchValue.Absent,
        severity =
            when {
                !severityTouched -> PatchValue.Absent
                severity != original.severity -> PatchValue.Set(severity)
                else -> PatchValue.Absent
            },
        loggedOn = if (loggedOn != original.loggedOn) PatchValue.Set(loggedOn) else PatchValue.Absent,
        loggedAtTime =
            when {
                loggedAtTime == original.loggedAtTime -> PatchValue.Absent
                loggedAtTime == null -> PatchValue.Clear
                else -> PatchValue.Set(loggedAtTime)
            },
        durationMin =
            when {
                durationMin == original.durationMin -> PatchValue.Absent
                durationMin == null -> PatchValue.Clear
                else -> PatchValue.Set(durationMin)
            },
        bodySites =
            when {
                !bodySitesTouched -> PatchValue.Absent
                bodySites == original.bodySites -> PatchValue.Absent
                bodySites.isEmpty() -> PatchValue.Clear
                else -> PatchValue.Set(bodySites)
            },
        note =
            when {
                note == original.note -> PatchValue.Absent
                note == null -> PatchValue.Clear
                else -> PatchValue.Set(note)
            },
    )

@Composable
private fun SheetChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val bg = if (selected) colors.ink else colors.surface
    val fg = if (selected) colors.canvas else colors.ink
    val border = if (selected) null else BorderStroke(1.dp, colors.divider)

    Surface(
        shape = MealsyShapes.pill,
        color = bg,
        border = border,
        modifier =
            Modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.RadioButton,
                    onClick = onClick,
                )
                .semantics {
                    role = Role.RadioButton
                    this.selected = selected
                    contentDescription = text
                },
    ) {
        Text(
            text = text,
            style = MealsyType.badge,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

private fun formatDateTimeLabel(
    date: LocalDate,
    time: LocalTime?,
): String {
    val datePart = date.format(DATE_PILL_FORMATTER)
    return if (time != null) "$datePart, ${time.format(TIME_FORMATTER)}" else datePart
}

private fun formatDateTimePill(
    date: LocalDate,
    time: LocalTime?,
    expanded: Boolean,
): String {
    val caret = if (expanded) "▴" else "▾"
    return "${formatDateTimeLabel(date, time)} $caret"
}

/** Maps a [BodyRegion] to its localized string resource. */
internal fun bodyRegionLabelRes(region: BodyRegion): Int =
    when (region) {
        BodyRegion.Head -> R.string.body_region_head
        BodyRegion.Face -> R.string.body_region_face
        BodyRegion.Neck -> R.string.body_region_neck
        BodyRegion.Shoulder -> R.string.body_region_shoulder
        BodyRegion.Arm -> R.string.body_region_arm
        BodyRegion.Hand -> R.string.body_region_hand
        BodyRegion.Chest -> R.string.body_region_chest
        BodyRegion.Abdomen -> R.string.body_region_abdomen
        BodyRegion.Pelvis -> R.string.body_region_pelvis
        BodyRegion.UpperBack -> R.string.body_region_upper_back
        BodyRegion.LowerBack -> R.string.body_region_lower_back
        BodyRegion.Hip -> R.string.body_region_hip
        BodyRegion.Leg -> R.string.body_region_leg
        BodyRegion.Knee -> R.string.body_region_knee
        BodyRegion.Foot -> R.string.body_region_foot
        BodyRegion.WholeBody -> R.string.body_region_whole_body
    }

/** Maps a [BodySide] to its localized string resource. */
internal fun bodySideLabelRes(side: BodySide): Int =
    when (side) {
        BodySide.Front -> R.string.body_side_front
        BodySide.Back -> R.string.body_side_back
        BodySide.Left -> R.string.body_side_left
        BodySide.Right -> R.string.body_side_right
        BodySide.Center -> R.string.body_side_center
    }
