package app.mealsy.android.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.mealsy.android.R
import app.mealsy.android.design.components.ChatBubbleTextStyle
import app.mealsy.android.design.mascot.Olli
import app.mealsy.android.design.mascot.OlliPose
import app.mealsy.android.design.mascot.OlliSize
import app.mealsy.android.design.theme.MealsyTheme

/**
 * The empty-transcript state: mascot and a simple open-ended greeting, with no
 * example chips since Mealsy handles meals, symptoms, and broader coaching.
 *
 * `internal` (rather than `private`) so [ChatScreenGoldenTest] can capture it
 * directly without a ViewModel.
 */
@Composable
internal fun EmptyState(modifier: Modifier = Modifier) {
    val colors = MealsyTheme.colors
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Olli(size = OlliSize.Done, bob = false, pose = OlliPose.Wave)
        Text(
            text = stringResource(R.string.chat_empty_prompt),
            style = ChatBubbleTextStyle,
            color = colors.ink,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}
