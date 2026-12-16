package app.mealsy.android.ui.mealdetail

import androidx.lifecycle.SavedStateHandle
import app.mealsy.android.testutil.StubMealsyApi
import app.mealsy.android.ui.common.ErrorKind
import app.mealsy.data.api.GoalsResponse
import app.mealsy.data.api.ItemDto
import app.mealsy.data.api.LogItemsRequest
import app.mealsy.data.api.LogItemsResponse
import app.mealsy.data.api.MealLogDetailDto
import app.mealsy.data.api.MyMealDetailDto
import app.mealsy.data.api.TodayResponse
import app.mealsy.data.offline.PendingLogQueue
import app.mealsy.data.repo.ChatRepository
import app.mealsy.data.repo.ConversationIdStore
import app.mealsy.data.repo.GoalsRepository
import app.mealsy.data.repo.MealsRepository
import app.mealsy.data.repo.MyMealsRefreshSignal
import app.mealsy.data.repo.MyMealsRepository
import app.mealsy.data.repo.TodayRefreshSignal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** A [app.mealsy.data.api.MealsyApi] fake implementing only what [MealDetailViewModel] and its repositories use. */
private class FakeMealsyApi(
    var mealLogDetail: MealLogDetailDto? = null,
    var myMealDetail: MyMealDetailDto? = null,
    var goalsResponse: GoalsResponse? = null,
    var todayResponse: TodayResponse =
        TodayResponse(
            kcal = 0.0,
            proteinG = 0.0,
            carbsG = 0.0,
            fatG = 0.0,
            fiberG = 0.0,
            nMeals = 0,
        ),
    var logItemsResponse: LogItemsResponse =
        LogItemsResponse(
            mealId = "new_meal", mealType = "lunch", nItems = 1,
            kcal = 100.0, proteinG = 10.0, carbsG = 10.0, fatG = 5.0, fiberG = 2.0,
            message = "Logged",
        ),
) : StubMealsyApi() {
    var onDeleteMealLog: (suspend (String) -> Unit)? = null

    val logItemsCalls = mutableListOf<LogItemsRequest>()
    val deleteMealLogCalls = mutableListOf<String>()

    override suspend fun logItems(body: LogItemsRequest): LogItemsResponse {
        logItemsCalls += body
        return logItemsResponse
    }

    override suspend fun today(): TodayResponse = todayResponse

    override suspend fun goals(): GoalsResponse =
        goalsResponse ?: throw retrofit2.HttpException(
            retrofit2.Response.error<Any>(404, "".toResponseBody(null)),
        )

    override suspend fun myMeal(id: String): MyMealDetailDto = myMealDetail ?: unstubbed("myMeal")

    override suspend fun mealLog(id: String): MealLogDetailDto = mealLogDetail ?: unstubbed("mealLog")

    override suspend fun deleteMealLog(id: String) {
        deleteMealLogCalls += id
        onDeleteMealLog?.invoke(id)
    }
}

private class FakeConversationIdStore : ConversationIdStore {
    private var value: String? = null

    override suspend fun get(): String? = value ?: "conv_1".also { value = it }

    override suspend fun set(id: String) {
        value = id
    }
}

private class FakePendingLogQueue : PendingLogQueue {
    override suspend fun enqueue(
        clientRequestId: String,
        payloadJson: String,
    ) = Unit
}

private fun usdaItem(
    foodName: String = "Chicken, broiler or fryers, breast, cooked, grilled",
    proteinG: Double = 30.0,
    estimated: Boolean = false,
    source: String? = "USDA",
) = ItemDto(
    foodName = foodName,
    qtyG = 120.0,
    targetQtyG = 120.0,
    kcal = 200.0,
    proteinG = proteinG,
    carbsG = 0.0,
    fatG = 5.0,
    fiberG = 0.0,
    fdcId = 111L,
    estimated = estimated,
    extras = source?.let { JsonObject(mapOf("source" to JsonPrimitive(it))) } ?: JsonObject(emptyMap()),
)

