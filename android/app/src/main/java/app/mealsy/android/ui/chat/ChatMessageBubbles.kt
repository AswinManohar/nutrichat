package app.mealsy.android.ui.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mealsy.android.R
import app.mealsy.android.design.components.CHAT_BUBBLE_TAIL_WIDTH
import app.mealsy.android.design.components.ChatBubble
import app.mealsy.android.design.components.ChatBubbleAuthor
import app.mealsy.android.design.components.ChatBubbleTextStyle
import app.mealsy.android.design.components.MarkdownText
import app.mealsy.android.design.components.TagChip
import app.mealsy.android.design.components.TagTone
import app.mealsy.android.design.components.TypingIndicator
import app.mealsy.android.design.mascot.Olli
import app.mealsy.android.design.mascot.OlliPose
import app.mealsy.android.design.mascot.OlliSize
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.mealsyTween
import app.mealsy.android.design.theme.motionDurationMs
import app.mealsy.domain.CardItem
import app.mealsy.domain.PastelTone
import app.mealsy.domain.SeverityBand
import kotlinx.coroutines.delay

/** Width reserved on the left of coach bubbles for the mini Olli avatar anchor. */
private val COACH_AVATAR_GUTTER = 34.dp
private val TimestampTextStyle = MealsyType.label.copy(fontSize = 11.sp)
private val FeedbackGlyphTextStyle = MealsyType.label.copy(fontSize = 14.sp)
private val CollapsedCardStrikethroughStyle = MealsyType.body.copy(textDecoration = TextDecoration.LineThrough)
private val CollapsedCardPlainStyle = MealsyType.body.copy(textDecoration = TextDecoration.None)

/**
 * The coach typing row: mini Olli anchored at bottom-left beside the tailed
 * [TypingIndicator] bubble.
 */
