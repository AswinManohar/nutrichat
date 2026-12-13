package app.mealsy.android.design.mascot

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.mealsy.android.design.theme.LocalReducedMotion
import app.mealsy.android.design.theme.MealsyTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Behavioral animation pose for the front-facing vector [Olli] mascot.
 */
enum class OlliPose {
    /** Calm breathing bob, relaxed charcoal stick arms, and natural blinking. */
    Idle,

    /** Friendly waving right arm ("Hi!") for welcoming chat surfaces. */
    Wave,

    /** Cheerful bouncy front-facing walk with alternating legs and arm swing. */
    Walk,

    /** Curious slight tilt with one hand tucked thoughtfully under the chin. */
    Thinking,

    /** Joyful spring hop with happy squinting eyes and both arms cheering. */
    Celebrate,
}

private const val OLLI_VB_LEFT = -8f
private const val OLLI_VB_TOP = 42f
private const val OLLI_VB_WIDTH = 382f
private const val OLLI_VB_HEIGHT = 444f

private val OlliOrange = Color(0xFFFF7000)
private val OlliLeafOrange = Color(0xFFFF9847)
private val OlliHighlight = Color(0xFFFF9B3D)
private val OlliOutline = Color(0xFF343530)
private val OlliShadowLight = Color(0x1C1C1B17)
private val OlliShadowDark = Color(0x7312110E)

private fun parseSvgPath(pathData: String): Path = PathParser().parsePathString(pathData).toPath()

private object OlliPaths {
    val body: Path by lazy {
        parseSvgPath(
            "M183 158 C196 158 206 162 216 164 C264 172 302 212 306 268 " +
                "C310 318 286 364 246 386 C224 398 202 401 183 401 " +
                "C164 401 142 398 120 386 C80 364 56 318 60 268 " +
                "C64 212 102 172 150 164 C160 162 170 158 183 158 Z",
        )
    }
    val highlight: Path by lazy {
        parseSvgPath("M88 238 C76 263 73 289 79 315 C82 328 87 338 94 348")
    }
    val stem: Path by lazy {
        parseSvgPath("M183 162 C183 142 182 126 177 104")
    }
    val smallLeaf: Path by lazy {
        parseSvgPath("M181 138 C160 114 130 113 108 128 C126 146 157 151 181 138 Z")
    }
    val largeLeaf: Path by lazy {
        parseSvgPath("M183 134 C187 92 222 55 266 56 C265 92 228 124 183 134 Z")
    }
    val smile: Path by lazy {
        parseSvgPath("M169 292 C173 305 193 305 197 292")
    }
    val happyLeftEye: Path by lazy {
        parseSvgPath("M147 275 Q158 260 169 275")
    }
    val happyRightEye: Path by lazy {
        parseSvgPath("M197 275 Q208 260 219 275")
    }
}

/**
 * Olli, the Mealsy mascot, rendered as a smooth 60fps pure-vector Compose
 * [Canvas] animation facing straight forward with articulated charcoal stick
 * arms and legs, lagged crown-leaf sway, and natural eye blinks.
 *
 * Olli is allowed ONLY in five places per the design system: onboarding,
 * empty states, the chat header, the chat coach-bubble anchor, and the
 * status-pill "bite" point. Never use Olli on ordinary data screens.
 *
 * ### Determinism & reduced motion
 * When [LocalInspectionMode] is true (Compose `@Preview` / Roborazzi goldens),
 * [LocalReducedMotion] is true, or system animations are disabled, Olli renders
 * a clean static frame for [pose] with zero motion so screenshots stay
 * deterministic and accessibility preferences are respected.
 *
 * @param modifier Modifier applied to the rendered mascot.
 * @param size Target size; see [OlliSize] for the sanctioned sizes.
 * @param bob Legacy idle-bob flag; when `true` and [pose] is [OlliPose.Idle],
 *   drives the built-in breathing/bob motion. Set `false` to hold a calm pose.
 * @param pose Animation mood/pose (defaults to [OlliPose.Idle]; chat uses
 *   [OlliPose.Wave] for greetings and [OlliPose.Thinking] while awaiting replies).
 * @param contentDescription Optional accessibility description when Olli is the
 *   sole content of a meaningful element.
 */