private fun mealLogDetail(items: List<ItemDto>) =
    MealLogDetailDto(
        mealId = "meal_1",
        mealType = "lunch",
        loggedAt = "2026-09-16T12:40:00Z",
        label = "Chicken salad",
        kcal = 412.0,
        proteinG = 28.0,
        carbsG = 18.0,
        fatG = 20.0,
        fiberG = 4.0,
        nItems = items.size,
        items = items,
    )

private fun myMealDetail(items: List<ItemDto>) =
    MyMealDetailDto(
        id = "saved_1",
        name = "Usual breakfast",
        kcal = 450.0,
        proteinG = 28.0,
        carbsG = 40.0,
        fatG = 18.0,
        fiberG = 6.0,
        nIngredients = items.size,
        loggedToday = false,
        ingredients = items,
    )

private fun goalsResponse(
    kcalGoal: Double? = 1900.0,
    trackingMode: String = "goals",
) = GoalsResponse(
    trackingMode = trackingMode,
    kcalGoal = kcalGoal,
    proteinGoal = 140.0,
    fiberGoal = 30.0,
)

private fun clockAtHour(
    hour: Int,
    minute: Int = 0,
): Clock = Clock.fixed(Instant.parse("2026-09-16T00:00:00Z").plusSeconds((hour * 3600 + minute * 60).toLong()), ZoneOffset.UTC)

@OptIn(ExperimentalCoroutinesApi::class)
class MealDetailViewModelTest {
    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildViewModel(
        api: FakeMealsyApi,
        navArgs: Map<String, String>,
        clock: Clock = clockAtHour(13),
    ): MealDetailViewModel {
        val todayRefreshSignal = TodayRefreshSignal()
        return MealDetailViewModel(
            savedStateHandle = SavedStateHandle(navArgs),
            mealsRepository = MealsRepository(api, todayRefreshSignal),
            myMealsRepository = MyMealsRepository(api, todayRefreshSignal, MyMealsRefreshSignal()),
            chatRepository = ChatRepository(api, FakeConversationIdStore(), FakePendingLogQueue(), Json, todayRefreshSignal),
            goalsRepository = GoalsRepository(api),
            api = api,
            clock = clock,
        )
    }

    @Test
    fun `loads a logged meal`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(),
                    todayResponse = TodayResponse(kcal = 1200.0, proteinG = 80.0, carbsG = 0.0, fatG = 0.0, fiberG = 0.0, nMeals = 1),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"))
            vm.readyJob.join()

