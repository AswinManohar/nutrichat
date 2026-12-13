package app.mealsy.android.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.mealsy.android.ui.AppScreenshotTestBase
import app.mealsy.domain.CardItem
import app.mealsy.domain.ConfirmationCard
import app.mealsy.domain.PastelTone
import org.junit.Test
import org.robolectric.annotation.Config

/**
 * Goldens for [ChatScreen]'s designed states, light and dark.
 * [EmptyState], [ChatMessageRow], and [ConfirmCardView] are rendered
 * directly with hand-built state — no ViewModel, no network, deterministic
 * frames. The candidate-correction sheet is covered by
 * `core/ui`'s `CandidatePickerSheetContent` golden and is not duplicated
 * here.
 */
class ChatScreenGoldenTest : AppScreenshotTestBase() {
    // --- Empty state ---------------------------------------------------------

    @Test
    fun chatEmpty_light() =
        captureMealsy("Chat_empty", false) {
            EmptyState()
        }

    @Test
    fun chatEmpty_dark() =
        captureMealsy("Chat_empty", true) {
            EmptyState()
        }

    // --- Typing indicator ------------------------------------------------------

    @Composable
    private fun renderRow(
        msg: ChatMsg,
        sending: Boolean = false,
    ) {
        ChatMessageRow(
            msg = msg,
            timestamp = "07:39 PM",
            sending = sending,
            savingMeal = false,
            onEditQty = { _, _ -> },
            onRemoveItem = {},
            onSetMealType = {},
            onSetPortion = {},
            onSwapCandidate = { _, _ -> },
            onSwapItem = { _, _, _, _ -> },
            onDescribeItemDifferently = { _, _ -> },
            onDecompose = {},
            onCombine = {},
            onConfirm = {},
            onCancel = {},
            onSaveAsMyMeal = {},
            onFeedback = { _, _ -> },
        )
    }

    @Test
    fun chatTypingIndicator_light() =
        captureMealsy("Chat_typingIndicator", false) {
            TypingRow()
        }

    @Test
    fun chatTypingIndicator_dark() =
        captureMealsy("Chat_typingIndicator", true) {
            TypingRow()
        }

    // --- Header & Juno-style conversation exchange -----------------------------

    @Test
    fun chatHeader_light() =
        captureMealsy("Chat_header", false) {
            ChatHeader(offline = false, onBack = {})
        }

    @Test
    fun chatHeader_dark() =
        captureMealsy("Chat_header", true) {
            ChatHeader(offline = false, onBack = {})
        }

    @Composable
    private fun conversationSample() {
        Column(modifier = Modifier.fillMaxWidth()) {
            renderRow(ChatMsg.User(id = "u1", timestampMillis = 0L, text = "Hi"))
            Spacer(modifier = Modifier.height(14.dp))
            renderRow(
                ChatMsg.Coach(
                    id = "c1",
                    timestampMillis = 0L,
                    text = "Hi! Good to see you.\n\nWhat would you like to log today?",
                ),
            )
        }
    }

    @Test
    fun chatConversation_light() =
        captureMealsy("Chat_conversation", false) {
            conversationSample()
        }

    @Test
    fun chatConversation_dark() =
        captureMealsy("Chat_conversation", true) {
            conversationSample()
        }

    // --- Coach reply with macro tags -------------------------------------------

    private fun coachWithTags() =
        ChatMsg.Coach(
            id = "coach_1",
            timestampMillis = 0L,
            text = "Logged breakfast. That's a solid start to the day.",
            tags =
                listOf(
                    MacroTag("412 kcal", PastelTone.Butter),
                    MacroTag("28g protein", PastelTone.Leaf),
                ),
        )

    @Test
    fun chatCoachReplyWithTags_light() =
        captureMealsy("Chat_coachReplyWithTags", false) {
            renderRow(coachWithTags())
        }