@Composable
fun Olli(
    modifier: Modifier = Modifier,
    size: Dp = OlliSize.Header,
    bob: Boolean = true,
    pose: OlliPose = OlliPose.Idle,
    contentDescription: String? = null,
) {
    val inInspection = LocalInspectionMode.current
    val context = LocalContext.current
    val isDark = MealsyTheme.colors.isDark

    val animationsEnabled =
        remember {
            try {
                Settings.Global.getFloat(
                    context.contentResolver,
                    Settings.Global.ANIMATOR_DURATION_SCALE,
                ) != 0f
            } catch (_: Settings.SettingNotFoundException) {
                true
            }
        }

    val reducedMotion = LocalReducedMotion.current
    val shouldAnimate =
        !inInspection &&
            !reducedMotion &&
            animationsEnabled &&
            (bob || pose != OlliPose.Idle)

    var elapsedSeconds by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(shouldAnimate) {
        if (!shouldAnimate) {
            elapsedSeconds = 0f
            return@LaunchedEffect
        }
        var startNanos = -1L
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos < 0L) startNanos = frameNanos
                elapsedSeconds = (frameNanos - startNanos) / 1_000_000_000f
            }
        }
    }

    val leftLegPath = remember { Path() }
    val rightLegPath = remember { Path() }
    val leftArmPath = remember { Path() }
    val rightArmPath = remember { Path() }

    val semanticsModifier =
        if (contentDescription != null) {
            Modifier.semantics { this.contentDescription = contentDescription }
        } else {
            Modifier
        }

    Canvas(modifier = modifier.then(semanticsModifier).size(size)) {
        val scale = min(this.size.width / OLLI_VB_WIDTH, this.size.height / OLLI_VB_HEIGHT)
        val offsetX = (this.size.width - OLLI_VB_WIDTH * scale) / 2f - OLLI_VB_LEFT * scale
        val offsetY = (this.size.height - OLLI_VB_HEIGHT * scale) / 2f - OLLI_VB_TOP * scale

        val frame = computeOlliFrame(pose = pose, seconds = if (shouldAnimate) elapsedSeconds else 0f)

        withTransform({
            translate(left = offsetX, top = offsetY)
            scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
        }) {
            drawOlliFrame(
                frame = frame,
                shadowColor = if (isDark) OlliShadowDark else OlliShadowLight,
                leftLegPath = leftLegPath,
                rightLegPath = rightLegPath,
                leftArmPath = leftArmPath,
                rightArmPath = rightArmPath,
            )
        }
    }
}

private data class LimbCurve(
    val x0: Float,
    val y0: Float,
    val cx: Float,
    val cy: Float,
    val x1: Float,
    val y1: Float,
)

private data class OlliFrame(
    val bodyY: Float,
    val bodyRot: Float,
    val scaleX: Float,
    val scaleY: Float,
    val sproutRot: Float,
    val leafLRot: Float,
    val leafRRot: Float,
    val faceX: Float,
    val faceY: Float,
    val blinkScale: Float,
    val happyEyes: Boolean,
    val leftLeg: LimbCurve,
    val rightLeg: LimbCurve,
    val leftArm: LimbCurve,
    val rightArm: LimbCurve,
    val shadowRx: Float,
    val shadowAlpha: Float,
)

