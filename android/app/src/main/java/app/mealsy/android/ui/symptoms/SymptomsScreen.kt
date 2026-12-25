package app.mealsy.android.ui.symptoms

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mealsy.android.R
import app.mealsy.android.design.components.CircleIconButton
import app.mealsy.android.design.components.Eyebrow
import app.mealsy.android.design.components.InkToast
import app.mealsy.android.design.components.InsetDivider
import app.mealsy.android.design.components.ListContainer
import app.mealsy.android.design.components.MealsyButton
import app.mealsy.android.design.components.MealsyButtonStyle
import app.mealsy.android.design.components.SeverityBadgeCircle
import app.mealsy.android.design.components.TagChip
import app.mealsy.android.design.components.TagTone
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.mascot.Olli
import app.mealsy.android.design.mascot.OlliSize
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.mealsyScreenPadding
import app.mealsy.android.ui.common.ErrorKind
import app.mealsy.android.ui.common.ErrorState
import app.mealsy.android.ui.common.LoadingState
import app.mealsy.domain.SymptomLog
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val SWIPE_DELETE_THRESHOLD = 96.dp
private val ROW_LABEL_STYLE = MealsyType.body.copy(fontWeight = FontWeight.Medium)
private val ROW_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
private val ROW_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())

/**
 * Push screen for viewing, filtering, logging, rating, editing, and deleting
 * symptoms, implementing the approved Mealsy symptom prototype.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SymptomsScreen(
    onBack: () -> Unit,
    viewModel: SymptomsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showSheet by remember { mutableStateOf(false) }
    var editingLog by remember { mutableStateOf<SymptomLog?>(null) }
    var ratingLog by remember { mutableStateOf<SymptomLog?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var skippedInitialResume = false
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    if (!skippedInitialResume) {
                        skippedInitialResume = true
                    } else {
                        viewModel.refresh()
                    }
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.toast) {
        if (state.toast != null) {
            delay(2_400L)
            viewModel.consumeToast()
        }
    }

    LaunchedEffect(state.undoBanner) {
        val current = state.undoBanner ?: return@LaunchedEffect
        delay(symptomUndoWindowMs)
        if (state.undoBanner?.symptomId == current.symptomId) {
            viewModel.dismissUndoBanner()
        }
    }

    if (showSheet) {
        LogSymptomSheet(
            editing = editingLog,
            today = state.today,
            nowTime = state.nowTime,
            suggestions = state.suggestions,
            saving = state.saving,
            saveError = state.saveError,
            onCreate = { draft ->
                viewModel.createSymptom(draft) {
                    showSheet = false
                    editingLog = null
                }
            },
            onUpdate = { symptomId, patch ->
                viewModel.updateSymptom(symptomId, patch) {
                    showSheet = false
                    editingLog = null
                }
            },
            onClearError = viewModel::clearSaveError,
            onDismiss = {
                showSheet = false
                editingLog = null
                viewModel.clearSaveError()
            },
        )
    }

    ratingLog?.let { target ->
        RateSeverityDialog(
            symptomLabel = target.label,
            initialSeverity = target.severity,
            severityBands = state.suggestions?.severityBands.orEmpty(),
            saving = state.saving,
            errorText =
                if (state.saveError != null) {
                    stringResource(R.string.rate_symptom_error)
                } else {
                    null
                },
            onSave = { sev ->
                viewModel.rateSymptom(target.symptomId, sev) {
                    ratingLog = null
                }
            },
            onDismiss = {
                ratingLog = null
                viewModel.clearSaveError()
            },
        )
    }

    val openNewSheet = {
        viewModel.loadSuggestionsIfNeeded()
        viewModel.clearSaveError()
        editingLog = null
        showSheet = true
    }

    val openEditSheet: (SymptomLog) -> Unit = { log ->
        viewModel.loadSuggestionsIfNeeded()
        viewModel.clearSaveError()
        editingLog = log
        showSheet = true
    }

    val openRateDialog: (SymptomLog) -> Unit = { log ->
        viewModel.loadSuggestionsIfNeeded()
        viewModel.clearSaveError()
        ratingLog = log
    }

    Box(modifier = Modifier.fillMaxSize().background(MealsyTheme.colors.canvas)) {
        PullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = viewModel::refresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            SymptomsContent(
                state = state,
                onBack = onBack,
                onAddClick = openNewSheet,
                onSelectDate = viewModel::selectDate,
                onEditLog = openEditSheet,
                onRateLog = openRateDialog,
                onDeleteLog = viewModel::deleteWithUndo,
                onRetry = viewModel::retry,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Column(
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp, start = 20.dp, end = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.undoBanner?.let { banner ->
                SymptomUndoToast(
                    text = stringResource(R.string.symptoms_deleted_toast, banner.label),
                    undoLabel = stringResource(R.string.symptoms_undo),
                    onUndo = { viewModel.undoDelete(banner.symptomId) },
                )
            }
            state.toast?.let { toast ->
                val messageRes =
                    when (toast) {
                        SymptomToast.Saved -> R.string.symptoms_toast_saved
                        SymptomToast.Updated -> R.string.symptoms_toast_updated
                        SymptomToast.Rated -> R.string.symptoms_toast_rated
                        SymptomToast.DeleteFailed -> R.string.symptoms_toast_delete_failed
                        SymptomToast.ActionFailed -> R.string.symptoms_toast_action_failed
                    }
                InkToast(text = stringResource(messageRes), visible = true)
            }
        }
    }
}

/** Pure content composable for previews and Roborazzi golden screenshots. */
@Composable
internal fun SymptomsContent(
    state: SymptomsUiState,
    onBack: () -> Unit,
    onAddClick: () -> Unit,
    onSelectDate: (LocalDate) -> Unit,
    onEditLog: (SymptomLog) -> Unit,
    onRateLog: (SymptomLog) -> Unit,
    onDeleteLog: (SymptomLog) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MealsyTheme.colors
    Column(
        modifier =
            modifier
                .verticalScroll(rememberScrollState())
                .mealsyScreenPadding(showsBottomNav = false),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Header: back chevron + title + ink plus button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircleIconButton(
                    icon = MealsyIcons.ChevronLeft,
                    contentDescription = stringResource(R.string.symptoms_back),
                    onClick = onBack,
                )
                Text(
                    text = stringResource(R.string.symptoms_title),
                    style = MealsyType.section,
                    color = colors.ink,
                )
            }
            InkAddButton(
                contentDescription = stringResource(R.string.symptoms_add),
                onClick = onAddClick,
            )
        }

        when {
            state.loading -> {
                LoadingState(
                    message = stringResource(R.string.symptoms_loading),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                )
            }
            state.error != null -> {
                ErrorState(
                    message =
                        stringResource(
                            if (state.error == ErrorKind.Offline) R.string.error_offline else R.string.symptoms_error,
                        ),
                    onRetry = onRetry,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                )
            }
            state.visibleLogs.isEmpty() -> {
                SymptomsHeroCard(
                    todayCount = 0,
                    unratedCount = 0,
                    averageSeverity = null,
                    averageBand = null,
                    onQuickLog = onAddClick,
                )
                SymptomWeekStrip(
                    days = state.weekDays,
                    selectedDate = state.selectedDate,
                    onSelectDate = onSelectDate,
                )
                SymptomsEmptyState(onLogSymptom = onAddClick)
            }
            else -> {
                SymptomsHeroCard(
                    todayCount = state.todayLogs.size,
                    unratedCount = state.todayUnratedCount,
                    averageSeverity = state.todayAverageSeverity,
                    averageBand = state.todayAverageBand,
                    onQuickLog = onAddClick,
                )
                SymptomWeekStrip(
                    days = state.weekDays,
                    selectedDate = state.selectedDate,
                    onSelectDate = onSelectDate,
                )

                val selectedDate = state.selectedDate
                if (selectedDate != null) {
                    val heading =
                        if (selectedDate == state.today) {
                            stringResource(R.string.symptoms_section_today)
                        } else {
                            selectedDate.format(ROW_DATE_FORMATTER)
                        }
                    SymptomGroupSection(
                        eyebrow = heading,
                        rows = state.selectedDayLogs,
                        emptyText = stringResource(R.string.symptoms_day_empty),
                        today = state.today,
                        onEdit = onEditLog,
                        onRate = onRateLog,
                        onDelete = onDeleteLog,
                    )
                } else {
                    SymptomGroupSection(
                        eyebrow = stringResource(R.string.symptoms_section_today),
                        rows = state.todayLogs,
                        emptyText = stringResource(R.string.symptoms_today_empty),
                        today = state.today,
                        onEdit = onEditLog,
                        onRate = onRateLog,
                        onDelete = onDeleteLog,
                    )
                    if (state.recentLogs.isNotEmpty()) {
                        SymptomGroupSection(
                            eyebrow = stringResource(R.string.symptoms_section_recent),
                            rows = state.recentLogs,
                            emptyText = stringResource(R.string.symptoms_day_empty),
                            today = state.today,
                            onEdit = onEditLog,
                            onRate = onRateLog,
                            onDelete = onDeleteLog,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InkAddButton(
    contentDescription: String,
    onClick: () -> Unit,
) {
    val colors = MealsyTheme.colors
    Surface(
        shape = CircleShape,
        color = colors.ink,
        modifier =
            Modifier
                .minimumInteractiveComponentSize()
                .size(38.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics { this.contentDescription = contentDescription },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = MealsyIcons.Plus,
                contentDescription = null,
                tint = colors.canvas,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * Single olive hero card when today has logged entries; calm `surface` card
 * when today is empty so zero olive appears when there is no status.
 */
@Composable
private fun SymptomsHeroCard(
    todayCount: Int,
    unratedCount: Int,
    averageSeverity: Double?,
    averageBand: String?,
    onQuickLog: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val hasTodayStatus = todayCount > 0
    val cardColor = if (hasTodayStatus) colors.olive else colors.surface
    val titleColor = if (hasTodayStatus) colors.oliveText else colors.ink
    val subColor = if (hasTodayStatus) colors.oliveText.copy(alpha = 0.85f) else colors.muted
    val pillColor = if (hasTodayStatus) colors.oliveText.copy(alpha = 0.14f) else colors.ink
    val pillTextColor = if (hasTodayStatus) colors.oliveText else colors.canvas
    val border = if (hasTodayStatus) null else BorderStroke(1.dp, colors.divider)

    val subtitle =
        when {
            unratedCount > 0 ->
                pluralStringResource(R.plurals.symptoms_hero_unrated_nudge, unratedCount, unratedCount)
            averageSeverity != null -> {
                val formatted = String.format(Locale.getDefault(), "%.1f", averageSeverity)
                if (averageBand != null) {
                    stringResource(R.string.symptoms_hero_avg_with_band, formatted, averageBand)
                } else {
                    stringResource(R.string.symptoms_hero_avg_only, formatted)
                }
            }
            else -> stringResource(R.string.symptoms_hero_empty_sub)
        }

    Surface(
        shape = MealsyShapes.card,
        color = cardColor,
        border = border,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.symptoms_hero_eyebrow),
                    style = MealsyType.eyebrow,
                    color = subColor,
                )
                Text(
                    text = pluralStringResource(R.plurals.symptoms_hero_count, todayCount, todayCount),
                    style = MealsyType.bigNumber,
                    color = titleColor,
                )
                Text(
                    text = subtitle,
                    style = MealsyType.label,
                    color = subColor,
                )
            }
            Surface(
                shape = MealsyShapes.pill,
                color = pillColor,
                modifier =
                    Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                            onClick = onQuickLog,
                        ),
            ) {
                Text(
                    text = stringResource(R.string.symptoms_hero_quick_log),
                    style = MealsyType.badge,
                    color = pillTextColor,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** Compact 7-day strip echoing `PlanWeekStrip` with quiet entry indicator dots. */
@Composable
private fun SymptomWeekStrip(
    days: List<SymptomWeekDay>,
    selectedDate: LocalDate?,
    onSelectDate: (LocalDate) -> Unit,
) {
    val colors = MealsyTheme.colors
    val plainPattern = stringResource(R.string.symptoms_week_day_description)
    val countPattern = stringResource(R.string.symptoms_week_day_with_count_description)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        days.forEach { day ->
            val isSelected = selectedDate == day.date || (selectedDate == null && day.isToday)
            val bg = if (isSelected) colors.ink else colors.surface
            val fg = if (isSelected) colors.canvas else colors.ink
            val dotColor =
                when {
                    day.count == 0 -> Color.Transparent
                    isSelected -> colors.canvas
                    else -> colors.muted
                }
            val desc =
                if (day.count > 0) {
                    String.format(Locale.getDefault(), countPattern, day.shortInitial, day.dayNumber, day.count)
                } else {
                    String.format(Locale.getDefault(), plainPattern, day.shortInitial, day.dayNumber)
                }

            Surface(
                shape = MealsyShapes.card,
                color = bg,
                modifier =
                    Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 56.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelectDate(day.date) },
                        )
                        .semantics(mergeDescendants = true) {
                            role = Role.Tab
                            selected = isSelected
                            contentDescription = desc
                        },
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = day.shortInitial,
                        style = MealsyType.tinyTag,
                        color = fg.copy(alpha = 0.72f),
                    )
                    Text(
                        text = day.dayNumber.toString(),
                        style = MealsyType.badge,
                        color = fg,
                    )
                    Box(
                        modifier =
                            Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                    )
                }
            }
        }
    }
}

@Composable
private fun SymptomGroupSection(
    eyebrow: String,
    rows: List<SymptomLog>,
    emptyText: String,
    today: LocalDate,
    onEdit: (SymptomLog) -> Unit,
    onRate: (SymptomLog) -> Unit,
    onDelete: (SymptomLog) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Eyebrow(text = eyebrow)
        ListContainer {
            if (rows.isEmpty()) {
                Text(
                    text = emptyText,
                    style = MealsyType.label,
                    color = MealsyTheme.colors.muted,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                rows.forEachIndexed { index, row ->
                    SwipeableSymptomRow(
                        log = row,
                        today = today,
                        onEdit = { onEdit(row) },
                        onRate = { onRate(row) },
                        onDelete = { onDelete(row) },
                    )
                    if (index != rows.lastIndex) InsetDivider()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableSymptomRow(
    log: SymptomLog,
    today: LocalDate,
    onEdit: () -> Unit,
    onRate: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val density = LocalDensity.current
    val thresholdPx = with(density) { SWIPE_DELETE_THRESHOLD.toPx() }
    val dismissState = rememberSwipeToDismissBoxState(positionalThreshold = { thresholdPx })

    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
            onDelete()
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
        }
    }

    val deleteLabel = stringResource(R.string.symptoms_delete_action)
    val openLabel = stringResource(R.string.symptoms_row_open_edit, log.label)
    val severityCd =
        if (log.severity != null) {
            stringResource(R.string.symptoms_row_severity_cd, log.severity!!)
        } else {
            stringResource(R.string.symptoms_row_unrated_cd)
        }
    val metaParts =
        buildList {
            if (log.loggedOn != today) add(log.loggedOn.format(ROW_DATE_FORMATTER))
            log.loggedAtTime?.let { add(it.format(ROW_TIME_FORMATTER)) }
            log.durationMin?.let { add(stringResource(R.string.symptoms_duration_short, it)) }
            log.bodySites.firstOrNull()?.let { site ->
                add(stringResource(bodyRegionLabelRes(site.region)))
            }
        }
    val metaText = metaParts.joinToString(" · ")
    val bandText = formatSeverityBand(log.severityBand)

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(colors.terracotta)
                        .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                val trashRevealed =
                    dismissState.targetValue == SwipeToDismissBoxValue.EndToStart ||
                        dismissState.currentValue == SwipeToDismissBoxValue.EndToStart
                Icon(
                    imageVector = MealsyIcons.Trash,
                    contentDescription = if (trashRevealed) deleteLabel else null,
                    tint = colors.terracottaText,
                )
            }
        },
    ) {
        val interactionSource = remember { MutableInteractionSource() }
        val pressed by interactionSource.collectIsPressedAsState()
        val background = if (pressed) colors.surfacePressed else colors.surface

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(background)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClickLabel = openLabel,
                        role = Role.Button,
                        onClick = onEdit,
                    )
                    .semantics {
                        customActions =
                            listOf(
                                CustomAccessibilityAction(deleteLabel) {
                                    onDelete()
                                    true
                                },
                            )
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SeverityBadgeCircle(
                severity = log.severity,
                size = 36.dp,
                contentDescription = severityCd,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = log.label,
                        style = ROW_LABEL_STYLE,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (log.isFromCoach) {
                        TagChip(
                            text = stringResource(R.string.symptoms_olli_tag),
                            tone = TagTone.Powder,
                        )
                    }
                }
                if (metaText.isNotEmpty()) {
                    Text(
                        text = metaText,
                        style = MealsyType.label,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (log.severity == null) {
                Surface(
                    shape = MealsyShapes.pill,
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, colors.hairline),
                    modifier =
                        Modifier
                            .minimumInteractiveComponentSize()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                role = Role.Button,
                                onClick = onRate,
                            ),
                ) {
                    Text(
                        text = stringResource(R.string.symptoms_rate_cta),
                        style = MealsyType.badge,
                        color = colors.ink,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            } else if (bandText != null) {
                Text(
                    text = bandText,
                    style = MealsyType.label,
                    color = colors.muted,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun SymptomsEmptyState(onLogSymptom: () -> Unit) {
    val colors = MealsyTheme.colors
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Olli(size = OlliSize.Done)
        Text(
            text = stringResource(R.string.symptoms_empty_title),
            style = MealsyType.section,
            color = colors.ink,
        )
        Text(
            text = stringResource(R.string.symptoms_empty_body),
            style = MealsyType.body,
            color = colors.muted,
        )
        Spacer(modifier = Modifier.height(4.dp))
        MealsyButton(
            text = stringResource(R.string.symptoms_empty_cta),
            onClick = onLogSymptom,
            style = MealsyButtonStyle.Primary,
        )
    }
}

@Composable
private fun SymptomUndoToast(
    text: String,
    undoLabel: String,
    onUndo: () -> Unit,
) {
    val colors = MealsyTheme.colors
    Surface(
        shape = MealsyShapes.pill,
        color = colors.ink,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = text,
                style = MealsyType.badge,
                color = colors.canvas,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = undoLabel,
                style = MealsyType.badge.copy(textDecoration = TextDecoration.Underline, fontWeight = FontWeight.SemiBold),
                color = colors.canvas,
                modifier =
                    Modifier
                        .clickable(role = Role.Button, onClick = onUndo)
                        .padding(start = 12.dp),
            )
        }
    }
}
