package app.mealsy.android.ui.plan

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mealsy.android.R
import app.mealsy.android.design.components.CircleIconButton
import app.mealsy.android.design.components.Eyebrow
import app.mealsy.android.design.components.FilterChipPill
import app.mealsy.android.design.components.MealsyButton
import app.mealsy.android.design.components.MealsyButtonStyle
import app.mealsy.android.design.components.PastelIconCircle
import app.mealsy.android.design.components.PillInput
import app.mealsy.android.design.components.SegmentedControl
import app.mealsy.android.design.components.Stepper
import app.mealsy.android.design.components.TagTone
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.domain.Habit
import app.mealsy.domain.HabitCategory
import app.mealsy.domain.ScheduleKind
import java.time.LocalDate

private val QUICK_TIME_PRESETS = listOf("07:00", "12:00", "19:00", "22:00")

/** Resolves a [HabitCategory] to its stroked 24dp icon in [MealsyIcons]. */
internal fun habitCategoryIcon(category: HabitCategory): ImageVector =
    when (category) {
        HabitCategory.Hydration -> MealsyIcons.Droplet
        HabitCategory.Movement -> MealsyIcons.Walk
        HabitCategory.Nutrition -> MealsyIcons.Bowl
        HabitCategory.Mindfulness -> MealsyIcons.Wind
        HabitCategory.Sleep -> MealsyIcons.Moon
        HabitCategory.Hygiene -> MealsyIcons.Breakfast
        HabitCategory.Custom -> MealsyIcons.Plan
    }

/** Resolves a [HabitCategory] to its pastel [TagTone] for 32–36dp icon circles. */
internal fun habitCategoryTone(category: HabitCategory): TagTone =
    when (category) {
        HabitCategory.Hydration -> TagTone.Powder
        HabitCategory.Movement -> TagTone.Leaf
        HabitCategory.Nutrition -> TagTone.Butter
        HabitCategory.Mindfulness -> TagTone.Powder
        HabitCategory.Sleep -> TagTone.Pink
        HabitCategory.Hygiene -> TagTone.Butter
        HabitCategory.Custom -> TagTone.Leaf
    }

/** Resolves a [HabitCategory] to its localized label string resource. */
internal fun habitCategoryLabelRes(category: HabitCategory): Int =
    when (category) {
        HabitCategory.Hydration -> R.string.habit_editor_cat_hydration
        HabitCategory.Movement -> R.string.habit_editor_cat_movement
        HabitCategory.Nutrition -> R.string.habit_editor_cat_nutrition
        HabitCategory.Mindfulness -> R.string.habit_editor_cat_mindfulness
        HabitCategory.Sleep -> R.string.habit_editor_cat_sleep
        HabitCategory.Hygiene -> R.string.habit_editor_cat_hygiene
        HabitCategory.Custom -> R.string.habit_editor_cat_custom
    }

private fun scheduleKindLabelRes(kind: ScheduleKind): Int =
    when (kind) {
        ScheduleKind.Daily -> R.string.habit_editor_freq_daily
        ScheduleKind.Weekdays -> R.string.habit_editor_freq_weekdays
        ScheduleKind.EveryNDays -> R.string.habit_editor_freq_every_n_days
        ScheduleKind.CustomDays -> R.string.habit_editor_freq_custom_days
        ScheduleKind.WeeklyTarget -> R.string.habit_editor_freq_weekly_target
        ScheduleKind.Monthly -> R.string.habit_editor_freq_monthly
        ScheduleKind.Once -> R.string.habit_editor_freq_once
    }

private fun editorErrorLabelRes(error: HabitEditorError): Int =
    when (error) {
        HabitEditorError.TitleBlank -> R.string.habit_editor_error_title_blank
        HabitEditorError.DaysEmpty -> R.string.habit_editor_error_days_empty
        HabitEditorError.DateInvalid -> R.string.habit_editor_error_date_invalid
        HabitEditorError.TimeInvalid -> R.string.habit_editor_error_time_invalid
        HabitEditorError.SaveFailed -> R.string.habit_editor_error_save_failed
    }

