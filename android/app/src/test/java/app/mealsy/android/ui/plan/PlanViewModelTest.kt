package app.mealsy.android.ui.plan

import app.cash.turbine.test
import app.mealsy.data.api.ApiModule
import app.mealsy.data.api.AppMetaResponse
import app.mealsy.data.api.CategoryStatDto
import app.mealsy.data.api.CoachingFeedbackRequest
import app.mealsy.data.api.DailyPlanItemDto
import app.mealsy.data.api.DailyPlanViewDto
import app.mealsy.data.api.DayTrendDto
import app.mealsy.data.api.FoodSearchResponseDto
import app.mealsy.data.api.GoalRequest
import app.mealsy.data.api.GoalsResponse
import app.mealsy.data.api.HabitCreateRequestDto
import app.mealsy.data.api.HabitHeatmapResponseDto
import app.mealsy.data.api.HabitHeatmapViewDto
import app.mealsy.data.api.HabitLogUpsertRequestDto
import app.mealsy.data.api.HabitLogViewDto
import app.mealsy.data.api.HabitPulseDto
import app.mealsy.data.api.HabitUpdateRequestDto
import app.mealsy.data.api.HabitViewDto
import app.mealsy.data.api.HeatmapCellDto
import app.mealsy.data.api.ItemDto
import app.mealsy.data.api.LogItemsRequest
import app.mealsy.data.api.LogItemsResponse
import app.mealsy.data.api.LogMyMealRequest
import app.mealsy.data.api.LogTurnRequest
import app.mealsy.data.api.LogTurnResponse
import app.mealsy.data.api.MealLogDetailDto
import app.mealsy.data.api.MealLogSummaryDto
import app.mealsy.data.api.MealsyApi
import app.mealsy.data.api.MyMealDetailDto
import app.mealsy.data.api.QuotaResponse
import app.mealsy.data.api.RegisterDeviceRequest
import app.mealsy.data.api.RoutineCreateRequestDto
import app.mealsy.data.api.RoutineUpdateRequestDto
import app.mealsy.data.api.RoutineViewDto
import app.mealsy.data.api.SaveMealRequest
import app.mealsy.data.api.SavedMealDto
import app.mealsy.data.api.TodayResponse
import app.mealsy.data.api.UpdateMealRequest
import app.mealsy.data.local.HabitCacheStore
import app.mealsy.data.repo.HabitsRepository
import app.mealsy.domain.HabitCategory
import app.mealsy.domain.HabitCellStateDomain
import app.mealsy.domain.HabitLogStatus
import app.mealsy.domain.ScheduleKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

private class FakeHabitCacheStore : HabitCacheStore {
    private val map = mutableMapOf<String, String>()

    override suspend fun read(key: String): String? = map[key]

    override suspend fun write(
        key: String,
        payloadJson: String,
    ) {
        map[key] = payloadJson
    }

    override suspend fun delete(key: String) {
        map.remove(key)
    }

    override suspend fun clearAll() {
        map.clear()
    }
}

private class FakeHabitsMealsyApi : MealsyApi {
    var planHandler: suspend (String?) -> DailyPlanViewDto = { date ->
        DailyPlanViewDto(
            date = date ?: "2026-12-14",
            timezone = "Europe/Berlin",
            items =
                listOf(
                    DailyPlanItemDto(habit = waterHabitDto, status = null),
                    DailyPlanItemDto(habit = walkHabitDto, status = "done"),
                ),
            completedCount = 1,
            skippedCount = 0,
            totalCount = 2,
        )
    }
    var heatmapHandler: suspend (Int) -> HabitHeatmapResponseDto = {
        HabitHeatmapResponseDto(
            habits =
                listOf(
                    HabitHeatmapViewDto(
                        habit = waterHabitDto,
                        rhythmLabel = "Daily · 5 of 7 this week",
                        pulse = HabitPulseDto(kind = "steady", message = "You are keeping this up well."),
                        cells =
                            listOf(
                                HeatmapCellDto("2026-12-13", "done"),
                                HeatmapCellDto("2026-12-14", "missed"),
                            ),
                    ),
                    HabitHeatmapViewDto(
                        habit = walkHabitDto,
                        rhythmLabel = "Every other day · On rhythm",
                        pulse = HabitPulseDto(kind = "building", message = "On rhythm this week."),
                        cells =
                            listOf(
                                HeatmapCellDto("2026-12-13", "rest"),
                                HeatmapCellDto("2026-12-14", "done"),
                            ),
                    ),
                ),
        )
    }
    var upsertLogHandler: suspend (String, String, HabitLogUpsertRequestDto) -> HabitLogViewDto =
        { habitId, logDate, body ->
            HabitLogViewDto(
                id = "log-$habitId-$logDate",
                habitId = habitId,
                logDate = logDate,
                status = body.status,
                source = "user",
                completedAt = "2026-12-14T08:00:00Z",
                updatedAt = "2026-12-14T08:00:00Z",
            )
        }
    var deleteLogHandler: suspend (String, String) -> Unit = { _, _ -> }
    var archiveHandler: suspend (String) -> Unit = { _ -> }
    var createHabitHandler: suspend (HabitCreateRequestDto) -> HabitViewDto = { req ->
        waterHabitDto.copy(
            id = "h-created",
            title = req.title,
            category = req.category,
            scheduleKind = req.scheduleKind,
            entryKind = req.entryKind,
            intervalDays = req.intervalDays,
            scheduledTime = req.scheduledTime,
        )
    }
    var updateHabitHandler: suspend (String, HabitUpdateRequestDto) -> HabitViewDto = { id, req ->
        waterHabitDto.copy(
            id = id,
            title = req.title ?: waterHabitDto.title,
            scheduledTime = if (req.clearScheduledTime) null else req.scheduledTime ?: waterHabitDto.scheduledTime,
        )
    }

