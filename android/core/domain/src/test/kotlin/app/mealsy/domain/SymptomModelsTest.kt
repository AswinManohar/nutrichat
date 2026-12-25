package app.mealsy.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SymptomModelsTest {
    @Test
    fun `BodyRegion and BodySide map wire values and reject unknown ones`() {
        assertEquals(BodyRegion.UpperBack, BodyRegion.fromWire("upper_back"))
        assertEquals(BodyRegion.WholeBody, BodyRegion.fromWire("whole_body"))
        assertNull(BodyRegion.fromWire("unknown_region"))
        assertEquals(BodySide.Center, BodySide.fromWire("center"))
        assertEquals(BodySide.Left, BodySide.fromWire("left"))
        assertNull(BodySide.fromWire("diagonal"))
    }

    @Test
    fun `severityBandFor matches server-supplied inclusive ranges`() {
        val bands =
            listOf(
                SeverityBand("mild", min = 1, max = 3),
                SeverityBand("moderate", min = 4, max = 6),
                SeverityBand("severe", min = 7, max = 10),
            )

        assertNull(severityBandFor(null, bands))
        assertEquals("mild", severityBandFor(1, bands))
        assertEquals("mild", severityBandFor(3, bands))
        assertEquals("moderate", severityBandFor(4, bands))
        assertEquals("moderate", severityBandFor(6, bands))
        assertEquals("severe", severityBandFor(7, bands))
        assertEquals("severe", severityBandFor(10, bands))
        assertNull(severityBandFor(5, emptyList()))
    }

    @Test
    fun `isFromCoach reflects source field`() {
        val coach =
            SymptomLog(
                symptomId = "s-1",
                symptomSlug = "headache",
                label = "Headache",
                severity = null,
                severityBand = null,
                loggedOn = LocalDate.of(2026, 12, 25),
                loggedAtTime = null,
                durationMin = null,
                bodySites = emptyList(),
                note = null,
                source = "coach",
            )
        assertTrue(coach.isFromCoach)
        assertFalse(coach.copy(source = "app").isFromCoach)
    }
}
