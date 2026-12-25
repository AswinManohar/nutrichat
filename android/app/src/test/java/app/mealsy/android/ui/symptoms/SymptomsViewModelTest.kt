package app.mealsy.android.ui.symptoms

import androidx.lifecycle.ViewModel
import app.mealsy.android.testutil.StubMealsyApi
import app.mealsy.android.ui.common.ErrorKind
import app.mealsy.data.api.CreateSymptomRequest
import app.mealsy.data.api.SeverityBandDto
import app.mealsy.data.api.SymptomLogDto
import app.mealsy.data.api.SymptomSuggestionItemDto
import app.mealsy.data.api.SymptomSuggestionsDto
import app.mealsy.data.api.UpdateSymptomRequest
import app.mealsy.data.repo.SymptomsRepository
import app.mealsy.domain.BodyRegion
import app.mealsy.domain.BodySide
import app.mealsy.domain.BodySite
import app.mealsy.domain.NewSymptomLog
import app.mealsy.domain.PatchValue
import app.mealsy.domain.SymptomLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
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
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

private class FakeSymptomsApi(
    var rows: List<SymptomLogDto> = emptyList(),
    var suggestionsDto: SymptomSuggestionsDto =
        SymptomSuggestionsDto(
            recent = listOf(SymptomSuggestionItemDto("bloating", "Bloating")),
            catalog = mapOf("General" to listOf(SymptomSuggestionItemDto("headache", "Headache"))),
            severityBands =
                listOf(
                    SeverityBandDto("mild", 1, 3),
                    SeverityBandDto("moderate", 4, 6),
                    SeverityBandDto("severe", 7, 10),
                ),
        ),
    var throwOnList: Throwable? = null,
    var throwOnCreate: Throwable? = null,
    var throwOnUpdate: Throwable? = null,
    var throwOnDelete: Throwable? = null,
) : StubMealsyApi() {
    val deletedIds = mutableListOf<String>()
    var deleteCallCount = 0
    var listCallCount = 0
    var listStarted: CompletableDeferred<Unit>? = null
    var listGate: CompletableDeferred<Unit>? = null
    var deleteStarted: CompletableDeferred<Unit>? = null
    var deleteGate: CompletableDeferred<Unit>? = null
    var suggestionsGate: CompletableDeferred<Unit>? = null
    var lastCreate: CreateSymptomRequest? = null
    var lastUpdate: Pair<String, UpdateSymptomRequest>? = null

    override suspend fun listSymptoms(
        start: String?,
        end: String?,
    ): List<SymptomLogDto> {
        if (start == null && end == null) {
            listCallCount++
            listStarted?.complete(Unit)
            listGate?.await()
        }
        throwOnList?.let { throw it }
        return rows
    }

    override suspend fun symptomSuggestions(): SymptomSuggestionsDto {
        suggestionsGate?.await()
        return suggestionsDto
    }

    override suspend fun createSymptom(body: CreateSymptomRequest): SymptomLogDto {
        throwOnCreate?.let { throw it }
        lastCreate = body
        return SymptomLogDto(
            symptomId = "sym-new",
            symptomSlug = body.label.lowercase().replace(" ", "_"),
            label = body.label,
            severity = body.severity,
            severityBand =
                body.severity?.let {
                    when {
                        it <= 3 -> "mild"
                        it <= 6 -> "moderate"
                        else -> "severe"
                    }
                },
            loggedOn = body.loggedOn ?: "2026-12-25",
            loggedAtTime = body.loggedAtTime,
            durationMin = body.durationMin,
            bodySites = body.bodySites.orEmpty(),
            note = body.note,
            source = "app",
        )
    }

    override suspend fun updateSymptom(
        symptomId: String,
        body: UpdateSymptomRequest,
    ): SymptomLogDto {
        throwOnUpdate?.let { throw it }
        lastUpdate = symptomId to body
        val base = rows.first { it.symptomId == symptomId }
        val newSeverity =
            when (val sev = body.severity) {
                PatchValue.Absent -> base.severity
                PatchValue.Clear -> null
                is PatchValue.Set -> sev.value
            }
        return base.copy(
            severity = newSeverity,
            severityBand =
                newSeverity?.let {
                    when {
                        it <= 3 -> "mild"
                        it <= 6 -> "moderate"
                        else -> "severe"
                    }
                },
        )
    }

    override suspend fun deleteSymptom(symptomId: String) {
        deleteCallCount++
        deleteStarted?.complete(Unit)
        deleteGate?.await()
        throwOnDelete?.let { throw it }
        deletedIds.add(symptomId)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SymptomsViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val fixedClock = Clock.fixed(Instant.parse("2026-12-25T12:35:00Z"), ZoneOffset.UTC)

    private val coachRow =
        SymptomLogDto(
            symptomId = "sym-1",
            symptomSlug = "headache",
            label = "Headache",
            severity = null,
            severityBand = null,
            loggedOn = "2026-12-25",
            loggedAtTime = "12:10:00",
            durationMin = null,
            bodySites = emptyList(),
            note = null,
            source = "coach",
        )

    private val olderRow =
        SymptomLogDto(
            symptomId = "sym-2",
            symptomSlug = "bloating",
            label = "Bloating",
            severity = 6,
            severityBand = "moderate",
            loggedOn = "2026-12-24",
            loggedAtTime = "20:00:00",
            durationMin = 45,
            bodySites = emptyList(),
            note = null,
            source = "app",
        )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        symptomUndoWindowMs = 200L
    }

    @After
    fun tearDown() {
        symptomUndoWindowMs = 4_000L
        Dispatchers.resetMain()
    }

    private fun buildVm(
        api: FakeSymptomsApi,
        repository: SymptomsRepository = SymptomsRepository(api, fixedClock),
        appScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher),
    ): SymptomsViewModel =
        SymptomsViewModel(
            repository = repository,
            appScope = appScope,
            clock = fixedClock,
        )

    private fun invokeOnCleared(vm: SymptomsViewModel) {
        val method = ViewModel::class.java.getDeclaredMethod("onCleared")
        method.isAccessible = true
        method.invoke(vm)
    }

    @Test
    fun `initial load populates today and recent groups and suggestions`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow, olderRow))
            val vm = buildVm(api)
            advanceUntilIdle()

            val state = vm.uiState.value
            assertFalse(state.loading)
            assertNull(state.error)
            assertEquals(listOf("sym-1"), state.todayLogs.map { it.symptomId })
            assertEquals(listOf("sym-2"), state.recentLogs.map { it.symptomId })
            assertEquals(1, state.todayUnratedCount)
            assertEquals(3, state.suggestions?.severityBands?.size)
        }

    @Test
    fun `offline load surfaces Offline ErrorKind and retry recovers`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow), throwOnList = IOException("offline"))
            val vm = buildVm(api)
            advanceUntilIdle()

            assertEquals(ErrorKind.Offline, vm.uiState.value.error)

            api.throwOnList = null
            vm.retry()
            advanceUntilIdle()

            assertNull(vm.uiState.value.error)
            assertEquals(1, vm.uiState.value.logs.size)
        }

    @Test
    fun `selectDate toggles filter on and off`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow, olderRow))
            val vm = buildVm(api)
            advanceUntilIdle()

            val yesterday = LocalDate.of(2026, 12, 24)
            vm.selectDate(yesterday)
            assertEquals(yesterday, vm.uiState.value.selectedDate)
            assertEquals(listOf("sym-2"), vm.uiState.value.selectedDayLogs.map { it.symptomId })

            vm.selectDate(yesterday)
            assertNull(vm.uiState.value.selectedDate)
        }

    @Test
    fun `createSymptom prepends created row and rejects blank label`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(olderRow))
            val vm = buildVm(api)
            advanceUntilIdle()

            vm.createSymptom(NewSymptomLog(label = "   "))
            assertEquals(SymptomSaveError.BlankLabel, vm.uiState.value.saveError)

            var succeeded = false
            vm.createSymptom(
                NewSymptomLog(label = "Acid reflux", severity = 8, loggedOn = LocalDate.of(2026, 12, 25)),
                onSuccess = { succeeded = true },
            )
            advanceUntilIdle()

            assertTrue(succeeded)
            assertEquals("sym-new", vm.uiState.value.logs.first().symptomId)
            assertEquals(SymptomToast.Saved, vm.uiState.value.toast)
        }

    @Test
    fun `rateSymptom patches severity and updates row band`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow))
            val vm = buildVm(api)
            advanceUntilIdle()

            var succeeded = false
            vm.rateSymptom("sym-1", 8) { succeeded = true }
            advanceUntilIdle()

            assertTrue(succeeded)
            val updated = vm.uiState.value.logs.single()
            assertEquals(8, updated.severity)
            assertEquals("severe", updated.severityBand)
            assertEquals(SymptomToast.Rated, vm.uiState.value.toast)
        }

    @Test
    fun `deleteWithUndo restores row when undone inside window`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow))
            val vm = buildVm(api)
            advanceUntilIdle()

            val target = vm.uiState.value.logs.single()
            vm.deleteWithUndo(target)
            assertTrue(vm.uiState.value.visibleLogs.isEmpty())

            advanceTimeBy(100L)
            vm.undoDelete("sym-1")
            advanceTimeBy(300L)
            advanceUntilIdle()

            assertTrue(api.deletedIds.isEmpty())
            assertEquals(1, vm.uiState.value.visibleLogs.size)
            assertNull(vm.uiState.value.undoBanner)
        }

    @Test
    fun `deleteWithUndo commits DELETE after window elapses`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow))
            val vm = buildVm(api)
            advanceUntilIdle()

            vm.deleteWithUndo(vm.uiState.value.logs.single())
            advanceTimeBy(300L)
            advanceUntilIdle()

            assertEquals(listOf("sym-1"), api.deletedIds)
            assertTrue(vm.uiState.value.logs.isEmpty())
        }

    @Test
    fun `onCleared skips DELETE when cacheEpoch changed after deleteWithUndo`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow))
            val repo = SymptomsRepository(api, fixedClock)
            val vm = buildVm(api, repository = repo)
            advanceUntilIdle()

            vm.deleteWithUndo(vm.uiState.value.logs.single())
            advanceTimeBy(50L)
            repo.clearCache()
            invokeOnCleared(vm)
            advanceUntilIdle()

            assertEquals(0, api.deleteCallCount)
            assertTrue(api.deletedIds.isEmpty())
        }

    @Test
    fun `onCleared does not launch duplicate DELETE when delete is already in flight`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow))
            api.deleteStarted = CompletableDeferred()
            api.deleteGate = CompletableDeferred()
            val vm = buildVm(api)
            advanceUntilIdle()

            vm.deleteWithUndo(vm.uiState.value.logs.single())
            advanceTimeBy(symptomUndoWindowMs + 10L)
            runCurrent()

            assertTrue(api.deleteStarted!!.isCompleted)
            assertEquals(1, api.deleteCallCount)

            invokeOnCleared(vm)
            api.deleteGate!!.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, api.deleteCallCount)
            assertEquals(listOf("sym-1"), api.deletedIds)
            assertTrue(vm.uiState.value.logs.isEmpty())
        }

    @Test
    fun `stale load completing after delete cannot resurrect deleted row`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow, olderRow))
            val vm = buildVm(api)
            advanceUntilIdle()

            api.listStarted = CompletableDeferred()
            api.listGate = CompletableDeferred()
            vm.refresh()
            runCurrent()
            assertTrue(api.listStarted!!.isCompleted)

            vm.deleteWithUndo(vm.uiState.value.logs.first { it.symptomId == "sym-1" })
            advanceTimeBy(symptomUndoWindowMs + 10L)
            runCurrent()
            assertEquals(listOf("sym-2"), vm.uiState.value.logs.map { it.symptomId })

            api.listGate!!.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("sym-2"), vm.uiState.value.logs.map { it.symptomId })
        }

    @Test
    fun `failed DELETE restores row visibility and sets DeleteFailed toast`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow))
            val vm = buildVm(api)
            advanceUntilIdle()

            api.throwOnDelete = IOException("boom")
            vm.deleteWithUndo(vm.uiState.value.logs.single())
            advanceTimeBy(symptomUndoWindowMs + 10L)
            advanceUntilIdle()

            assertEquals(listOf("sym-1"), vm.uiState.value.visibleLogs.map { it.symptomId })
            assertNull(vm.uiState.value.undoBanner)
            assertEquals(SymptomToast.DeleteFailed, vm.uiState.value.toast)
        }

    @Test
    fun `refresh skips duplicate fetch while initial load is in flight`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(coachRow))
            api.listGate = CompletableDeferred()
            val vm = buildVm(api)
            runCurrent()

            vm.refresh()
            runCurrent()
            assertEquals(1, api.listCallCount)

            api.listGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, api.listCallCount)
        }

    @Test
    fun `todayUnratedCount counts only coach-logged unrated entries`() =
        runTest(dispatcher) {
            val appUnrated = coachRow.copy(symptomId = "sym-3", source = "app")
            val api = FakeSymptomsApi(rows = listOf(coachRow, appUnrated))
            val vm = buildVm(api)
            advanceUntilIdle()

            assertEquals(2, vm.uiState.value.todayLogs.size)
            assertEquals(1, vm.uiState.value.todayUnratedCount)
        }

    @Test
    fun `createSymptom keeps existing suggestions in state while refetching`() =
        runTest(dispatcher) {
            val api = FakeSymptomsApi(rows = listOf(olderRow))
            val vm = buildVm(api)
            advanceUntilIdle()
            assertNotNull(vm.uiState.value.suggestions)

            api.suggestionsGate = CompletableDeferred()
            vm.createSymptom(
                NewSymptomLog(label = "Reflux", severity = 5, loggedOn = LocalDate.of(2026, 12, 25)),
            )
            runCurrent()

            assertNotNull(vm.uiState.value.suggestions)
            api.suggestionsGate!!.complete(Unit)
            advanceUntilIdle()
            assertNotNull(vm.uiState.value.suggestions)
        }

    @Test
    fun `buildSymptomUpdate preserves unrated severity and multi-site bodySites when untouched`() {
        val original =
            SymptomLog(
                symptomId = "sym-1",
                symptomSlug = "headache",
                label = "Headache",
                severity = null,
                severityBand = null,
                loggedOn = LocalDate.of(2026, 12, 25),
                loggedAtTime = LocalTime.of(12, 10),
                durationMin = null,
                bodySites =
                    listOf(
                        BodySite(BodyRegion.Head, BodySide.Left),
                        BodySite(BodyRegion.Neck, BodySide.Center),
                    ),
                note = null,
                source = "coach",
            )

        val untouchedPatch =
            buildSymptomUpdate(
                original = original,
                label = "Headache",
                severity = 5,
                severityTouched = false,
                loggedOn = LocalDate.of(2026, 12, 25),
                loggedAtTime = LocalTime.of(12, 10),
                durationMin = null,
                bodySites = listOf(BodySite(BodyRegion.Head, BodySide.Left)),
                bodySitesTouched = false,
                note = "After coffee",
            )
        assertEquals(PatchValue.Absent, untouchedPatch.severity)
        assertEquals(PatchValue.Absent, untouchedPatch.bodySites)
        assertEquals(PatchValue.Set("After coffee"), untouchedPatch.note)

        val touchedPatch =
            buildSymptomUpdate(
                original = original,
                label = "Headache",
                severity = 5,
                severityTouched = true,
                loggedOn = LocalDate.of(2026, 12, 25),
                loggedAtTime = LocalTime.of(12, 10),
                durationMin = null,
                bodySites = emptyList(),
                bodySitesTouched = true,
                note = null,
            )
        assertEquals(PatchValue.Set(5), touchedPatch.severity)
        assertEquals(PatchValue.Clear, touchedPatch.bodySites)
    }
}
