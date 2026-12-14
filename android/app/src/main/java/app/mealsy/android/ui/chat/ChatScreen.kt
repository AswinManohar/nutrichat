package app.mealsy.android.ui.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mealsy.android.R
import app.mealsy.android.design.components.CHAT_BUBBLE_TAIL_WIDTH
import app.mealsy.android.design.components.ChatBubble
import app.mealsy.android.design.components.ChatBubbleAuthor
import app.mealsy.android.design.components.ChatBubbleTextStyle
import app.mealsy.android.design.components.InkToast
import app.mealsy.android.design.components.MarkdownText
import app.mealsy.android.design.components.RoutineSummaryCard
import app.mealsy.android.design.components.RoutineSummaryItem
import app.mealsy.android.design.components.TagChip
import app.mealsy.android.design.components.TagTone
import app.mealsy.android.design.components.TypingIndicator
import app.mealsy.android.design.icons.MealsyIcons
import app.mealsy.android.design.mascot.Olli
import app.mealsy.android.design.mascot.OlliPose
import app.mealsy.android.design.mascot.OlliSize
import app.mealsy.android.design.theme.MealsyShapes
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.design.theme.MealsyType
import app.mealsy.android.design.theme.mealsyTween
import app.mealsy.android.design.theme.motionDurationMs
import app.mealsy.domain.CoachAction
import app.mealsy.domain.PastelTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Width reserved on the left of coach bubbles for the mini Olli avatar anchor. */
private val COACH_AVATAR_GUTTER = 34.dp

/**
 * The chat screen: floating Juno-style header pill, inline transcript with
 * tailed bubbles and mini Olli anchoring (plus inline confirmation cards), and
 * single-row floating pill composer.
 *
 * `AppNav` hides the bottom nav pill here, and the header's close button
 * returns to Home. Home owns the today totals/goals display and refreshes via
 * `TodayRefreshSignal` on `ON_RESUME`.
 *
 * @param quickLog Whether this screen was opened via the Home FAB's
 *   "quick log" shortcut. When true, the message input requests focus and an
 *   [InkToast] confirms the shortcut for 2 seconds — both fire exactly once
 *   per screen instance (see [rememberSaveable] guard below).
 * @param onBack Invoked by the header's close button; returns to Home.
 */