            val state = vm.uiState.value
            assertTrue(state is MealDetailUiState.Loaded)
            state as MealDetailUiState.Loaded
            assertEquals(MealDetailMode.Logged("meal_1"), state.mode)
            assertEquals("lunch", state.mealType)
            assertEquals(1, state.items.size)
        }

    @Test
    fun `loads a saved My Meal`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    myMealDetail = myMealDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(),
                )
            val vm = buildViewModel(api, mapOf("id" to "saved_1"))
            vm.readyJob.join()

            val state = vm.uiState.value
            assertTrue(state is MealDetailUiState.Loaded)
            state as MealDetailUiState.Loaded
            assertEquals(MealDetailMode.MyMeal("saved_1"), state.mode)
            assertEquals(null, state.mealType)
            assertEquals("Usual breakfast", state.title)
        }

    @Test
    fun `all items USDA and not estimated shows the verified tag`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem(estimated = false, source = "USDA"))),
                    goalsResponse = goalsResponse(),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"))
            vm.readyJob.join()

            val state = vm.uiState.value as MealDetailUiState.Loaded
            assertEquals(MealDetailThirdTag.UsdaVerified, state.thirdTag)
        }

    @Test
    fun `any estimated item shows the estimated tag`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail =
                        mealLogDetail(
                            listOf(usdaItem(estimated = false, source = "USDA"), usdaItem(estimated = true, source = "USDA")),
                        ),
                    goalsResponse = goalsResponse(),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"))
            vm.readyJob.join()

            val state = vm.uiState.value as MealDetailUiState.Loaded
            assertEquals(MealDetailThirdTag.Estimated, state.thirdTag)
        }

    @Test
    fun `neither all-USDA nor estimated shows no third tag`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem(estimated = false, source = "estimate"))),
                    goalsResponse = goalsResponse(),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"))
            vm.readyJob.join()

            val state = vm.uiState.value as MealDetailUiState.Loaded
            assertEquals(MealDetailThirdTag.None, state.thirdTag)
        }

    @Test
    fun `status is FitsBudget when under the daily goal`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(kcalGoal = 1900.0),
                    todayResponse = TodayResponse(kcal = 1400.0, proteinG = 0.0, carbsG = 0.0, fatG = 0.0, fiberG = 0.0, nMeals = 1),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"))
            vm.readyJob.join()

            val state = vm.uiState.value as MealDetailUiState.Loaded
            assertTrue(state.status is MealDetailStatus.FitsBudget)
            assertEquals("500", (state.status as MealDetailStatus.FitsBudget).kcalRemaining)
        }

    @Test
    fun `status is OverBudget when over the daily goal`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(kcalGoal = 1900.0),
                    todayResponse = TodayResponse(kcal = 2100.0, proteinG = 0.0, carbsG = 0.0, fatG = 0.0, fiberG = 0.0, nMeals = 1),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"))
            vm.readyJob.join()

            val state = vm.uiState.value as MealDetailUiState.Loaded
            assertTrue(state.status is MealDetailStatus.OverBudget)
            assertEquals("200", (state.status as MealDetailStatus.OverBudget).kcalOver)
        }

    @Test
    fun `status kcal values use a locale thousands separator above 999`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(kcalGoal = 4000.0),
                    todayResponse = TodayResponse(kcal = 1989.0, proteinG = 0.0, carbsG = 0.0, fatG = 0.0, fiberG = 0.0, nMeals = 1),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"), clock = clockAtHour(13))
            vm.readyJob.join()

            val state = vm.uiState.value as MealDetailUiState.Loaded
            assertEquals("2,011", (state.status as MealDetailStatus.FitsBudget).kcalRemaining)
        }

    @Test
    fun `coach note skips the protein-source line for a single-item meal`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem(estimated = false))),
                    goalsResponse = goalsResponse(),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"), clock = clockAtHour(13))
            vm.readyJob.join()

            val state = vm.uiState.value as MealDetailUiState.Loaded
            assertEquals(MealDetailCoachNote.None, state.coachNote)
        }

    @Test
    fun `coach note names the protein source for a multi-item meal`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail =
                        mealLogDetail(
                            listOf(usdaItem(foodName = "Rice", proteinG = 4.0), usdaItem(foodName = "Chicken", proteinG = 30.0)),
                        ),
                    goalsResponse = goalsResponse(),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"), clock = clockAtHour(13))
            vm.readyJob.join()

            val state = vm.uiState.value as MealDetailUiState.Loaded
            assertTrue(state.coachNote is MealDetailCoachNote.ProteinSource)
            assertEquals("Chicken", (state.coachNote as MealDetailCoachNote.ProteinSource).itemName)
        }

    @Test
    fun `status is Logged in mindful mode with no kcal goal`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(kcalGoal = null, trackingMode = "mindful"),
                    todayResponse = TodayResponse(kcal = 800.0, proteinG = 0.0, carbsG = 0.0, fatG = 0.0, fiberG = 0.0, nMeals = 1),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"))
            vm.readyJob.join()

            val state = vm.uiState.value as MealDetailUiState.Loaded
            assertEquals(MealDetailStatus.Logged, state.status)
        }

    @Test
    fun `log-again in logged mode builds a ConfirmationCard and calls confirmCard once`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"), clock = clockAtHour(13))
            vm.readyJob.join()

            vm.openSheet()
            vm.selectSheetMealType("dinner")
            vm.selectSheetPortion(2.0)
            vm.confirmSheet()

            assertEquals(1, api.logItemsCalls.size)
            val request = api.logItemsCalls[0]
            assertEquals("dinner", request.mealType)
            assertEquals(2.0, request.portion, 0.0)
            assertEquals(1, request.items.size)
            assertEquals("Chicken, broiler or fryers, breast, cooked, grilled", request.items[0].foodName)
        }

    @Test
    fun `delete in logged mode calls MealsRepository delete and signals a pop`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(),
                )
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"))
            vm.readyJob.join()

            var deleted = false
            val job =
                GlobalScope.launch(Dispatchers.Unconfined) {
                    vm.events.collect { event -> if (event is MealDetailEvent.Deleted) deleted = true }
                }

            vm.delete()

            assertEquals(listOf("meal_1"), api.deleteMealLogCalls)
            assertTrue(deleted)
            job.cancel()
        }

    @Test
    fun `USDA verified tag renders when ItemDto source is populated directly instead of extras`() =
        runBlockingTest {
            val usdaDirect =
                ItemDto(
                    foodName = "Chicken breast",
                    qtyG = 150.0,
                    kcal = 240.0,
                    proteinG = 45.0,
                    carbsG = 0.0,
                    fatG = 5.0,
                    fiberG = 0.0,
                    fdcId = 171477L,
                    estimated = false,
                    extras = JsonObject(emptyMap()),
                    source = "USDA",
                )
            val usdaLocalDirect = usdaDirect.copy(foodName = "Brown rice", source = "usda_local")
            val loggedApi =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaDirect, usdaLocalDirect)),
                    goalsResponse = goalsResponse(),
                )
            val loggedVm = buildViewModel(loggedApi, mapOf("mealId" to "meal_1"))
            loggedVm.readyJob.join()
            assertEquals(
                MealDetailThirdTag.UsdaVerified,
                (loggedVm.uiState.value as MealDetailUiState.Loaded).thirdTag,
            )

            val myMealApi =
                FakeMealsyApi(
                    myMealDetail = myMealDetail(listOf(usdaLocalDirect)),
                    goalsResponse = goalsResponse(),
                )
            val myMealVm = buildViewModel(myMealApi, mapOf("id" to "saved_1"))
            myMealVm.readyJob.join()
            assertEquals(
                MealDetailThirdTag.UsdaVerified,
                (myMealVm.uiState.value as MealDetailUiState.Loaded).thirdTag,
            )
        }

    @Test
    fun `delete guards against concurrent double-taps and surfaces error on failure`() =
        runBlockingTest {
            val gate = CompletableDeferred<Unit>()
            val api =
                FakeMealsyApi(
                    mealLogDetail = mealLogDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(),
                )
            api.onDeleteMealLog = {
                gate.await()
                throw IOException("offline")
            }
            val vm = buildViewModel(api, mapOf("mealId" to "meal_1"))
            vm.readyJob.join()

            vm.delete()
            assertTrue((vm.uiState.value as MealDetailUiState.Loaded).deleting)
            // Second tap while in flight must be ignored.
            vm.delete()
            assertEquals(1, api.deleteMealLogCalls.size)

            gate.complete(Unit)
            val afterFail = vm.uiState.value as MealDetailUiState.Loaded
            assertFalse(afterFail.deleting)
            assertEquals(ErrorKind.Offline, afterFail.deleteError)

            // Retry after failure can now succeed and clears error.
            api.onDeleteMealLog = null
            vm.delete()
            assertEquals(2, api.deleteMealLogCalls.size)
            assertNull((vm.uiState.value as MealDetailUiState.Loaded).deleteError)
        }

    @Test
    fun `onCustomizedLogged emits Logged event for delayed toast path`() =
        runBlockingTest {
            val api =
                FakeMealsyApi(
                    myMealDetail = myMealDetail(listOf(usdaItem())),
                    goalsResponse = goalsResponse(),
                )
            val vm = buildViewModel(api, mapOf("id" to "saved_1"))
            vm.readyJob.join()

            var logged = false
            val job =
                GlobalScope.launch(Dispatchers.Unconfined) {
                    vm.events.collect { event -> if (event is MealDetailEvent.Logged) logged = true }
                }

            vm.onCustomizedLogged()

            assertTrue(logged)
            job.cancel()
        }
}

/** Small alias so tests read like the rest of the suite without a TestDispatcher (see [MyMealsViewModelTest]). */
private fun runBlockingTest(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = kotlinx.coroutines.runBlocking(block = block)