/**
 * Modal bottom sheet for creating or editing a habit across all 7 recurrence
 * patterns (`daily`, `weekdays`, `every_n_days`, `custom_days`, `weekly_target`,
 * `monthly`, `once`).
 *
 * @param state Current form state owned by [PlanViewModel].
 * @param today Device's local date used for Today/Tomorrow quick buttons on one-off items.
 * @param onUpdate Applies an immutable state edit to [state].
 * @param onSave Validates and persists the habit.
 * @param onDismiss Closes the sheet without saving.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HabitEditorSheet(
    state: HabitEditorState,
    today: LocalDate,
    onUpdate: ((HabitEditorState) -> HabitEditorState) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MealsyTheme.colors.canvas,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        HabitEditorSheetContent(
            state = state,
            today = today,
            onUpdate = onUpdate,
            onSave = onSave,
            onDismiss = onDismiss,
        )
    }
}

/**
 * Decoupled body of [HabitEditorSheet] so previews and Roborazzi goldens can
 * render it deterministically outside a modal dialog window.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HabitEditorSheetContent(
    state: HabitEditorState,
    today: LocalDate,
    onUpdate: ((HabitEditorState) -> HabitEditorState) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MealsyTheme.colors
    val isEdit = state.mode is HabitEditorMode.Edit

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(colors.canvas)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text =
                    stringResource(
                        if (isEdit) R.string.habit_editor_edit_title else R.string.habit_editor_new_title,
                    ),
                style = MealsyType.section,
                color = colors.ink,
            )
            CircleIconButton(
                icon = MealsyIcons.Close,
                contentDescription = stringResource(R.string.habit_sheet_close),
                onClick = onDismiss,
                size = 32.dp,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Eyebrow(text = stringResource(R.string.habit_editor_name_label))
            PillInput(
                value = state.title,
                onValueChange = { value -> onUpdate { it.copy(title = value) } },
                placeholder = stringResource(R.string.habit_editor_name_placeholder),
                enabled = !state.saving,
                keyboardOptions =
                    KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Eyebrow(text = stringResource(R.string.habit_editor_category_label))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HabitCategory.entries.forEach { category ->
                    CategoryOptionPill(
                        category = category,
                        selected = state.category == category,
                        enabled = !state.saving,
                        onClick = { onUpdate { it.copy(category = category) } },
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Eyebrow(text = stringResource(R.string.habit_editor_frequency_label))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ScheduleKind.entries.forEach { kind ->
                    FilterChipPill(
                        text = stringResource(scheduleKindLabelRes(kind)),
                        selected = state.scheduleKind == kind,
                        onClick = {
                            if (!state.saving) {
                                onUpdate { it.copy(scheduleKind = kind) }
                            }
                        },
                    )
                }
            }

            FrequencyDetailCard(
                state = state,
                today = today,
                onUpdate = onUpdate,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Eyebrow(text = stringResource(R.string.habit_editor_time_label))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChipPill(
                    text = stringResource(R.string.habit_time_anytime),
                    selected = state.scheduledTime.isBlank(),
                    onClick = {
                        if (!state.saving) {
                            onUpdate { it.copy(scheduledTime = "") }
                        }
                    },
                )
                QUICK_TIME_PRESETS.forEach { preset ->
                    FilterChipPill(
                        text = preset,
                        selected = state.scheduledTime.trim() == preset,
                        onClick = {
                            if (!state.saving) {
                                onUpdate { it.copy(scheduledTime = preset) }
                            }
                        },
                    )
                }
            }
            PillInput(
                value = state.scheduledTime,
                onValueChange = { value -> onUpdate { it.copy(scheduledTime = value.take(5)) } },
                placeholder = stringResource(R.string.habit_time_placeholder),
                enabled = !state.saving,
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Done,
                    ),
            )
        }

        state.error?.let { error ->
            Text(
                text = stringResource(editorErrorLabelRes(error)),
                style = MealsyType.label,
                color = colors.terracottaOutlineText,
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        MealsyButton(
            text =
                stringResource(
                    when {
                        state.saving -> R.string.habit_editor_saving
                        isEdit -> R.string.habit_editor_save_edit
                        else -> R.string.habit_editor_save_create
                    },
                ),
            onClick = onSave,
            enabled = !state.saving,
            style = MealsyButtonStyle.Primary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun CategoryOptionPill(
    category: HabitCategory,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val label = stringResource(habitCategoryLabelRes(category))
    val border =
        if (selected) {
            BorderStroke(1.5.dp, colors.ink)
        } else {
            BorderStroke(1.dp, colors.divider)
        }
    val containerColor = if (selected) colors.surface else Color.Transparent

    Surface(
        modifier =
            Modifier
                .defaultMinSize(minHeight = 44.dp)
                .semantics {
                    role = Role.RadioButton
                    this.selected = selected
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    enabled = enabled,
                    onClick = onClick,
                ),
        shape = MealsyShapes.pill,
        color = containerColor,
        border = border,
    ) {
        Row(
            modifier = Modifier.padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PastelIconCircle(
                icon = habitCategoryIcon(category),
                tone = habitCategoryTone(category),
                size = 32.dp,
                contentDescription = null,
            )
            Text(
                text = label,
                style = MealsyType.badge,
                color = if (selected) colors.ink else colors.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FrequencyDetailCard(
    state: HabitEditorState,
    today: LocalDate,
    onUpdate: ((HabitEditorState) -> HabitEditorState) -> Unit,
) {
    val colors = MealsyTheme.colors
    val hasDetail =
        state.scheduleKind !in setOf(ScheduleKind.Daily, ScheduleKind.Weekdays)
    if (!hasDetail) return

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MealsyShapes.card,
        color = colors.surface,
        border = BorderStroke(1.dp, colors.divider),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (state.scheduleKind) {
                ScheduleKind.EveryNDays -> {
                    val label =
                        if (state.intervalDays == 2) {
                            stringResource(R.string.habit_editor_interval_every_other)
                        } else {
                            stringResource(R.string.habit_editor_interval_every_n, state.intervalDays)
                        }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(text = label, style = MealsyType.body, color = colors.ink)
                        Stepper(
                            value = state.intervalDays,
                            onValueChange = { v -> onUpdate { it.copy(intervalDays = v) } },
                            step = 1,
                            min = 2,
                            max = 30,
                            label = stringResource(R.string.habit_editor_interval_a11y),
                            valueLabel = { "${it}d" },
                        )
                    }
                }

                ScheduleKind.CustomDays -> {
                    val dayItems =
                        listOf(
                            1 to stringResource(R.string.habit_editor_weekday_mon),
                            2 to stringResource(R.string.habit_editor_weekday_tue),
                            3 to stringResource(R.string.habit_editor_weekday_wed),
                            4 to stringResource(R.string.habit_editor_weekday_thu),
                            5 to stringResource(R.string.habit_editor_weekday_fri),
                            6 to stringResource(R.string.habit_editor_weekday_sat),
                            7 to stringResource(R.string.habit_editor_weekday_sun),
                        )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        dayItems.forEach { (isoDay, label) ->
                            val isChosen = isoDay in state.daysOfWeek
                            Box(
                                modifier =
                                    Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(if (isChosen) colors.ink else Color.Transparent)
                                        .border(
                                            width = 1.dp,
                                            color = if (isChosen) colors.ink else colors.hairline,
                                            shape = CircleShape,
                                        )
                                        .semantics {
                                            role = Role.Checkbox
                                            selected = isChosen
                                        }
                                        .clickable(enabled = !state.saving) {
                                            onUpdate { current ->
                                                val next =
                                                    if (isoDay in current.daysOfWeek) {
                                                        current.daysOfWeek - isoDay
                                                    } else {
                                                        current.daysOfWeek + isoDay
                                                    }
                                                current.copy(daysOfWeek = next)
                                            }
                                        },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    style = MealsyType.badge,
                                    color = if (isChosen) colors.canvas else colors.ink,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                ScheduleKind.WeeklyTarget -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.habit_editor_weekly_target_value, state.weeklyTarget),
                            style = MealsyType.body,
                            color = colors.ink,
                        )
                        Stepper(
                            value = state.weeklyTarget,
                            onValueChange = { v -> onUpdate { it.copy(weeklyTarget = v) } },
                            step = 1,
                            min = 1,
                            max = 7,
                            label = stringResource(R.string.habit_editor_weekly_target_a11y),
                            valueLabel = { "$it×" },
                        )
                    }
                }

                ScheduleKind.Monthly -> {
                    val dayModeLabel = stringResource(R.string.habit_editor_monthly_mode_day)
                    val countModeLabel = stringResource(R.string.habit_editor_monthly_mode_count)
                    SegmentedControl(
                        options = listOf(MonthlyMode.DayOfMonth, MonthlyMode.TimesPerMonth),
                        selected = state.monthlyMode,
                        onSelect = { mode -> onUpdate { it.copy(monthlyMode = mode) } },
                        label = { if (it == MonthlyMode.DayOfMonth) dayModeLabel else countModeLabel },
                    )
                    if (state.monthlyMode == MonthlyMode.DayOfMonth) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.habit_editor_monthly_day_value, state.dayOfMonth),
                                style = MealsyType.body,
                                color = colors.ink,
                            )
                            Stepper(
                                value = state.dayOfMonth,
                                onValueChange = { v -> onUpdate { it.copy(dayOfMonth = v) } },
                                step = 1,
                                min = 1,
                                max = 31,
                                label = stringResource(R.string.habit_editor_monthly_day_a11y),
                                valueLabel = { it.toString() },
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.habit_editor_monthly_count_value, state.monthlyTarget),
                                style = MealsyType.body,
                                color = colors.ink,
                            )
                            Stepper(
                                value = state.monthlyTarget,
                                onValueChange = { v -> onUpdate { it.copy(monthlyTarget = v) } },
                                step = 1,
                                min = 1,
                                max = 31,
                                label = stringResource(R.string.habit_editor_monthly_count_a11y),
                                valueLabel = { "$it×" },
                            )
                        }
                    }
                }

                ScheduleKind.Once -> {
                    val todayIso = today.toString()
                    val tomorrowIso = today.plusDays(1).toString()
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChipPill(
                            text = stringResource(R.string.habit_editor_once_today),
                            selected = state.scheduledDate.trim() == todayIso,
                            onClick = { onUpdate { it.copy(scheduledDate = todayIso) } },
                        )
                        FilterChipPill(
                            text = stringResource(R.string.habit_editor_once_tomorrow),
                            selected = state.scheduledDate.trim() == tomorrowIso,
                            onClick = { onUpdate { it.copy(scheduledDate = tomorrowIso) } },
                        )
                    }
                    PillInput(
                        value = state.scheduledDate,
                        onValueChange = { value -> onUpdate { it.copy(scheduledDate = value.take(10)) } },
                        placeholder = stringResource(R.string.habit_editor_once_date_placeholder),
                        enabled = !state.saving,
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.Ascii,
                                imeAction = ImeAction.Done,
                            ),
                    )
                }

                ScheduleKind.Daily, ScheduleKind.Weekdays -> Unit
            }
        }
    }
}

/**
 * Compact modal bottom sheet opened from **Change time** in the Habit Action
 * Sheet, offering one-tap time presets, Anytime (clear), or custom `HH:MM`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun HabitTimePickerSheet(
    habit: Habit,
    onSave: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var timeInput by remember(habit.id, habit.scheduledTime) {
        mutableStateOf(habit.scheduledTimeHHmm().orEmpty())
    }
    var invalid by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.canvas,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(colors.canvas)
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp)
                    .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.habit_time_sheet_title),
                        style = MealsyType.section,
                        color = colors.ink,
                    )
                    Text(
                        text = habit.title,
                        style = MealsyType.label,
                        color = colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                CircleIconButton(
                    icon = MealsyIcons.Close,
                    contentDescription = stringResource(R.string.habit_sheet_close),
                    onClick = onDismiss,
                    size = 32.dp,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChipPill(
                    text = stringResource(R.string.habit_time_anytime),
                    selected = timeInput.isBlank(),
                    onClick = {
                        timeInput = ""
                        invalid = false
                    },
                )
                QUICK_TIME_PRESETS.forEach { preset ->
                    FilterChipPill(
                        text = preset,
                        selected = timeInput.trim() == preset,
                        onClick = {
                            timeInput = preset
                            invalid = false
                        },
                    )
                }
            }

            PillInput(
                value = timeInput,
                onValueChange = { value ->
                    timeInput = value.take(5)
                    invalid = false
                },
                placeholder = stringResource(R.string.habit_time_placeholder),
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Done,
                    ),
            )

            if (invalid) {
                Text(
                    text = stringResource(R.string.habit_time_invalid),
                    style = MealsyType.label,
                    color = colors.terracottaOutlineText,
                )
            }

            MealsyButton(
                text = stringResource(R.string.habit_time_save),
                onClick = {
                    val trimmed = timeInput.trim()
                    if (trimmed.isEmpty()) {
                        onSave(null)
                    } else if (isValidTimeHHmm(trimmed)) {
                        onSave(trimmed)
                    } else {
                        invalid = true
                    }
                },
                style = MealsyButtonStyle.Primary,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
