package app.mealsy.android.ui.symptoms

import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mealsy.android.R
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.mealsyColorScheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Date picker dialog for backdating a symptom log, disallowing future dates.
 *
 * Uses `tonalElevation = 0.dp` and explicitly wraps [mealsyColorScheme] so the
 * dialog window stays flat and themed consistently with [MealsyTheme].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SymptomDatePickerDialog(
    initialDate: LocalDate,
    maxDate: LocalDate,
    onConfirm: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    val mealsyColors = MealsyTheme.colors
    val maxMillis = maxDate.toUtcMillis()
    val datePickerState =
        rememberDatePickerState(
            initialSelectedDateMillis = initialDate.toUtcMillis(),
            selectableDates =
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= maxMillis

                    override fun isSelectableYear(year: Int): Boolean = year <= maxDate.year
                },
        )

    MaterialTheme(colorScheme = mealsyColorScheme(mealsyColors, mealsyColors.isDark)) {
        DatePickerDialog(
            onDismissRequest = onDismiss,
            shape = MealsyShapes.card,
            tonalElevation = 0.dp,
            confirmButton = {
                TextButton(
                    onClick = {
                        val millis = datePickerState.selectedDateMillis
                        if (millis != null) onConfirm(millis.toLocalDate()) else onDismiss()
                    },
                ) {
                    Text(stringResource(R.string.log_symptom_date_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.symptoms_cancel))
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

private fun LocalDate.toUtcMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.toLocalDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