@Composable
internal fun TypingRow(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom,
    ) {
        Box(
            modifier = Modifier.width(COACH_AVATAR_GUTTER),
            contentAlignment = Alignment.BottomStart,
        ) {
            Olli(
                size = OlliSize.Bubble,
                bob = false,
                pose = OlliPose.Thinking,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
        TypingIndicator()
    }
}

/**
 * Renders one transcript entry. `internal` (rather than `private`) so
 * [ChatScreenGoldenTest] can capture individual message states directly,
 * without a ViewModel or network.
 */
@Composable
internal fun ChatMessageRow(
    msg: ChatMsg,
    timestamp: String?,
    sending: Boolean,
    savingMeal: Boolean,
    onEditQty: (Int, Double) -> Unit,
    onRemoveItem: (Int) -> Unit,
    onSetMealType: (String) -> Unit,
    onSetPortion: (Double) -> Unit,
    onSwapCandidate: (Int, String) -> Unit,
    onSwapItem: (Int, CardItem, String, String?) -> Unit,
    onDescribeItemDifferently: (Int, String) -> Unit,
    onDecompose: () -> Unit,
    onCombine: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onSaveAsMyMeal: (String) -> Unit,
    onFeedback: (String, Int) -> Unit,
    modifier: Modifier = Modifier,
    onOpenPlan: () -> Unit = {},
    onUndoRoutineCard: (String) -> Unit = {},
    onOpenSymptoms: () -> Unit = {},
    symptomSeverityBands: List<SeverityBand> = emptyList(),
    onLoadSymptomBands: () -> Unit = {},
    onRateSymptomCard: (String, Int, () -> Unit) -> Unit = { _, _, _ -> },
    onUndoSymptomCard: (String) -> Unit = {},
    onOpenSymptomProposal: (ChatMsg.SymptomProposalCard) -> Unit = {},
    onDismissSymptomProposal: (String) -> Unit = {},
    onUndoSymptomProposal: (String) -> Unit = {},
    isFirstInRun: Boolean = true,
    isLastInRun: Boolean = true,
    showTimestamp: Boolean = false,
    onToggleTimestamp: () -> Unit = {},
) {
    val colors = MealsyTheme.colors
    Box(modifier = modifier) {
        when (msg) {
            is ChatMsg.User ->
                Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                    ChatBubble(
                        text = msg.text,
                        author = ChatBubbleAuthor.User,
                        showTail = isLastInRun,
                        isFirstInRun = isFirstInRun,
                        maxWidthFraction = 0.78f,
                        onClick = onToggleTimestamp,
                    )
                    RevealableTimestamp(
                        timestamp = timestamp,
                        visible = showTimestamp,
                        modifier = Modifier.padding(end = CHAT_BUBBLE_TAIL_WIDTH + 4.dp),
                    )
                }

            is ChatMsg.Photo -> {
                val imageBitmap = remember(msg.bitmap) { msg.bitmap.asImageBitmap() }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(end = CHAT_BUBBLE_TAIL_WIDTH),
                    horizontalAlignment = Alignment.End,
                ) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = stringResource(R.string.chat_photo_description),
                        contentScale = ContentScale.Crop,
                        modifier =
                            Modifier
                                .widthIn(max = 220.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable(onClick = onToggleTimestamp),
                    )
                    RevealableTimestamp(
                        timestamp = timestamp,
                        visible = showTimestamp,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                }
            }

            is ChatMsg.Coach ->
                CoachBubbleGroup(
                    text = msg.text,
                    tags = msg.tags,
                    timestamp = timestamp,
                    showTimestamp = showTimestamp,
                    isFirstInRun = isFirstInRun,
                    isLastInRun = isLastInRun,
                    onToggleTimestamp = onToggleTimestamp,
                    feedbackRow =
                        if (msg.responseId != null) {
                            {
                                Row(
                                    modifier =
                                        Modifier.padding(
                                            start = COACH_AVATAR_GUTTER + CHAT_BUBBLE_TAIL_WIDTH + 4.dp,
                                            top = 2.dp,
                                        ),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    FeedbackGlyph(
                                        glyph = "↑",
                                        selected = msg.feedback == 1,
                                        contentDescription = stringResource(R.string.chat_thumb_up_description),
                                        onClick = { onFeedback(msg.id, 1) },
                                    )
                                    FeedbackGlyph(
                                        glyph = "↓",
                                        selected = msg.feedback == -1,
                                        contentDescription = stringResource(R.string.chat_thumb_down_description),
                                        onClick = { onFeedback(msg.id, -1) },
                                    )
                                }
                            }
                        } else {
                            null
                        },
                )

            is ChatMsg.UpgradeNotice ->
                Surface(
                    color = colors.surface,
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Text(
                        text = msg.text,
                        style = MealsyType.body,
                        color = colors.ink,
                        modifier = Modifier.padding(16.dp),
                    )
                }

            is ChatMsg.Card -> {
                val cardMotionMs = motionDurationMs(220)
                val confirmCallbacks =
                    remember(
                        onSetMealType,
                        onSetPortion,
                        onEditQty,
                        onRemoveItem,
                        onSwapCandidate,
                        onSwapItem,
                        onDescribeItemDifferently,
                        onDecompose,
                        onCombine,
                        onConfirm,
                        onCancel,
                        onSaveAsMyMeal,
                    ) {
                        object : ConfirmCardCallbacks {
                            override fun onMealTypeChange(mealType: String) = onSetMealType(mealType)

                            override fun onPortionChange(portion: Double) = onSetPortion(portion)

                            override fun onQtyChange(
                                index: Int,
                                newQtyG: Double,
                            ) = onEditQty(index, newQtyG)

                            override fun onRemoveItem(index: Int) = onRemoveItem(index)

                            override fun onSwapCandidate(
                                index: Int,
                                newName: String,
                            ) = onSwapCandidate(index, newName)

                            override fun onSwapItem(
                                index: Int,
                                newItem: CardItem,
                                method: String,
                                query: String?,
                            ) = onSwapItem(index, newItem, method, query)

                            override fun onDescribeItemDifferently(
                                index: Int,
                                description: String,
                            ) = onDescribeItemDifferently(index, description)

                            override fun onDecompose() = onDecompose()

                            override fun onCombine() = onCombine()

                            override fun onConfirm() = onConfirm()

                            override fun onCancel() = onCancel()

                            override fun onSaveAsMyMeal(name: String) = onSaveAsMyMeal(name)
                        }
                    }
                AnimatedContent(
                    targetState = msg.state,
                    contentKey = { it.isInteractive() },
                    transitionSpec = {
                        (fadeIn(tween(cardMotionMs)) + expandVertically(tween(cardMotionMs)))
                            .togetherWith(fadeOut(tween(cardMotionMs)) + shrinkVertically(tween(cardMotionMs)))
                    },
                    label = "confirm-card-state",
                ) { state ->
                    when (state) {
                        is CardState.Active, is CardState.Swapping -> {
                            HighlightOnChange(changeKey = msg.card) { highlightModifier ->
                                ConfirmCardView(
                                    card = msg.card,
                                    callbacks = confirmCallbacks,
                                    busy = sending,
                                    swapping = state is CardState.Swapping,
                                    savingMeal = savingMeal,
                                    timestamp = if (showTimestamp) timestamp else null,
                                    modifier = highlightModifier,
                                )
                            }
                        }
                        is CardState.Logged ->
                            CoachBubbleGroup(
                                text = stringResource(R.string.chat_card_logged, state.label, state.kcal),
                                tags = emptyList(),
                                timestamp = timestamp,
                                showTimestamp = showTimestamp,
                                isFirstInRun = isFirstInRun,
                                isLastInRun = isLastInRun,
                                onToggleTimestamp = onToggleTimestamp,
                            )
                        is CardState.NotLogged ->
                            CollapsedCardLine(
                                text = stringResource(R.string.chat_card_not_logged),
                                strikethrough = true,
                                timestamp = if (showTimestamp) timestamp else null,
                            )
                        is CardState.Discarded ->
                            CollapsedCardLine(
                                text = stringResource(R.string.chat_card_discarded),
                                strikethrough = false,
                                timestamp = if (showTimestamp) timestamp else null,
                            )
                    }
                }
            }

            is ChatMsg.RoutineCard -> {
                val onUndo = remember(msg.id, onUndoRoutineCard) { { onUndoRoutineCard(msg.id) } }
                RoutineActionCardRow(
                    msg = msg,
                    onOpenPlan = onOpenPlan,
                    onUndo = onUndo,
                )
            }

            is ChatMsg.SymptomCard -> {
                val onUndo = remember(msg.id, onUndoSymptomCard) { { onUndoSymptomCard(msg.id) } }
                val onRate =
                    remember(msg.id, onRateSymptomCard) {
                        { severity: Int, onSuccess: () -> Unit ->
                            onRateSymptomCard(msg.id, severity, onSuccess)
                        }
                    }
                SymptomActionCardRow(
                    msg = msg,
                    severityBands = symptomSeverityBands,
                    onRequestBands = onLoadSymptomBands,
                    onOpenSymptoms = onOpenSymptoms,
                    onRate = onRate,
                    onUndo = onUndo,
                )
            }

            is ChatMsg.SymptomProposalCard -> {
                val onOpenSheet = remember(msg, onOpenSymptomProposal) { { onOpenSymptomProposal(msg) } }
                val onDismiss = remember(msg.id, onDismissSymptomProposal) { { onDismissSymptomProposal(msg.id) } }
                val onUndo = remember(msg.id, onUndoSymptomProposal) { { onUndoSymptomProposal(msg.id) } }
                SymptomProposalCardRow(
                    msg = msg,
                    severityBands = symptomSeverityBands,
                    onOpenSheet = onOpenSheet,
                    onDismiss = onDismiss,
                    onOpenSymptoms = onOpenSymptoms,
                    onUndo = onUndo,
                )
            }
        }
    }
}

