package app.mealsy.android.testutil

import app.mealsy.data.api.AppMetaResponse
import app.mealsy.data.api.CategoryStatDto
import app.mealsy.data.api.CoachingFeedbackRequest
import app.mealsy.data.api.CreateSymptomRequest
import app.mealsy.data.api.DailyPlanViewDto
import app.mealsy.data.api.DayTrendDto
import app.mealsy.data.api.FoodSearchResponseDto
import app.mealsy.data.api.GoalRequest
import app.mealsy.data.api.GoalsResponse
import app.mealsy.data.api.HabitCreateRequestDto
import app.mealsy.data.api.HabitHeatmapResponseDto
import app.mealsy.data.api.HabitLogUpsertRequestDto
import app.mealsy.data.api.HabitLogViewDto
import app.mealsy.data.api.HabitUpdateRequestDto
import app.mealsy.data.api.HabitViewDto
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
import app.mealsy.data.api.SymptomLogDto
import app.mealsy.data.api.SymptomSuggestionsDto
import app.mealsy.data.api.TodayResponse
import app.mealsy.data.api.UpdateMealRequest
import app.mealsy.data.api.UpdateSymptomRequest

/**
 * Shared test base implementing every [MealsyApi] endpoint with an explicit
 * [UnsupportedOperationException] failure. Unit tests subclass [StubMealsyApi]
 * and override only the endpoints they exercise, so adding a new endpoint to
 * [MealsyApi] only requires updating this single file.
 */
open class StubMealsyApi : MealsyApi {
    protected fun unstubbed(method: String): Nothing =
        throw UnsupportedOperationException("$method is not stubbed in ${this::class.simpleName ?: "StubMealsyApi"}")

    override suspend fun logTurn(body: LogTurnRequest): LogTurnResponse = unstubbed("logTurn")

    override suspend fun pending(id: String): LogTurnResponse = unstubbed("pending")

    override suspend fun logItems(body: LogItemsRequest): LogItemsResponse = unstubbed("logItems")

    override suspend fun searchFoods(
        q: String,
        qtyG: Double,
        limit: Int,
    ): FoodSearchResponseDto = unstubbed("searchFoods")

    override suspend fun getFood(
        fdcId: Long,
        qtyG: Double,
    ): ItemDto = unstubbed("getFood")

    override suspend fun today(): TodayResponse = unstubbed("today")

    override suspend fun goals(): GoalsResponse = unstubbed("goals")

    override suspend fun createGoals(body: GoalRequest): GoalsResponse = unstubbed("createGoals")

    override suspend fun updateGoals(body: GoalRequest): GoalsResponse = unstubbed("updateGoals")

    override suspend fun quota(): QuotaResponse = unstubbed("quota")

    override suspend fun registerDevice(body: RegisterDeviceRequest): Unit = unstubbed("registerDevice")

    override suspend fun deleteDevice(token: String): Unit = unstubbed("deleteDevice")

    override suspend fun appMeta(): AppMetaResponse = unstubbed("appMeta")

    override suspend fun trends(days: Int): List<DayTrendDto> = unstubbed("trends")

    override suspend fun categories(days: Int): List<CategoryStatDto> = unstubbed("categories")

    override suspend fun myMeals(): List<SavedMealDto> = unstubbed("myMeals")

    override suspend fun myMeal(id: String): MyMealDetailDto = unstubbed("myMeal")

    override suspend fun saveMeal(body: SaveMealRequest): SavedMealDto = unstubbed("saveMeal")

    override suspend fun updateMyMeal(
        id: String,
        body: UpdateMealRequest,
    ): MyMealDetailDto = unstubbed("updateMyMeal")

    override suspend fun logMyMeal(
        id: String,
        body: LogMyMealRequest,
    ): LogItemsResponse = unstubbed("logMyMeal")

    override suspend fun deleteMyMeal(id: String): Unit = unstubbed("deleteMyMeal")

    override suspend fun listMealLogs(
        date: String?,
        mealType: String?,
    ): List<MealLogSummaryDto> = unstubbed("listMealLogs")

    override suspend fun mealLog(id: String): MealLogDetailDto = unstubbed("mealLog")

    override suspend fun deleteMealLog(id: String): Unit = unstubbed("deleteMealLog")

    override suspend fun deleteAccount(): Unit = unstubbed("deleteAccount")

    override suspend fun coachingFeedback(
        id: String,
        body: CoachingFeedbackRequest,
    ): Unit = unstubbed("coachingFeedback")

    override suspend fun habitPlan(date: String?): DailyPlanViewDto = unstubbed("habitPlan")

    override suspend fun habitsHeatmap(
        days: Int,
        weeks: Int?,
        includeOnce: Boolean,
    ): HabitHeatmapResponseDto = unstubbed("habitsHeatmap")

    override suspend fun listHabits(includeArchived: Boolean): List<HabitViewDto> = unstubbed("listHabits")

    override suspend fun createHabit(body: HabitCreateRequestDto): HabitViewDto = unstubbed("createHabit")

    override suspend fun updateHabit(
        habitId: String,
        body: HabitUpdateRequestDto,
    ): HabitViewDto = unstubbed("updateHabit")

    override suspend fun archiveHabit(habitId: String): Unit = unstubbed("archiveHabit")

    override suspend fun upsertHabitLog(
        habitId: String,
        logDate: String,
        body: HabitLogUpsertRequestDto,
    ): HabitLogViewDto = unstubbed("upsertHabitLog")

    override suspend fun deleteHabitLog(
        habitId: String,
        logDate: String,
    ): Unit = unstubbed("deleteHabitLog")

    override suspend fun listRoutines(includeArchived: Boolean): List<RoutineViewDto> = unstubbed("listRoutines")

    override suspend fun createRoutine(body: RoutineCreateRequestDto): RoutineViewDto = unstubbed("createRoutine")

    override suspend fun updateRoutine(
        routineId: String,
        body: RoutineUpdateRequestDto,
    ): RoutineViewDto = unstubbed("updateRoutine")

    override suspend fun createSymptom(body: CreateSymptomRequest): SymptomLogDto = unstubbed("createSymptom")

    override suspend fun listSymptoms(
        start: String?,
        end: String?,
    ): List<SymptomLogDto> = unstubbed("listSymptoms")

    override suspend fun symptomSuggestions(): SymptomSuggestionsDto = unstubbed("symptomSuggestions")

    override suspend fun updateSymptom(
        symptomId: String,
        body: UpdateSymptomRequest,
    ): SymptomLogDto = unstubbed("updateSymptom")

    override suspend fun deleteSymptom(symptomId: String): Unit = unstubbed("deleteSymptom")
}
