package app.mealsy.data.api

import app.mealsy.domain.PatchValue
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies [UpdateSymptomRequestSerializer] produces all three wire shapes
 * required by `PATCH /symptoms/{symptom_id}` under the app's `explicitNulls = false`
 * [Json] config: absent keys are omitted, cleared keys emit explicit `null`,
 * and set keys emit their encoded value.
 */
class UpdateSymptomRequestSerializationTest {
    private val json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

    @Test
    fun `absent severity is omitted from the wire`() {
        val encoded =
            json.encodeToString(
                UpdateSymptomRequest.serializer(),
                UpdateSymptomRequest(severity = PatchValue.Absent),
            )

        assertFalse(encoded.contains("severity"))
    }

    @Test
    fun `cleared severity emits explicit null`() {
        val encoded =
            json.encodeToString(
                UpdateSymptomRequest.serializer(),
                UpdateSymptomRequest(severity = PatchValue.Clear),
            )

        assertTrue(encoded.contains("\"severity\":null"))
    }

    @Test
    fun `set severity emits value`() {
        val encoded =
            json.encodeToString(
                UpdateSymptomRequest.serializer(),
                UpdateSymptomRequest(severity = PatchValue.Set(6)),
            )

        assertEquals("{\"severity\":6}", encoded)
    }

    @Test
    fun `all absent request encodes to empty object`() {
        val encoded =
            json.encodeToString(
                UpdateSymptomRequest.serializer(),
                UpdateSymptomRequest(),
            )

        assertEquals("{}", encoded)
    }

    @Test
    fun `cleared note, absent duration, and set severity serialize independently`() {
        val encoded =
            json.encodeToString(
                UpdateSymptomRequest.serializer(),
                UpdateSymptomRequest(
                    note = PatchValue.Clear,
                    durationMin = PatchValue.Absent,
                    severity = PatchValue.Set(3),
                ),
            )

        assertTrue(encoded.contains("\"note\":null"))
        assertFalse(encoded.contains("duration_min"))
        assertTrue(encoded.contains("\"severity\":3"))
    }

    @Test
    fun `set label and logged_at_time serialize under wire keys`() {
        val encoded =
            json.encodeToString(
                UpdateSymptomRequest.serializer(),
                UpdateSymptomRequest(
                    label = PatchValue.Set("Brain fog"),
                    loggedAtTime = PatchValue.Set("14:30"),
                ),
            )

        assertTrue(encoded.contains("\"label\":\"Brain fog\""))
        assertTrue(encoded.contains("\"logged_at_time\":\"14:30\""))
    }

    @Test
    fun `set and cleared body_sites serialize as array or explicit null`() {
        val setEncoded =
            json.encodeToString(
                UpdateSymptomRequest.serializer(),
                UpdateSymptomRequest(
                    bodySites = PatchValue.Set(listOf(BodySiteDto(BodyRegionDto.HEAD, BodySideDto.LEFT))),
                ),
            )
        val clearEncoded =
            json.encodeToString(
                UpdateSymptomRequest.serializer(),
                UpdateSymptomRequest(bodySites = PatchValue.Clear),
            )

        assertEquals("{\"body_sites\":[{\"region\":\"head\",\"side\":\"left\"}]}", setEncoded)
        assertEquals("{\"body_sites\":null}", clearEncoded)
    }
}
