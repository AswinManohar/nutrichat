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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mealsy.android.R
import app.mealsy.android.design.components.InkToast
import app.mealsy.android.design.theme.MealsyTheme
import app.mealsy.android.ui.symptoms.LogSymptomSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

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
    onOpenSymptoms: () -> Unit = {},
    viewModel: ChatViewModel = hiltViewModel(),
) {
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val sending by viewModel.sending.collectAsStateWithLifecycle()
    val offline by viewModel.offline.collectAsStateWithLifecycle()
    val savingMeal by viewModel.savingMeal.collectAsStateWithLifecycle()
    val undoToast by viewModel.undoToast.collectAsStateWithLifecycle()
    val draftPrefill by viewModel.draftPrefill.collectAsStateWithLifecycle()
    val symptomSeverityBands by viewModel.symptomSeverityBands.collectAsStateWithLifecycle()
    val symptomSuggestions by viewModel.symptomSuggestions.collectAsStateWithLifecycle()

    var input by remember { mutableStateOf("") }
    var showCameraSheet by remember { mutableStateOf(false) }
    var activeProposalMsgId by rememberSaveable { mutableStateOf<String?>(null) }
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

    val activeProposal =
        activeProposalMsgId?.let { id ->
            messages.firstOrNull { it.id == id } as? ChatMsg.SymptomProposalCard
        }
    if (activeProposal != null && !activeProposal.dismissed && activeProposal.loggedSymptomId == null) {
        val zone = remember { ZoneId.systemDefault() }
        val nowZoned = remember(activeProposal.id) { Instant.now().atZone(zone) }
        LogSymptomSheet(
            editing = null,
            prefill = activeProposal.action,
            prefillKey = activeProposal.id,
            today = nowZoned.toLocalDate(),
            nowTime = nowZoned.toLocalTime(),
            suggestions = symptomSuggestions,
            saving = activeProposal.saving,
            saveError = activeProposal.saveError,
            onCreate = { entry ->
                viewModel.confirmProposalCard(activeProposal.id, entry) {
                    activeProposalMsgId = null
                }
            },
            onUpdate = { _, _ -> },
            onClearError = { viewModel.clearProposalSaveError(activeProposal.id) },
            onDismiss = {
                if (!activeProposal.saving) {
                    viewModel.clearProposalSaveError(activeProposal.id)
                    activeProposalMsgId = null
                }
            },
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

    val locale = Locale.getDefault()
    val timestampFormatter = remember(locale) { DateTimeFormatter.ofPattern("hh:mm a", locale) }
    val zoneId = remember { ZoneId.systemDefault() }
    val toggleTimestamp =
        remember {
            { msgId: String ->
                revealedTimestampIds =
                    if (msgId in revealedTimestampIds) {
                        revealedTimestampIds - msgId
                    } else {
                        revealedTimestampIds + msgId
                    }
            }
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
                    itemsIndexed(
                        items = messages,
                        key = { _, item -> item.id },
                        contentType = { _, item -> item.contentType() },
                    ) { index, msg ->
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
                        val formattedTimestamp =
                            remember(msg.timestampMillis, timestampFormatter, zoneId) {
                                Instant.ofEpochMilli(msg.timestampMillis).atZone(zoneId).format(timestampFormatter)
                            }
                        val onToggleThisTimestamp = remember(msg.id, toggleTimestamp) { { toggleTimestamp(msg.id) } }
                        ChatMessageRow(
                            msg = msg,
                            timestamp = formattedTimestamp,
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
                            onUndoRoutineCard = viewModel::undoRoutineCard,
                            onOpenSymptoms = onOpenSymptoms,
                            symptomSeverityBands = symptomSeverityBands,
                            onLoadSymptomBands = viewModel::loadSymptomBandsIfNeeded,
                            onRateSymptomCard = viewModel::rateSymptomCard,
                            onUndoSymptomCard = viewModel::undoSymptomCard,
                            onOpenSymptomProposal = { proposal ->
                                viewModel.clearProposalSaveError(proposal.id)
                                viewModel.loadSymptomSuggestionsIfNeeded()
                                activeProposalMsgId = proposal.id
                            },
                            onDismissSymptomProposal = viewModel::dismissProposalCard,
                            onUndoSymptomProposal = viewModel::undoProposalCard,
                            isFirstInRun = isFirstInRun,
                            isLastInRun = isLastInRun,
                            showTimestamp = msg.id in revealedTimestampIds,
                            onToggleTimestamp = onToggleThisTimestamp,
                            modifier = rowModifier,
                        )
                    }
                    if (showTypingRow) {
                        item(key = "typing", contentType = "typing") {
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

/** Stable [LazyColumn] content type key so Compose reuses compositions by bubble kind. */
private fun ChatMsg.contentType(): String =
    when (this) {
        is ChatMsg.User -> "user"
        is ChatMsg.Photo -> "photo"
        is ChatMsg.Coach -> "coach"
        is ChatMsg.UpgradeNotice -> "upgrade"
        is ChatMsg.Card -> "card"
        is ChatMsg.RoutineCard -> "routine"
        is ChatMsg.SymptomCard -> "symptom"
        is ChatMsg.SymptomProposalCard -> "symptom-proposal"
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
        is ChatMsg.SymptomCard -> "symptom:${msg.id}"
        is ChatMsg.SymptomProposalCard -> "symptom-proposal:${msg.id}"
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