/**
 * Renders a coach message as one or more stacked Juno-style bubbles with mini
 * Olli anchored at bottom-left of the final bubble in the run, optional macro
 * [TagChip]s inside the final bubble, tap-to-reveal timestamp, and optional
 * thumbs feedback underneath.
 */
@Composable
private fun CoachBubbleGroup(
    text: String,
    tags: List<MacroTag>,
    timestamp: String?,
    showTimestamp: Boolean,
    isFirstInRun: Boolean,
    isLastInRun: Boolean,
    onToggleTimestamp: () -> Unit,
    feedbackRow: (@Composable () -> Unit)? = null,
) {
    val colors = MealsyTheme.colors
    val segments = remember(text) { splitCoachBubbles(text) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                modifier = Modifier.width(COACH_AVATAR_GUTTER),
                contentAlignment = Alignment.BottomStart,
            ) {
                if (isLastInRun) {
                    Olli(
                        size = OlliSize.Bubble,
                        bob = false,
                        pose = OlliPose.Idle,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                segments.forEachIndexed { idx, segment ->
                    val segFirst = idx == 0 && isFirstInRun
                    val segLast = idx == segments.lastIndex
                    ChatBubble(
                        author = ChatBubbleAuthor.Coach,
                        showTail = segLast && isLastInRun,
                        isFirstInRun = segFirst,
                        maxWidthFraction = 0.88f,
                        onClick = onToggleTimestamp,
                        tags =
                            if (segLast && tags.isNotEmpty()) {
                                {
                                    tags.forEach { tag ->
                                        TagChip(text = tag.text, tone = tag.tone.toTagTone())
                                    }
                                }
                            } else {
                                null
                            },
                    ) {
                        MarkdownText(
                            markdown = segment,
                            style = ChatBubbleTextStyle,
                            color = colors.ink,
                        )
                    }
                }
            }
        }
        RevealableTimestamp(
            timestamp = timestamp,
            visible = showTimestamp,
            modifier = Modifier.padding(start = COACH_AVATAR_GUTTER + CHAT_BUBBLE_TAIL_WIDTH + 4.dp),
        )
        feedbackRow?.invoke()
    }
}