    @Test
    fun chatCoachReplyWithTags_dark() =
        captureMealsy("Chat_coachReplyWithTags", true) {
            renderRow(coachWithTags())
        }

    // --- Over-quota card (UpgradeNotice) ----------------------------------------

    private fun upgradeNotice() =
        ChatMsg.UpgradeNotice(
            id = "upgrade_1",
            timestampMillis = 0L,
            text = "You've used all your free logs for today. Upgrade to keep going.",
        )

    @Test
    fun chatOverQuotaCard_light() =
        captureMealsy("Chat_overQuotaCard", false) {
            renderRow(upgradeNotice())
        }

    @Test
    fun chatOverQuotaCard_dark() =
        captureMealsy("Chat_overQuotaCard", true) {
            renderRow(upgradeNotice())
        }

    // --- Confirm card: default ---------------------------------------------------

    private fun eggItem() =
        CardItem(
            foodName = "Egg, whole, cooked, fried",
            qtyG = 100.0,
            targetQtyG = 100.0,
            kcal = 155.0,
            proteinG = 13.0,
            carbsG = 1.1,
            fatG = 11.0,
            fiberG = 0.0,
            fdcId = 12345L,
        )

    private fun defaultCard() =
        ConfirmationCard(
            message = "",
            mealType = "breakfast",
            portion = 1.0,
            items = listOf(eggItem()),
        )

    private fun cardMsg(
        card: ConfirmationCard,
        state: CardState,
    ) = ChatMsg.Card(
        id = "card_1",
        timestampMillis = 0L,
        card = card,
        state = state,
    )

    @Test
    fun chatConfirmCardDefault_light() =
        captureMealsy("Chat_confirmCardDefault", false) {
            renderRow(cardMsg(defaultCard(), CardState.Active))
        }

    @Test
    fun chatConfirmCardDefault_dark() =
        captureMealsy("Chat_confirmCardDefault", true) {
            renderRow(cardMsg(defaultCard(), CardState.Active))
        }

    @Test
    fun chatConfirmCardDefault_light_fontScale130() =
        captureMealsy("Chat_confirmCardDefault", false, 1.3f) {
            renderRow(cardMsg(defaultCard(), CardState.Active))
        }

    // Taller than the default 844dp viewport: at 2.0 the whole card is ~1100dp,
    // and a cropped capture cannot prove the bottom controls don't clip (#53).
    @Test
    @Config(qualifiers = "w390dp-h1400dp-xhdpi")
    fun chatConfirmCardDefault_light_fontScale200() =
        captureMealsy("Chat_confirmCardDefault", false, 2.0f) {
            renderRow(cardMsg(defaultCard(), CardState.Active))
        }

    // --- Confirm card: estimated + low-confidence item ---------------------------

    private fun estimatedLowConfidenceCard() =
        ConfirmationCard(
            message = "",
            mealType = "lunch",
            portion = 1.0,
            items =
                listOf(
                    eggItem(),
                    CardItem(
                        foodName = "Rice, white, long-grain, regular, cooked",
                        qtyG = 200.0,
                        targetQtyG = 200.0,
                        kcal = 260.0,
                        proteinG = 5.0,
                        carbsG = 56.0,
                        fatG = 0.4,
                        fiberG = 1.0,
                        fdcId = 2L,
                        estimated = true,
                        candidates = listOf("White rice", "Brown rice"),
                        confidence = 0.4,
                    ),
                ),
        )

    @Test
    fun chatConfirmCardEstimatedLowConfidence_light() =
        captureMealsy("Chat_confirmCardEstimatedLowConfidence", false) {
            renderRow(cardMsg(estimatedLowConfidenceCard(), CardState.Active))
        }

    @Test
    fun chatConfirmCardEstimatedLowConfidence_dark() =
        captureMealsy("Chat_confirmCardEstimatedLowConfidence", true) {
            renderRow(cardMsg(estimatedLowConfidenceCard(), CardState.Active))
        }

    // --- Composite dish grouping --------------------------------------------------