    val createdRequests = mutableListOf<HabitCreateRequestDto>()
    val updatedRequests = mutableListOf<Pair<String, HabitUpdateRequestDto>>()
    val skippedStatuses = mutableListOf<Pair<String, String>>()
    val archivedIds = mutableListOf<String>()

    override suspend fun habitPlan(date: String?): DailyPlanViewDto = planHandler(date)

    override suspend fun habitsHeatmap(
        days: Int,
        weeks: Int?,
        includeOnce: Boolean,
    ): HabitHeatmapResponseDto = heatmapHandler(days)

    override suspend fun listHabits(includeArchived: Boolean): List<HabitViewDto> = listOf(waterHabitDto, walkHabitDto)

    override suspend fun createHabit(body: HabitCreateRequestDto): HabitViewDto {
        createdRequests += body
        return createHabitHandler(body)
    }

    override suspend fun updateHabit(
        habitId: String,
        body: HabitUpdateRequestDto,
    ): HabitViewDto {
        updatedRequests += habitId to body
        return updateHabitHandler(habitId, body)
    }

    override suspend fun archiveHabit(habitId: String) {
        archivedIds += habitId
        archiveHandler(habitId)
    }

    override suspend fun upsertHabitLog(
        habitId: String,
        logDate: String,
        body: HabitLogUpsertRequestDto,
    ): HabitLogViewDto {
        if (body.status == "skipped") skippedStatuses += habitId to logDate
        return upsertLogHandler(habitId, logDate, body)
    }

    override suspend fun deleteHabitLog(
        habitId: String,
        logDate: String,
    ) {
        deleteLogHandler(habitId, logDate)
    }

    override suspend fun listRoutines(includeArchived: Boolean): List<RoutineViewDto> = emptyList()

    override suspend fun createRoutine(body: RoutineCreateRequestDto): RoutineViewDto = notUsed()

    override suspend fun updateRoutine(
        routineId: String,
        body: RoutineUpdateRequestDto,
    ): RoutineViewDto = notUsed()

    override suspend fun logTurn(body: LogTurnRequest): LogTurnResponse = notUsed()

    override suspend fun pending(id: String): LogTurnResponse = notUsed()

    override suspend fun logItems(body: LogItemsRequest): LogItemsResponse = notUsed()

    override suspend fun searchFoods(
        q: String,
        qtyG: Double,
        limit: Int,
    ): FoodSearchResponseDto = notUsed()

    override suspend fun getFood(
        fdcId: Long,
        qtyG: Double,
    ): ItemDto = notUsed()

    override suspend fun today(): TodayResponse = notUsed()

    override suspend fun goals(): GoalsResponse = notUsed()

    override suspend fun createGoals(body: GoalRequest): GoalsResponse = notUsed()

    override suspend fun updateGoals(body: GoalRequest): GoalsResponse = notUsed()

    override suspend fun quota(): QuotaResponse = notUsed()

    override suspend fun registerDevice(body: RegisterDeviceRequest): Unit = notUsed()

    override suspend fun deleteDevice(token: String): Unit = notUsed()

