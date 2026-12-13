package app.mealsy.android.ui.chat

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mealsy.android.R
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.theme.LocalReducedMotion
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.mealsyTween
import app.mealsy.android.design.theme.motionDurationMs

/**
 * Live voice-recording state shown by [ChatInputBar].
 *
 * @property recording Whether a voice note is being recorded.
 * @property available Whether a speech recognizer exists on this device.
 * @property elapsedMs Time since recording started.
 * @property levels [WAVEFORM_BARS] mic levels in 0..1, newest last.
 */
data class VoiceUiState(
    val recording: Boolean = false,
    val available: Boolean = true,
    val elapsedMs: Long = 0L,
    val levels: List<Float> = emptyLevels(),
)

/**
 * Juno-inspired single-row floating pill composer styled with Mealsy tokens:
 * a `+` button on the left (opening a compact camera/library menu), an
 * expandable text field in the middle (`Message Olli…`), and a dark `ink`
 * **Talk** pill with a waveform glyph on the right that morphs into a circular
 * **Send** arrow button as soon as text or a photo is ready.
 *
 * A picked photo previews above the pill; while recording, the pill swaps `+`
 * for a terracotta discard icon and shows the pulsing dot, tabular timer, and
 * live waveform beside the finish-recording send arrow.
 */
@Composable
internal fun ChatInputBar(
    input: String,
    onInputChange: (String) -> Unit,
    enabled: Boolean,
    attachment: Bitmap?,
    voice: VoiceUiState,
    notice: String?,
    onAttachClick: () -> Unit,
    onCameraClick: () -> Unit,
    onRemoveAttachment: () -> Unit,
    onMicClick: () -> Unit,
    onDiscardRecording: () -> Unit,
    onFinishRecording: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    val mode = composerMode(input, attachment != null, voice.recording, voice.available)
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .alpha(if (enabled) 1f else DISABLED_ALPHA),
    ) {
        if (notice != null && !voice.recording) {
            Text(
                text = notice,
                style = MealsyType.label,
                color = MealsyTheme.colors.muted,
                modifier = Modifier.padding(start = 16.dp, bottom = 4.dp),
            )
        }
        if (attachment != null && !voice.recording) {
            AttachmentPreview(bitmap = attachment, enabled = enabled, onRemove = onRemoveAttachment)
            Spacer(modifier = Modifier.height(8.dp))
        }
        ComposerPill(
            input = input,
            onInputChange = onInputChange,
            enabled = enabled,
            voice = voice,
            mode = mode,
            focusRequester = focusRequester,
            onAttachClick = onAttachClick,
            onCameraClick = onCameraClick,
            onMicClick = onMicClick,
            onDiscardRecording = onDiscardRecording,
            onFinishRecording = onFinishRecording,
            onSend = onSend,
        )
    }
}

private const val DISABLED_ALPHA = 0.35f

/** Pill radius matching a 60dp single-line pill while staying clean on multiline growth. */
private val COMPOSER_PILL_RADIUS = 30.dp

/** Lines the text field grows to before it scrolls internally. */
private const val COMPOSER_MAX_LINES = 6

@Composable
private fun ComposerPill(
    input: String,
    onInputChange: (String) -> Unit,
    enabled: Boolean,
    voice: VoiceUiState,
    mode: ComposerMode,
    focusRequester: FocusRequester,
    onAttachClick: () -> Unit,
    onCameraClick: () -> Unit,
    onMicClick: () -> Unit,
    onDiscardRecording: () -> Unit,
    onFinishRecording: () -> Unit,
    onSend: () -> Unit,
) {
    val colors = MealsyTheme.colors
    var focused by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    val active = focused || input.isNotEmpty() || voice.recording
    val borderColor by animateColorAsState(
        targetValue = if (active) colors.ink else colors.hairline,
        animationSpec = mealsyTween(150),
        label = "composerPillBorder",
    )
    val shape = RoundedCornerShape(COMPOSER_PILL_RADIUS)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surface)
                .border(BorderStroke(1.dp, borderColor), shape)
                .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = if (input.isEmpty() && !voice.recording) Alignment.CenterVertically else Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (voice.recording) {
            DeleteButton(enabled = enabled, onClick = onDiscardRecording)
        } else {
            Box {
                AttachMenuButton(
                    enabled = enabled,
                    onClick = { menuExpanded = true },
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    shape = MealsyShapes.card,
                    containerColor = colors.surface,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    border = BorderStroke(1.dp, colors.hairline),
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.chat_camera_description),
                                style = MealsyType.body,
                                color = colors.ink,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = ChatBarIcons.Camera,
                                contentDescription = null,
                                tint = colors.ink,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onCameraClick()
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(R.string.chat_attach_from_library),
                                style = MealsyType.body,
                                color = colors.ink,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = ChatBarIcons.PhotoLibrary,
                                contentDescription = null,
                                tint = colors.ink,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onAttachClick()
                        },
                    )
                }
            }
        }

        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (voice.recording) {
                RecordingContent(voice)
            } else {
                BasicTextField(
                    value = input,
                    onValueChange = onInputChange,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                            .focusRequester(focusRequester)
                            .onFocusChanged { focused = it.isFocused },
                    enabled = enabled,
                    maxLines = COMPOSER_MAX_LINES,
                    textStyle =
                        MealsyType.button.copy(
                            fontSize = 16.sp,
                            lineHeight = 22.sp,
                            fontWeight = FontWeight.Normal,
                            color = colors.ink,
                        ),
                    cursorBrush = SolidColor(colors.ink),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend() }),
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (input.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.chat_input_placeholder),
                                    style =
                                        MealsyType.button.copy(
                                            fontSize = 16.sp,
                                            lineHeight = 22.sp,
                                            fontWeight = FontWeight.Normal,
                                        ),
                                    color = colors.inactive,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
            }
        }

        PrimaryAction(
            mode = mode,
            enabled = enabled,
            onMic = onMicClick,
            onSend = onSend,
            onFinish = onFinishRecording,
        )
    }
}