    private fun compositeDishCard() =
        ConfirmationCard(
            message = "",
            mealType = "lunch",
            portion = 1.0,
            items =
                listOf(
                    CardItem(
                        foodName = "Chicken, broilers or fryers, breast, meat only, cooked, roasted",
                        qtyG = 150.0,
                        targetQtyG = 150.0,
                        kcal = 231.0,
                        proteinG = 43.0,
                        carbsG = 0.0,
                        fatG = 5.0,
                        fiberG = 0.0,
                        fdcId = 1L,
                        sourceDish = "Chicken caesar salad",
                    ),
                    CardItem(
                        foodName = "Lettuce, cos or romaine, raw",
                        qtyG = 80.0,
                        targetQtyG = 80.0,
                        kcal = 14.0,
                        proteinG = 1.0,
                        carbsG = 2.6,
                        fatG = 0.2,
                        fiberG = 1.7,
                        fdcId = 2L,
                        sourceDish = "Chicken caesar salad",
                    ),
                ),
        )

    @Test
    fun chatCompositeDishGrouping_light() =
        captureMealsy("Chat_compositeDishGrouping", false) {
            renderRow(cardMsg(compositeDishCard(), CardState.Active))
        }

    @Test
    fun chatCompositeDishGrouping_dark() =
        captureMealsy("Chat_compositeDishGrouping", true) {
            renderRow(cardMsg(compositeDishCard(), CardState.Active))
        }

    // --- Composite single item with the Break action (#57) ------------------------

    private fun compositeSingleItemCard() =
        ConfirmationCard(
            message = "",
            mealType = "lunch",
            portion = 1.0,
            items =
                listOf(
                    CardItem(
                        foodName = "Mutton biryani",
                        qtyG = 350.0,
                        targetQtyG = 350.0,
                        kcal = 560.0,
                        proteinG = 28.0,
                        carbsG = 70.0,
                        fatG = 18.0,
                        fiberG = 3.0,
                        fdcId = 3L,
                        isComposite = true,
                    ),
                ),
        )

    @Test
    fun chatCompositeSingleItem_light() =
        captureMealsy("Chat_compositeSingleItem", false) {
            renderRow(cardMsg(compositeSingleItemCard(), CardState.Active))
        }

    @Test
    fun chatCompositeSingleItem_dark() =
        captureMealsy("Chat_compositeSingleItem", true) {
            renderRow(cardMsg(compositeSingleItemCard(), CardState.Active))
        }

    // --- Collapsed older cards: Logged / Not logged / Discarded -------------------

    @Test
    fun chatCollapsedCardLogged_light() =
        captureMealsy("Chat_collapsedCardLogged", false) {
            renderRow(cardMsg(defaultCard(), CardState.Logged(label = "Egg", kcal = 155)))
        }

    @Test
    fun chatCollapsedCardLogged_dark() =
        captureMealsy("Chat_collapsedCardLogged", true) {
            renderRow(cardMsg(defaultCard(), CardState.Logged(label = "Egg", kcal = 155)))
        }

    @Test
    fun chatCollapsedCardNotLogged_light() =
        captureMealsy("Chat_collapsedCardNotLogged", false) {
            renderRow(cardMsg(defaultCard(), CardState.NotLogged))
        }

    @Test
    fun chatCollapsedCardNotLogged_dark() =
        captureMealsy("Chat_collapsedCardNotLogged", true) {
            renderRow(cardMsg(defaultCard(), CardState.NotLogged))
        }

    @Test
    fun chatCollapsedCardDiscarded_light() =
        captureMealsy("Chat_collapsedCardDiscarded", false) {
            renderRow(cardMsg(defaultCard(), CardState.Discarded))
        }

    @Test
    fun chatCollapsedCardDiscarded_dark() =
        captureMealsy("Chat_collapsedCardDiscarded", true) {
            renderRow(cardMsg(defaultCard(), CardState.Discarded))
        }
}