    override suspend fun appMeta(): AppMetaResponse = notUsed()

    override suspend fun trends(days: Int): List<DayTrendDto> = notUsed()

    override suspend fun categories(days: Int): List<CategoryStatDto> = notUsed()

    override suspend fun myMeals(): List<SavedMealDto> = notUsed()

    override suspend fun myMeal(id: String): MyMealDetailDto = notUsed()

    override suspend fun saveMeal(body: SaveMealRequest): SavedMealDto = notUsed()

    override suspend fun updateMyMeal(
        id: String,
        body: UpdateMealRequest,
    ): MyMealDetailDto = notUsed()

    override suspend fun logMyMeal(
        id: String,
        body: LogMyMealRequest,
    ): LogItemsResponse = notUsed()

    override suspend fun deleteMyMeal(id: String): Unit = notUsed()

    override suspend fun listMealLogs(
        date: String?,
        mealType: String?,
    ): List<MealLogSummaryDto> = notUsed()

    override suspend fun mealLog(id: String): MealLogDetailDto = notUsed()

    override suspend fun deleteMealLog(id: String): Unit = notUsed()

    override suspend fun deleteAccount(): Unit = notUsed()

    override suspend fun coachingFeedback(
        id: String,
        body: CoachingFeedbackRequest,
    ): Unit = notUsed()

    private fun <T> notUsed(): T = error("not used in PlanViewModelTest")

