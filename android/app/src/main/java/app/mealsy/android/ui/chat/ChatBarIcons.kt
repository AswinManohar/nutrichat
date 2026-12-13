package app.mealsy.android.ui.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * Custom 24-grid line icons for [ChatInputBar]: the 4-bar waveform shown in
 * the Talk pill, plus the camera and photo-library icons shown in the `+`
 * attachment menu. Follows Mealsy's icon spec (1.8–2.0 stroke, round caps).
 */
internal object ChatBarIcons {
    private fun icon(
        name: String,
        strokeWidth: Float = 1.8f,
        vararg paths: String,
    ): ImageVector =
        ImageVector
            .Builder(name, 24.dp, 24.dp, 24f, 24f)
            .apply {
                paths.forEach { d ->
                    addPath(
                        pathData = PathParser().parsePathString(d).toNodes(),
                        stroke = SolidColor(Color.Black),
                        strokeLineWidth = strokeWidth,
                        strokeLineCap = StrokeCap.Round,
                        strokeLineJoin = StrokeJoin.Round,
                    )
                }
            }.build()

    /** Four-bar vertical audio waveform used inside the Talk pill button. */
    val TalkWave: ImageVector by lazy {
        icon(
            "TalkWave",
            strokeWidth = 2.0f,
            "M5 10 v4",
            "M9.5 6 v12",
            "M14.5 8 v8",
            "M19 10 v4",
        )
    }

    val Camera: ImageVector by lazy {
        icon(
            "Camera",
            strokeWidth = 1.8f,
            "M4 8 h3 l1.5 -2 h7 l1.5 2 h3 v11 H4 z",
            "M12 9.5 a3.5 3.5 0 1 0 0 7 a3.5 3.5 0 1 0 0 -7 z",
        )
    }

    val PhotoLibrary: ImageVector by lazy {
        icon(
            "PhotoLibrary",
            strokeWidth = 1.8f,
            "M4 6 a2 2 0 0 1 2 -2 h12 a2 2 0 0 1 2 2 v12 a2 2 0 0 1 -2 2 H6 a2 2 0 0 1 -2 -2 z",
            "M4 16 l4.5 -4.5 l3.5 3.5 l2.5 -2.5 l5.5 5.5",
            "M9 9 a1.2 1.2 0 1 0 0 0.01 z",
        )
    }
}