private fun computeOlliFrame(
    pose: OlliPose,
    seconds: Float,
): OlliFrame {
    val blinkCycle = seconds % 3.4f
    val blinkScale =
        if (blinkCycle > 3.22f && blinkCycle < 3.36f) {
            max(0.08f, abs(cos(((blinkCycle - 3.22f) / 0.14f) * PI.toFloat())))
        } else {
            1f
        }

    return when (pose) {
        OlliPose.Idle -> {
            val p = seconds * 2.1f
            val breath = sin(p)
            val bodyY = breath * -7f
            val hipShift = bodyY * 0.5f
            OlliFrame(
                bodyY = bodyY,
                bodyRot = sin(p * 0.5f) * 1.8f,
                scaleX = 1f + breath * 0.022f,
                scaleY = 1f - breath * 0.022f,
                sproutRot = sin(p - 0.5f) * 3.5f,
                leafLRot = sin(p - 0.8f) * 6f,
                leafRRot = cos(p - 0.6f) * 6f,
                faceX = 0f,
                faceY = 0f,
                blinkScale = blinkScale,
                happyEyes = false,
                leftLeg = LimbCurve(148f, 382f + hipShift, 139f, 418f, 136f, 452f),
                rightLeg = LimbCurve(218f, 382f + hipShift, 227f, 418f, 230f, 452f),
                leftArm = LimbCurve(70f, 290f, 48f, 316f, 36f + sin(p) * 3f, 338f + breath * 4f),
                rightArm = LimbCurve(296f, 290f, 318f, 316f, 330f - sin(p) * 3f, 338f + breath * 4f),
                shadowRx = 104f - (breath + 1f) * 3f,
                shadowAlpha = 1f,
            )
        }

        OlliPose.Wave -> {
            val p = seconds * 2.1f
            val breath = sin(p)
            val bodyY = breath * -7f
            val hipShift = bodyY * 0.5f
            val waveX = sin(seconds * 7.2f) * 16f
            val waveY = cos(seconds * 7.2f) * 8f
            OlliFrame(
                bodyY = bodyY,
                bodyRot = sin(p * 0.5f) * 1.8f,
                scaleX = 1f + breath * 0.022f,
                scaleY = 1f - breath * 0.022f,
                sproutRot = sin(p - 0.5f) * 3.5f,
                leafLRot = sin(p - 0.8f) * 6f,
                leafRRot = cos(p - 0.6f) * 6f,
                faceX = 0f,
                faceY = 0f,
                blinkScale = blinkScale,
                happyEyes = false,
                leftLeg = LimbCurve(148f, 382f + hipShift, 139f, 418f, 136f, 452f),
                rightLeg = LimbCurve(218f, 382f + hipShift, 227f, 418f, 230f, 452f),
                leftArm = LimbCurve(70f, 290f, 48f, 316f, 36f + sin(p) * 3f, 338f + breath * 4f),
                rightArm = LimbCurve(296f, 278f, 330f, 266f, 340f + waveX, 222f + waveY),
                shadowRx = 104f - (breath + 1f) * 3f,
                shadowAlpha = 1f,
            )
        }

        OlliPose.Walk -> {
            val p = seconds * 5.2f
            val bounce = abs(sin(p))
            val sway = sin(p)
            val bodyY = -bounce * 15f
            val hipShift = bodyY * 0.6f
            val leftLift = max(0f, sin(p))
            val rightLift = max(0f, -sin(p))
            OlliFrame(
                bodyY = bodyY,
                bodyRot = sway * 5.5f,
                scaleX = 1f + cos(p * 2f) * 0.024f,
                scaleY = 1f - cos(p * 2f) * 0.024f,
                sproutRot = sin(p - 0.5f) * 7f,
                leafLRot = sin(p * 2f - 0.8f) * 9f,
                leafRRot = -sin(p * 2f - 0.7f) * 9f,
                faceX = 0f,
                faceY = 0f,
                blinkScale = blinkScale,
                happyEyes = false,
                leftLeg =
                    LimbCurve(
                        148f,
                        380f + hipShift,
                        134f - leftLift * 6f,
                        414f - leftLift * 14f,
                        138f,
                        452f - leftLift * 28f,
                    ),
                rightLeg =
                    LimbCurve(
                        218f,
                        380f + hipShift,
                        232f + rightLift * 6f,
                        414f - rightLift * 14f,
                        228f,
                        452f - rightLift * 28f,
                    ),
                leftArm =
                    LimbCurve(
                        70f,
                        288f,
                        44f,
                        314f - rightLift * 14f,
                        32f - rightLift * 8f,
                        334f - rightLift * 36f,
                    ),
                rightArm =
                    LimbCurve(
                        296f,
                        288f,
                        322f,
                        314f - leftLift * 14f,
                        334f + leftLift * 8f,
                        334f - leftLift * 36f,
                    ),
                shadowRx = 102f - bounce * 10f,
                shadowAlpha = 1f - bounce * 0.16f,
            )
        }

        OlliPose.Thinking -> {
            val p = seconds * 1.8f
            val bodyY = sin(p) * -5f
            val hipShift = bodyY * 0.5f
            val tap = sin(seconds * 3.6f) * 3f
            OlliFrame(
                bodyY = bodyY,
                bodyRot = -5f + sin(p * 0.8f) * 2f,
                scaleX = 1f,
                scaleY = 1f,
                sproutRot = 6f + sin(p - 0.5f) * 5f,
                leafLRot = 10f + sin(p - 0.7f) * 5f,
                leafRRot = -8f + cos(p - 0.7f) * 6f,
                faceX = 6f + sin(p * 0.6f) * 4f,
                faceY = -10f,
                blinkScale = blinkScale,
                happyEyes = false,
                leftLeg = LimbCurve(148f, 382f + hipShift, 142f, 418f, 142f, 452f),
                rightLeg = LimbCurve(218f, 382f + hipShift, 224f, 418f, 224f, 452f),
                leftArm = LimbCurve(70f, 290f, 42f, 316f, 62f, 342f),
                rightArm = LimbCurve(296f, 292f, 276f, 352f, 204f + tap, 316f),
                shadowRx = 104f,
                shadowAlpha = 1f,
            )
        }

        OlliPose.Celebrate -> {
            val p = seconds * 4.4f
            val hop = max(0f, sin(p))
            val hopEase = hop.pow(0.75f)
            val bodyY = -hopEase * 44f
            val squash = if (hop < 0.15f) 0.07f * (1f - hop / 0.15f) else -hopEase * 0.04f
            val hipShift = bodyY * 0.85f
            val tuck = hopEase * 24f
            val cheer = sin(p * 2f) * 10f
            OlliFrame(
                bodyY = bodyY,
                bodyRot = sin(p * 0.5f) * 5f,
                scaleX = 1f + squash,
                scaleY = 1f - squash,
                sproutRot = sin(p * 2f) * 8f,
                leafLRot = -12f + sin(p * 2f) * 14f,
                leafRRot = 12f - sin(p * 2f) * 14f,
                faceX = 0f,
                faceY = 0f,
                blinkScale = 1f,
                happyEyes = true,
                leftLeg =
                    LimbCurve(
                        148f,
                        380f + hipShift,
                        128f - hopEase * 8f,
                        416f - tuck,
                        128f - hopEase * 10f,
                        452f - tuck,
                    ),
                rightLeg =
                    LimbCurve(
                        218f,
                        380f + hipShift,
                        238f + hopEase * 8f,
                        416f - tuck,
                        238f + hopEase * 10f,
                        452f - tuck,
                    ),
                leftArm = LimbCurve(70f, 280f, 40f, 250f, 26f + cheer, 202f - hopEase * 18f),
                rightArm = LimbCurve(296f, 280f, 326f, 250f, 340f - cheer, 202f - hopEase * 18f),
                shadowRx = 104f - hopEase * 30f,
                shadowAlpha = 1f - hopEase * 0.42f,
            )
        }
    }
}