    companion object {
        val waterHabitDto =
            HabitViewDto(
                id = "h-water",
                entryKind = "habit",
                title = "Morning water",
                category = "hydration",
                scheduleKind = "daily",
                scheduleLabel = "Daily · 07:00",
                scheduledTime = "07:00:00",
                source = "user",
                activeFrom = "2026-12-01",
                sortOrder = 0,
            )

        val walkHabitDto =
            HabitViewDto(
                id = "h-walk",
                entryKind = "habit",
                title = "Evening walk",
                category = "movement",
                scheduleKind = "every_n_days",
                scheduleLabel = "Every other day · 19:30",
                intervalDays = 2,
                scheduledTime = "19:30:00",
                source = "user",
                activeFrom = "2026-12-01",
                sortOrder = 1,
            )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlanViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val fixedToday = LocalDate.of(2026, 12, 14)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildViewModel(
        api: FakeHabitsMealsyApi = FakeHabitsMealsyApi(),
        cacheStore: FakeHabitCacheStore = FakeHabitCacheStore(),
    ): Pair<PlanViewModel, HabitsRepository> {
        val repo = HabitsRepository(api, cacheStore, ApiModule.provideJson())
        val vm = PlanViewModel(repo, todayProvider = { fixedToday })
        return vm to repo
    }

    @Test
    fun `optimistic toggle flips completion immediately before network resolves`() =
        runTest {
            val api = FakeHabitsMealsyApi()
            val gate = CompletableDeferred<HabitLogViewDto>()
            api.upsertLogHandler = { _, _, _ -> gate.await() }

            val (vm, _) = buildViewModel(api)
            advanceUntilIdle()

            assertEquals(1, vm.uiState.value.plan?.completedCount)

            vm.toggleHabit("h-water", currentlyDone = false)
            // Advance just enough for coroutine to enter toggleHabitDone and suspend on gate.
            testScheduler.runCurrent()

            val midPlan = vm.uiState.value.plan!!
            assertEquals(2, midPlan.completedCount)
            assertTrue(midPlan.items.first { it.habit.id == "h-water" }.isDone)

            gate.complete(
                HabitLogViewDto(
                    id = "log-1",
                    habitId = "h-water",
                    logDate = "2026-12-14",
                    status = "done",
                    source = "user",
                    completedAt = "2026-12-14T08:00:00Z",
                    updatedAt = "2026-12-14T08:00:00Z",
                ),
            )
            advanceUntilIdle()
            assertEquals(2, vm.uiState.value.plan?.completedCount)
        }

    @Test
    fun `optimistic toggle rolls back on network error and emits ToggleFailed toast`() =
        runTest {
            val api = FakeHabitsMealsyApi()
            api.upsertLogHandler = { _, _, _ -> throw IOException("offline") }

            val (vm, _) = buildViewModel(api)
            advanceUntilIdle()

            vm.toasts.test {
                vm.toggleHabit("h-water", currentlyDone = false)
                advanceUntilIdle()

                assertEquals(PlanToast.ToggleFailed, awaitItem())
            }

            val reverted = vm.uiState.value.plan!!
            assertEquals(1, reverted.completedCount)
            assertNull(reverted.items.first { it.habit.id == "h-water" }.status)
            val waterCell =
                vm.uiState.value.heatmaps!!
                    .first { it.habit.id == "h-water" }
                    .cells
                    .last()
            assertEquals(HabitCellStateDomain.Missed, waterCell.state)
        }

    @Test
    fun `skipFromActionSheet marks skipped and emits HabitSkipped toast`() =
        runTest {
            val api = FakeHabitsMealsyApi()
            val (vm, _) = buildViewModel(api)
            advanceUntilIdle()

            val water = vm.uiState.value.plan!!.items.first().habit
            vm.openActionSheet(water)
            testScheduler.runCurrent()
            assertNotNull(vm.uiState.value.actionSheetTarget)

            vm.toasts.test {
                vm.skipFromActionSheet()
                advanceUntilIdle()

                assertEquals(PlanToast.HabitSkipped, awaitItem())
            }

            assertNull(vm.uiState.value.actionSheetTarget)
            assertEquals(listOf("h-water" to "2026-12-14"), api.skippedStatuses)
            val item = vm.uiState.value.plan!!.items.first { it.habit.id == "h-water" }
            assertEquals(HabitLogStatus.Skipped, item.status)
        }

    @Test
    fun `pauseHabit removes habit from plan and heatmaps and emits HabitPaused`() =
        runTest {
            val api = FakeHabitsMealsyApi()
            val (vm, _) = buildViewModel(api)
            advanceUntilIdle()

            vm.toasts.test {
                vm.pauseHabit("h-walk")
                advanceUntilIdle()

                assertEquals(PlanToast.HabitPaused, awaitItem())
            }

            assertEquals(listOf("h-walk"), api.archivedIds)
            assertFalse(vm.uiState.value.plan!!.items.any { it.habit.id == "h-walk" })
            assertFalse(vm.uiState.value.heatmaps!!.any { it.habit.id == "h-walk" })
        }

    @Test
    fun `tab switch to Habits renders cached heatmaps immediately with no loading spinner`() =
        runTest {
            val api = FakeHabitsMealsyApi()
            val (vm, _) = buildViewModel(api)
            advanceUntilIdle()

            vm.selectTab(PlanTab.Habits)
            testScheduler.runCurrent()
            assertEquals(PlanTab.Habits, vm.uiState.value.tab)
            assertFalse(vm.uiState.value.heatmapsLoading)
            assertEquals(2, vm.uiState.value.heatmaps?.size)
        }

    @Test
    fun `editor validates blank title and saves alternate-day habit cleanly`() =
        runTest {
            val api = FakeHabitsMealsyApi()
            val (vm, _) = buildViewModel(api)
            advanceUntilIdle()

            vm.openCreateEditor()
            vm.saveEditor()
            testScheduler.runCurrent()
            assertEquals(HabitEditorError.TitleBlank, vm.uiState.value.editorState?.error)

            vm.updateEditor {
                it.copy(
                    title = "Stretch 10 min",
                    category = HabitCategory.Movement,
                    scheduleKind = ScheduleKind.EveryNDays,
                    intervalDays = 2,
                    scheduledTime = "08:15",
                )
            }

            vm.toasts.test {
                vm.saveEditor()
                advanceUntilIdle()

                assertEquals(PlanToast.HabitSaved, awaitItem())
            }

            assertNull(vm.uiState.value.editorState)
            assertEquals(1, api.createdRequests.size)
            val req = api.createdRequests.first()
            assertEquals("Stretch 10 min", req.title)
            assertEquals("movement", req.category)
            assertEquals("every_n_days", req.scheduleKind)
            assertEquals(2, req.intervalDays)
            assertEquals("08:15", req.scheduledTime)
        }

    @Test
    fun `saveTimeChange clears time with explicit clearScheduledTime flag`() =
        runTest {
            val api = FakeHabitsMealsyApi()
            val (vm, _) = buildViewModel(api)
            advanceUntilIdle()

            vm.toasts.test {
                vm.saveTimeChange("h-water", null)
                advanceUntilIdle()

                assertEquals(PlanToast.TimeUpdated, awaitItem())
            }

            assertEquals(1, api.updatedRequests.size)
            val (id, req) = api.updatedRequests.first()
            assertEquals("h-water", id)
            assertTrue(req.clearScheduledTime)
            assertNull(req.scheduledTime)
        }
}