@Composable
private fun CircleButton(
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            modifier
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun AttachMenuButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MealsyTheme.colors
    CircleButton(
        description = stringResource(R.string.chat_attach_menu_description),
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.size(44.dp),
    ) {
        Icon(
            imageVector = MealsyIcons.Plus,
            contentDescription = null,
            tint = colors.ink,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun DeleteButton(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = MealsyTheme.colors
    CircleButton(
        description = stringResource(R.string.chat_discard_recording_description),
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.size(44.dp).border(1.dp, colors.terracotta, CircleShape),
    ) {
        Icon(
            imageVector = MealsyIcons.Trash,
            contentDescription = null,
            tint = colors.terracotta,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun PrimaryAction(
    mode: ComposerMode,
    enabled: Boolean,
    onMic: () -> Unit,
    onSend: () -> Unit,
    onFinish: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val isTalk = mode == ComposerMode.Mic || mode == ComposerMode.MicUnavailable
    val clickable = enabled && mode != ComposerMode.MicUnavailable
    val description =
        stringResource(
            when (mode) {
                ComposerMode.Mic -> R.string.chat_mic_description
                ComposerMode.MicUnavailable -> R.string.chat_mic_unavailable_description
                ComposerMode.Send -> R.string.chat_send_description
                ComposerMode.Recording -> R.string.chat_finish_recording_description
            },
        )
    val durationMs = motionDurationMs(150)

    AnimatedContent(
        targetState = isTalk,
        transitionSpec = {
            fadeIn(tween(durationMs)).togetherWith(fadeOut(tween(durationMs)))
        },
        label = "composer-primary-action",
    ) { showTalkPill ->
        if (showTalkPill) {
            Row(
                modifier =
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(MealsyShapes.pill)
                        .background(colors.ink)
                        .alpha(if (mode == ComposerMode.MicUnavailable) DISABLED_ALPHA else 1f)
                        .clickable(enabled = clickable, role = Role.Button, onClick = onMic)
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .clearAndSetSemantics {
                            contentDescription = description
                            role = Role.Button
                        },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = ChatBarIcons.TalkWave,
                    contentDescription = null,
                    tint = colors.canvas,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.chat_talk_label),
                    style = MealsyType.button.copy(fontSize = 16.sp),
                    color = colors.canvas,
                    maxLines = 1,
                )
            }
        } else {
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(colors.ink)
                        .clickable(enabled = clickable, role = Role.Button) {
                            when (mode) {
                                ComposerMode.Send -> onSend()
                                ComposerMode.Recording -> onFinish()
                                ComposerMode.Mic, ComposerMode.MicUnavailable -> Unit
                            }
                        }.semantics {
                            contentDescription = description
                            role = Role.Button
                        },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MealsyIcons.Send,
                    contentDescription = null,
                    tint = colors.canvas,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.RecordingContent(voice: VoiceUiState) {
    val colors = MealsyTheme.colors
    val timer = formatRecordingTime(voice.elapsedMs)
    val reduced = LocalReducedMotion.current
    val blink by
        rememberInfiniteTransition(label = "blink").animateFloat(
            initialValue = 1f,
            targetValue = if (reduced) 1f else 0.3f,
            animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
            label = "dotAlpha",
        )
    val description = stringResource(R.string.chat_recording_description, timer)
    Row(
        modifier = Modifier.weight(1f).clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).alpha(blink).background(colors.terracotta, CircleShape))
        Text(
            text = timer,
            style = MealsyType.button.copy(fontSize = 15.sp, fontWeight = FontWeight.Normal),
            color = colors.ink,
            modifier = Modifier.padding(start = 10.dp),
        )
        Spacer(Modifier.weight(1f))
        Waveform(levels = voice.levels, color = colors.ink, modifier = Modifier.padding(end = 8.dp))
    }
}

@Composable
private fun Waveform(
    levels: List<Float>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val barWidth = 2.5.dp
    val gap = 2.dp
    Canvas(
        modifier = modifier.size(width = barWidth * WAVEFORM_BARS + gap * (WAVEFORM_BARS - 1), height = 22.dp),
    ) {
        val w = barWidth.toPx()
        val g = gap.toPx()
        levels.takeLast(WAVEFORM_BARS).forEachIndexed { i, level ->
            val h = (4.dp.toPx() + level.coerceIn(0f, 1f) * 18.dp.toPx())
            drawRoundRect(
                color = color,
                topLeft = Offset(i * (w + g), (size.height - h) / 2f),
                size = Size(w, h),
                cornerRadius = CornerRadius(w / 2f),
            )
        }
    }
}

@Composable
private fun AttachmentPreview(
    bitmap: Bitmap,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    val colors = MealsyTheme.colors
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(colors.surface)
                .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.chat_attachment_thumbnail_description),
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)),
        )
        Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                text = stringResource(R.string.chat_attachment_title),
                style = MealsyType.body.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                color = colors.ink,
            )
            Text(
                text = stringResource(R.string.chat_attachment_subtitle),
                style = MealsyType.label,
                color = colors.muted,
            )
        }
        CircleButton(
            description = stringResource(R.string.chat_remove_photo_description),
            enabled = enabled,
            onClick = onRemove,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = MealsyIcons.Close,
                contentDescription = null,
                tint = colors.muted,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