@Composable
fun ChatScreen(
    quickLog: Boolean = false,
    onBack: () -> Unit = {},
    onOpenPlan: () -> Unit = {},
    viewModel: ChatViewModel = hiltViewModel(),
) {
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val sending by viewModel.sending.collectAsStateWithLifecycle()
    val offline by viewModel.offline.collectAsStateWithLifecycle()
    val savingMeal by viewModel.savingMeal.collectAsStateWithLifecycle()
    val undoToast by viewModel.undoToast.collectAsStateWithLifecycle()
    val draftPrefill by viewModel.draftPrefill.collectAsStateWithLifecycle()

    var input by remember { mutableStateOf("") }
    var showCameraSheet by remember { mutableStateOf(false) }
    var revealedTimestampIds by remember { mutableStateOf(emptySet<String>()) }

    val inputFocusRequester = remember { FocusRequester() }
    LaunchedEffect(draftPrefill) {
        val prefill = draftPrefill ?: return@LaunchedEffect
        input = prefill
        viewModel.consumeDraftPrefill()
        runCatching { inputFocusRequester.requestFocus() }
    }
    var quickLogConsumed by rememberSaveable { mutableStateOf(false) }
    var showQuickLogToast by remember { mutableStateOf(false) }
    LaunchedEffect(quickLog) {
        if (quickLog && !quickLogConsumed) {
            quickLogConsumed = true
            inputFocusRequester.requestFocus()
            showQuickLogToast = true
            delay(2_000)
            showQuickLogToast = false
        }
    }

    // One-shot toast events from the view model (logged/save results, etc).
    var activeToast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        viewModel.toasts.collect { text ->
            activeToast = text
            delay(2_500)
            if (activeToast == text) activeToast = null
        }
    }

    val context = LocalContext.current

    // Speech recognition is optional: when no recognizer is registered the
    // idle Talk pill stays in the layout, disabled ("Voice input unavailable").
    val recognizerAvailable = remember { SpeechRecognizer.isRecognitionAvailable(context) }
    var attachment by remember { mutableStateOf<Bitmap?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val didntCatch = stringResource(R.string.chat_didnt_catch_that)
    val scope = rememberCoroutineScope()
    val recorder =
        remember {
            SpeechRecorder(context) { text, sent ->
                when {
                    text == null -> notice = didntCatch
                    sent -> viewModel.send(text)
                    // The recognizer ended on its own (silence): keep the words
                    // in the field for the user to review rather than auto-send.
                    else -> input = if (input.isEmpty()) text else "$input $text"
                }
            }
        }
    DisposableEffect(recorder) { onDispose { recorder.release() } }
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(2_500)
            notice = null
        }
    }
    var elapsedMs by remember { mutableStateOf(0L) }
    LaunchedEffect(recorder.recording) {
        while (recorder.recording) {
            elapsedMs = System.currentTimeMillis() - recorder.startedAtMs
            delay(200)
        }
    }
    val micPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) recorder.start()
        }
    val photoPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                scope.launch { attachment = decodeAttachment(context, uri) ?: attachment }
            }
        }

    if (showCameraSheet) {
        CameraSheet(
            onUsePhoto = { bitmap ->
                showCameraSheet = false
                attachment = bitmap
            },
            onDismiss = { showCameraSheet = false },
        )
    }

    val colors = MealsyTheme.colors
    val listState = rememberLazyListState()
    val lastCardForScroll = messages.lastOrNull() as? ChatMsg.Card
    val showTypingRow = sending && lastCardForScroll?.state !is CardState.Swapping
    LaunchedEffect(messages.size, showTypingRow) {
        if (messages.isEmpty() && !showTypingRow) return@LaunchedEffect
        val lastIndex = if (showTypingRow) messages.size else messages.size - 1
        listState.animateScrollToItem(lastIndex.coerceAtLeast(0))
    }

    Box(modifier = Modifier.fillMaxSize().background(colors.canvas)) {
        Column(modifier = Modifier.fillMaxSize().imePadding()) {
            ChatHeader(offline = offline, onBack = onBack)

            if (messages.isEmpty() && !sending) {
                EmptyState(modifier = Modifier.weight(1f))
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    itemsIndexed(messages, key = { _, item -> item.id }) { index, msg ->
                        val isFirstInRun = isFirstOfAuthorRun(messages, index)
                        val isLastInRun = isLastOfAuthorRun(messages, index)
                        val topGap =
                            when {
                                index == 0 -> 0.dp
                                !isFirstInRun -> 4.dp
                                else -> 16.dp
                            }
                        val rowModifier =
                            if (msg is ChatMsg.Card) {
                                Modifier.padding(top = topGap)
                            } else {
                                Modifier.padding(top = topGap).animateItem()
                            }
                        ChatMessageRow(
                            msg = msg,
                            timestamp = formatTimestamp(msg.timestampMillis),
                            sending = sending,
                            savingMeal = savingMeal,
                            onEditQty = viewModel::editQty,
                            onRemoveItem = viewModel::removeItem,
                            onSetMealType = viewModel::setMealType,
                            onSetPortion = viewModel::setPortion,
                            onSwapCandidate = viewModel::onSwapCandidate,
                            onSwapItem = viewModel::swapItem,
                            onDescribeItemDifferently = viewModel::onDescribeItemDifferently,
                            onDecompose = viewModel::onDecompose,
                            onCombine = viewModel::onCombine,
                            onConfirm = viewModel::confirm,
                            onCancel = viewModel::cancel,
                            onSaveAsMyMeal = viewModel::onSaveAsMyMeal,
                            onFeedback = viewModel::submitFeedback,
                            onOpenPlan = onOpenPlan,
                            onUndoRoutineCard = { msgId -> viewModel.undoRoutineCard(msgId) },
                            isFirstInRun = isFirstInRun,
                            isLastInRun = isLastInRun,
                            showTimestamp = msg.id in revealedTimestampIds,
                            onToggleTimestamp = {
                                revealedTimestampIds =
                                    if (msg.id in revealedTimestampIds) {
                                        revealedTimestampIds - msg.id
                                    } else {
                                        revealedTimestampIds + msg.id
                                    }
                            },
                            modifier = rowModifier,
                        )
                    }
                    if (showTypingRow) {
                        item(key = "typing") {
                            val topGap = if (messages.isEmpty()) 0.dp else 16.dp
                            TypingRow(
                                modifier = Modifier.padding(top = topGap).animateItem(),
                            )
                        }
                    }
                }
            }

            ChatInputBar(
                input = input,
                onInputChange = { input = it },
                enabled = !sending && !offline,
                focusRequester = inputFocusRequester,
                attachment = attachment,
                voice =
                    VoiceUiState(
                        recording = recorder.recording,
                        available = recognizerAvailable,
                        elapsedMs = elapsedMs,
                        levels = recorder.levels,
                    ),
                notice = notice,
                onAttachClick = {
                    photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                onCameraClick = { showCameraSheet = true },
                onRemoveAttachment = { attachment = null },
                onMicClick = {
                    notice = null
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        recorder.start()
                    } else {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                onDiscardRecording = recorder::discard,
                onFinishRecording = recorder::finish,
                onSend = {
                    val text = input.trim()
                    val photo = attachment
                    if (photo != null) {
                        viewModel.sendPhoto(photo, text)
                        attachment = null
                        input = ""
                    } else if (text.isNotEmpty()) {
                        viewModel.send(text)
                        input = ""
                    }
                },
                modifier = Modifier.navigationBarsPadding(),
            )
        }

        Column(
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 88.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            InkToast(text = stringResource(R.string.chat_quick_log_opened), visible = showQuickLogToast)
            InkToast(
                text = stringResource(R.string.chat_offline_banner),
                visible = offline,
                modifier = Modifier.padding(top = 8.dp),
            )
            activeToast?.let { text ->
                InkToast(text = text, visible = true, modifier = Modifier.padding(top = 8.dp))
            }
            undoToast?.let { toast ->
                ChatUndoToast(
                    toast = toast,
                    onUndo = { t ->
                        when (t) {
                            is UndoToast.Swapped -> viewModel.undoSwap()
                            is UndoToast.Removed -> viewModel.undoRemove()
                        }
                    },
                    onDismiss = viewModel::dismissUndoToast,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/** True when the entry at [index] opens a new consecutive author bubble run. */
private fun isFirstOfAuthorRun(
    messages: List<ChatMsg>,
    index: Int,
): Boolean {
    if (index <= 0) return true
    return authorRunKeyOf(messages[index]) != authorRunKeyOf(messages[index - 1])
}

/** True when the entry at [index] closes its consecutive author bubble run. */
private fun isLastOfAuthorRun(
    messages: List<ChatMsg>,
    index: Int,
): Boolean {
    if (index >= messages.lastIndex) return true
    return authorRunKeyOf(messages[index]) != authorRunKeyOf(messages[index + 1])
}

/**
 * Groups consecutive messages into bubble runs. Interactive confirm cards,
 * collapsed card notices, and upgrade banners each get a unique key so they
 * never visually fuse with adjacent chat bubbles.
 */
private fun authorRunKeyOf(msg: ChatMsg): String =
    when (msg) {
        is ChatMsg.User, is ChatMsg.Photo -> "user"
        is ChatMsg.Coach -> "coach"
        is ChatMsg.Card ->
            when (msg.state) {
                is CardState.Logged -> "coach"
                is CardState.Active, is CardState.Swapping -> "card:${msg.id}"
                is CardState.NotLogged, is CardState.Discarded -> "collapsed:${msg.id}"
            }
        is ChatMsg.UpgradeNotice -> "notice:${msg.id}"
        is ChatMsg.RoutineCard -> "routine:${msg.id}"
    }

private fun formatTimestamp(epochMillis: Long): String {
    val formatter = DateTimeFormatter.ofPattern("hh:mm a", Locale.getDefault())
    return java.time.Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).format(formatter)
}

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
                        style = MealsyType.section.copy(fontSize = 18.sp),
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
    onSwapItem: (Int, app.mealsy.domain.CardItem, String, String?) -> Unit,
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

            is ChatMsg.Photo ->
                Column(
                    modifier = Modifier.fillMaxWidth().padding(end = CHAT_BUBBLE_TAIL_WIDTH),
                    horizontalAlignment = Alignment.End,
                ) {
                    Image(
                        bitmap = msg.bitmap.asImageBitmap(),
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
                            val doSetMealType = onSetMealType
                            val doSetPortion = onSetPortion
                            val doEditQty = onEditQty
                            val doRemoveItem = onRemoveItem
                            val doSwapCandidate = onSwapCandidate
                            val doSwapItem = onSwapItem
                            val doDescribeItemDifferently = onDescribeItemDifferently
                            val doDecompose = onDecompose
                            val doCombine = onCombine
                            val doConfirm = onConfirm
                            val doCancel = onCancel
                            val doSaveAsMyMeal = onSaveAsMyMeal
                            HighlightOnChange(changeKey = msg.card) { highlightModifier ->
                                ConfirmCardView(
                                    card = msg.card,
                                    callbacks =
                                        object : ConfirmCardCallbacks {
                                            override fun onMealTypeChange(mealType: String) = doSetMealType(mealType)

                                            override fun onPortionChange(portion: Double) = doSetPortion(portion)

                                            override fun onQtyChange(
                                                index: Int,
                                                newQtyG: Double,
                                            ) = doEditQty(index, newQtyG)

                                            override fun onRemoveItem(index: Int) = doRemoveItem(index)

                                            override fun onSwapCandidate(
                                                index: Int,
                                                newName: String,
                                            ) = doSwapCandidate(index, newName)

                                            override fun onSwapItem(
                                                index: Int,
                                                newItem: app.mealsy.domain.CardItem,
                                                method: String,
                                                query: String?,
                                            ) = doSwapItem(index, newItem, method, query)

                                            override fun onDescribeItemDifferently(
                                                index: Int,
                                                description: String,
                                            ) = doDescribeItemDifferently(index, description)

                                            override fun onDecompose() = doDecompose()

                                            override fun onCombine() = doCombine()

                                            override fun onConfirm() = doConfirm()

                                            override fun onCancel() = doCancel()

                                            override fun onSaveAsMyMeal(name: String) = doSaveAsMyMeal(name)
                                        },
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

            is ChatMsg.RoutineCard ->
                RoutineActionCardRow(
                    msg = msg,
                    onOpenPlan = onOpenPlan,
                    onUndo = { onUndoRoutineCard(msg.id) },
                )
        }
    }
}

private val ROUTINE_CARD_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.US)

private fun formatShortIsoDate(dateIso: String): String =
    runCatching { LocalDate.parse(dateIso).format(ROUTINE_CARD_DATE_FORMATTER) }.getOrDefault(dateIso)

/**
 * Renders an inline [RoutineSummaryCard] below Olli's coach bubble for habit
 * and routine side-effect actions (`RoutineSaved`, `HabitLogged`,
 * `HabitArchived`). Once undone, the secondary Undo pill is hidden and replaced
 * with a quiet muted "Undone" label.
 */
@Composable
private fun RoutineActionCardRow(
    msg: ChatMsg.RoutineCard,
    onOpenPlan: () -> Unit,
    onUndo: () -> Unit,
) {
    val colors = MealsyTheme.colors
    val eyebrow: String
    val items: List<RoutineSummaryItem>
    val undoable: Boolean

    when (val action = msg.action) {
        is CoachAction.RoutineSaved -> {
            val routineName = action.routineName?.takeIf { it.isNotBlank() }
            eyebrow =
                when {
                    routineName != null ->
                        stringResource(R.string.chat_routine_saved_named_eyebrow, routineName)
                    action.habits.isNotEmpty() ->
                        pluralStringResource(
                            R.plurals.chat_routine_saved_count_eyebrow,
                            action.habits.size,
                            action.habits.size,
                        )
                    else -> stringResource(R.string.chat_routine_saved_eyebrow)
                }
            items =
                action.habits.map { habit ->
                    RoutineSummaryItem(
                        title = habit.title,
                        scheduleLabel = habit.scheduleLabel,
                    )
                }
            undoable = true
        }
        is CoachAction.HabitLogged -> {
            eyebrow = stringResource(R.string.chat_habit_logged_eyebrow)
            val shortDate = formatShortIsoDate(action.logDate)
            val statusLabel =
                when (action.status.lowercase(Locale.US)) {
                    "done" -> stringResource(R.string.chat_habit_logged_done_date, shortDate)
                    "skipped" -> stringResource(R.string.chat_habit_logged_skipped_date, shortDate)
                    else -> shortDate
                }
            items = listOf(RoutineSummaryItem(title = action.title, scheduleLabel = statusLabel))
            undoable = true
        }
        is CoachAction.HabitArchived -> {
            eyebrow = stringResource(R.string.chat_habit_archived_eyebrow)
            items =
                listOf(
                    RoutineSummaryItem(
                        title = action.title,
                        scheduleLabel = stringResource(R.string.chat_habit_archived_status),
                    ),
                )
            undoable = false
        }
        is CoachAction.MemorySaved,
        is CoachAction.MemoryRemoved,
        is CoachAction.DietSettingChanged,
        is CoachAction.Unknown,
        -> return
    }

    val undoLabel =
        when {
            !undoable || msg.undone -> null
            msg.undoing -> stringResource(R.string.chat_routine_undoing)
            else -> stringResource(R.string.chat_routine_undo)
        }

    Column(modifier = Modifier.fillMaxWidth()) {
        RoutineSummaryCard(
            eyebrow = eyebrow,
            items = items,
            openPlanLabel = stringResource(R.string.chat_routine_open_plan),
            onOpenPlan = onOpenPlan,
            undoLabel = undoLabel,
            onUndo = if (undoLabel != null) onUndo else null,
        )
        if (msg.undone) {
            Text(
                text = stringResource(R.string.chat_routine_undone),
                style = MealsyType.label,
                color = colors.muted,
                modifier = Modifier.padding(start = 8.dp, top = 8.dp),
            )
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
            style = MealsyType.label.copy(fontSize = 11.sp),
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
            style =
                MealsyType.body.copy(
                    textDecoration = if (strikethrough) TextDecoration.LineThrough else TextDecoration.None,
                ),
            color = colors.muted,
        )
        if (timestamp != null) {
            Text(
                text = timestamp,
                style = MealsyType.label.copy(fontSize = 11.sp),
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
            style = MealsyType.label.copy(fontSize = 14.sp),
            color = if (selected) colors.ink else colors.inactive,
        )
    }
}

/** Decodes a photo-picker [uri] to a downsampled software bitmap off the main thread; null on failure. */
private suspend fun decodeAttachment(
    context: Context,
    uri: Uri,
): Bitmap? =
    withContext(Dispatchers.IO) {
        try {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > MAX_ATTACHMENT_PX) {
                    val scale = MAX_ATTACHMENT_PX.toFloat() / longest
                    decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
                }
            }
        } catch (exc: IOException) {
            null
        } catch (exc: SecurityException) {
            null
        }
    }

private const val MAX_ATTACHMENT_PX = 1600