/** Smoothly reveals or hides a bubble's tabular timestamp when the user taps it. */
@Composable
private fun RevealableTimestamp(
    timestamp: String?,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    if (timestamp == null) return
    val colors = MealsyTheme.colors
    val durationMs = motionDurationMs(150)
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(durationMs)) + expandVertically(tween(durationMs)),
        exit = fadeOut(tween(durationMs)) + shrinkVertically(tween(durationMs)),
    ) {
        Text(
            text = timestamp,
            style = TimestampTextStyle,
            color = colors.inactive,
            modifier = modifier.padding(top = 4.dp),
        )
    }
}

/** Groups [CardState] into "still interactive" vs "collapsed", for [AnimatedContent]'s `contentKey`. */
private fun CardState.isInteractive(): Boolean = this is CardState.Active || this is CardState.Swapping

/**
 * Wraps [content] with a background tint that briefly flashes (`oliveTrack`
 * -> transparent) whenever [changeKey] changes after the first composition —
 * a merge (a new user message folded into this card) or a candidate
 * swap/re-describe landing. Respects [LocalReducedMotion] via [mealsyTween].
 */
@Composable
private fun HighlightOnChange(
    changeKey: Any,
    content: @Composable (Modifier) -> Unit,
) {
    val colors = MealsyTheme.colors
    var previousKey by remember { mutableStateOf(changeKey) }
    var flashing by remember { mutableStateOf(false) }
    LaunchedEffect(changeKey) {
        if (changeKey != previousKey) {
            previousKey = changeKey
            flashing = true
            delay(600)
            flashing = false
        }
    }
    val tint by
        animateColorAsState(
            targetValue = if (flashing) colors.oliveTrack else Color.Transparent,
            animationSpec = mealsyTween(600),
            label = "card-row-highlight",
        )
    content(Modifier.background(tint, RoundedCornerShape(18.dp)))
}

/**
 * A muted, one-line collapsed record of a card that is no longer
 * interactive: `Not logged` (with strikethrough) or `Discarded — nothing
 * logged.`. [CardState.Logged] renders via [CoachBubbleGroup] instead.
 */
@Composable
private fun CollapsedCardLine(
    text: String,
    strikethrough: Boolean,
    timestamp: String?,
) {
    val colors = MealsyTheme.colors
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = COACH_AVATAR_GUTTER + CHAT_BUBBLE_TAIL_WIDTH + 4.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = text,
            style = if (strikethrough) CollapsedCardStrikethroughStyle else CollapsedCardPlainStyle,
            color = colors.muted,
        )
        if (timestamp != null) {
            Text(
                text = timestamp,
                style = TimestampTextStyle,
                color = colors.inactive,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

private fun PastelTone.toTagTone(): TagTone =
    when (this) {
        PastelTone.Leaf -> TagTone.Leaf
        PastelTone.Butter -> TagTone.Butter
        PastelTone.Powder -> TagTone.Powder
        PastelTone.Pink -> TagTone.Pink
    }

/**
 * A muted up/down feedback glyph. `:core:ui`'s [MealsyIcons] has no
 * thumb-up/thumb-down icons, and this affordance never renders on this
 * branch anyway (see [ChatViewModel.submitFeedback] KDoc) — a text glyph
 * avoids adding icons to the shared design system for dead code.
 */
@Composable
private fun FeedbackGlyph(
    glyph: String,
    selected: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val colors = MealsyTheme.colors
    IconButton(
        onClick = onClick,
        modifier =
            Modifier
                .size(24.dp)
                .semantics { this.contentDescription = contentDescription },
    ) {
        Text(
            text = glyph,
            style = FeedbackGlyphTextStyle,
            color = if (selected) colors.ink else colors.inactive,
        )
    }
}
