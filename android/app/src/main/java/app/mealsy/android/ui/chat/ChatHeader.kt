package app.mealsy.android.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mealsy.android.R
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.mascot.Olli
import app.mealsy.android.design.mascot.OlliPose
import app.mealsy.android.design.mascot.OlliSize
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType

private val ChatHeaderTitleStyle = MealsyType.section.copy(fontSize = 18.sp)

/**
 * Juno-inspired floating chat header: a centered capsule pill carrying Olli,
 * a live status dot (`olive` online — the screen's single olive element — or
 * `inactive` offline), and "Olli", paired with a circular close button on the
 * right and a matching spacer on the left so the pill stays centered.
 */
@Composable
internal fun ChatHeader(
    offline: Boolean = false,
    onBack: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val closeDesc = stringResource(R.string.chat_close_description)
    val statusDesc =
        stringResource(
            if (offline) R.string.chat_offline_status_description else R.string.chat_online_description,
        )

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(modifier = Modifier.size(44.dp))
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = MealsyShapes.pill,
                color = colors.surface,
                border = BorderStroke(1.dp, colors.hairline),
            ) {
                Row(
                    modifier =
                        Modifier
                            .heightIn(min = 44.dp)
                            .padding(start = 10.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.width(30.dp).heightIn(min = 34.dp)) {
                        Olli(
                            size = OlliSize.Header,
                            bob = false,
                            pose = OlliPose.Wave,
                            modifier = Modifier.align(Alignment.Center),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(11.dp)
                                    .clip(CircleShape)
                                    .background(colors.surface)
                                    .padding(2.dp)
                                    .clip(CircleShape)
                                    .background(if (offline) colors.inactive else colors.olive)
                                    .semantics { contentDescription = statusDesc },
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.chat_coach_title),
                        style = ChatHeaderTitleStyle,
                        color = colors.ink,
                    )
                }
            }
        }
        Surface(
            modifier =
                Modifier
                    .minimumInteractiveComponentSize()
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onBack)
                    .semantics {
                        contentDescription = closeDesc
                        role = Role.Button
                    },
            shape = CircleShape,
            color = colors.surface,
            border = BorderStroke(1.dp, colors.hairline),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MealsyIcons.Close,
                    contentDescription = null,
                    tint = colors.ink,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