private fun DrawScope.drawOlliFrame(
    frame: OlliFrame,
    shadowColor: Color,
    leftLegPath: Path,
    rightLegPath: Path,
    leftArmPath: Path,
    rightArmPath: Path,
) {
    val legStroke = Stroke(width = 8.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val armStroke = Stroke(width = 7.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val bodyStroke = Stroke(width = 7.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val highlightStroke = Stroke(width = 5f, cap = StrokeCap.Round)
    val faceStroke = Stroke(width = 6.5f, cap = StrokeCap.Round)

    // Ground shadow
    drawOval(
        color = shadowColor.copy(alpha = shadowColor.alpha * frame.shadowAlpha),
        topLeft = Offset(183f - frame.shadowRx, 445f),
        size = Size(frame.shadowRx * 2f, 34f),
    )

    // Articulated legs
    drawLimb(leftLegPath, frame.leftLeg, legStroke)
    drawLimb(rightLegPath, frame.rightLeg, legStroke)

    // Body + sprout + arms + face rig
    withTransform({
        translate(left = 0f, top = frame.bodyY)
        rotate(degrees = frame.bodyRot, pivot = Offset(183f, 290f))
        scale(scaleX = frame.scaleX, scaleY = frame.scaleY, pivot = Offset(183f, 290f))
    }) {
        // Arms & hands
        drawLimb(leftArmPath, frame.leftArm, armStroke)
        drawCircle(color = OlliOutline, radius = 6.2f, center = Offset(frame.leftArm.x1, frame.leftArm.y1))
        drawLimb(rightArmPath, frame.rightArm, armStroke)
        drawCircle(color = OlliOutline, radius = 6.2f, center = Offset(frame.rightArm.x1, frame.rightArm.y1))

        // Centered crown sprout
        withTransform({
            rotate(degrees = frame.sproutRot, pivot = Offset(183f, 162f))
        }) {
            drawPath(path = OlliPaths.stem, color = OlliOutline, style = bodyStroke)
            withTransform({
                rotate(degrees = frame.leafLRot, pivot = Offset(181f, 138f))
            }) {
                drawPath(path = OlliPaths.smallLeaf, color = OlliLeafOrange)
                drawPath(path = OlliPaths.smallLeaf, color = OlliOutline, style = bodyStroke)
            }
            withTransform({
                rotate(degrees = frame.leafRRot, pivot = Offset(183f, 134f))
            }) {
                drawPath(path = OlliPaths.largeLeaf, color = OlliLeafOrange)
                drawPath(path = OlliPaths.largeLeaf, color = OlliOutline, style = bodyStroke)
            }
        }

        // Orange body + warm cheek highlight
        drawPath(path = OlliPaths.body, color = OlliOrange)
        drawPath(path = OlliPaths.body, color = OlliOutline, style = bodyStroke)
        drawPath(path = OlliPaths.highlight, color = OlliHighlight.copy(alpha = 0.9f), style = highlightStroke)

        // Centered front-facing face
        withTransform({
            translate(left = frame.faceX, top = frame.faceY)
        }) {
            if (frame.happyEyes) {
                drawPath(path = OlliPaths.happyLeftEye, color = OlliOutline, style = faceStroke)
                drawPath(path = OlliPaths.happyRightEye, color = OlliOutline, style = faceStroke)
            } else {
                val ry = 7.2f * frame.blinkScale
                drawOval(
                    color = OlliOutline,
                    topLeft = Offset(158f - 6.5f, 272f - ry),
                    size = Size(13f, ry * 2f),
                )
                drawOval(
                    color = OlliOutline,
                    topLeft = Offset(208f - 6.5f, 272f - ry),
                    size = Size(13f, ry * 2f),
                )
            }
            drawPath(path = OlliPaths.smile, color = OlliOutline, style = faceStroke)
        }
    }
}

private fun DrawScope.drawLimb(
    path: Path,
    limb: LimbCurve,
    stroke: Stroke,
) {
    path.reset()
    path.moveTo(limb.x0, limb.y0)
    path.quadraticTo(limb.cx, limb.cy, limb.x1, limb.y1)
    drawPath(path = path, color = OlliOutline, style = stroke)
}

/**
 * The sanctioned sizes for [Olli], one per allowed placement.
 */
object OlliSize {
    /** Mini Olli anchored beside the bottom-left of a coach chat bubble run. */
    val Bubble: Dp = 30.dp

    /** Olli in the chat header, alongside the title. */
    val Header: Dp = 30.dp

    /** Olli at the "bite" point of the status pill / snack-bar. */
    val Bite: Dp = 38.dp

    /** Olli on the onboarding "done" / completion step and empty states. */
    val Done: Dp = 86.dp

    /** Olli on the onboarding welcome screen. */
    val Welcome: Dp = 115.dp
}

/**
 * Applies Olli's idle "bob" animation: translateY from 0dp to -8dp over
 * 3200ms with ease-in-out easing, reversing indefinitely.
 */
@Composable
fun Modifier.olliBob(enabled: Boolean = true): Modifier {
    if (!enabled) return this
    val transition = rememberInfiniteTransition(label = "olliBob")
    val translation by transition.animateFloat(
        initialValue = 0f,
        targetValue = -8f,
        animationSpec =
            infiniteRepeatable(
                animation =
                    tween(
                        durationMillis = 3200,
                        easing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f),
                    ),
                repeatMode = RepeatMode.Reverse,
            ),
        label = "olliBobY",
    )
    return this.graphicsLayer { translationY = translation.dp.toPx() }
}

@Preview(name = "Olli - light", showBackground = true)
@Preview(name = "Olli - dark", uiMode = 0x21, showBackground = true)
@Composable
private fun OlliPreview() {
    MealsyTheme {
        Surface(color = MealsyTheme.colors.canvas) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Olli(size = OlliSize.Header, pose = OlliPose.Wave)
                Olli(size = OlliSize.Bite, pose = OlliPose.Walk)
                Olli(size = OlliSize.Done, pose = OlliPose.Wave)
                Olli(size = OlliSize.Welcome, pose = OlliPose.Celebrate)
            }
        }
    }
}
