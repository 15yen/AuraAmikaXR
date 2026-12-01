package com.example.auraamikaxr.avatar

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarFramingTest {
    @Test
    fun defaultsToBustUpAndIncreasesBothFitLimitsForCloserPresets() {
        val bust = AvatarFraming.restore(null)
        val half = bust.withPreset(FramingPreset.HALF_BODY)
        val full = bust.withPreset(FramingPreset.FULL_BODY)
        assertEquals(FramingPreset.BUST_UP, bust.preset)
        assertTrue(bust.layout().heightFactor > half.layout().heightFactor)
        assertTrue(half.layout().heightFactor > full.layout().heightFactor)
        assertTrue(bust.layout().widthFactor > half.layout().widthFactor)
        assertTrue(half.layout().widthFactor > full.layout().widthFactor)
        assertEquals(0.85f, full.layout().heightFactor, 0.001f)
    }

    @Test
    fun clampsForeheadMarginAndKeepsFullBodyInsideViewport() {
        val zoomed = AvatarFraming(zoom = 1.2f, vertical = -0.05f)
        assertEquals(0.035f, zoomed.layout().topFraction, 0.001f)
        assertTrue(zoomed.layout().heightFactor > AvatarFraming().layout().heightFactor)
        val full = zoomed.withPreset(FramingPreset.FULL_BODY).copy(vertical = 0.13f)
        assertEquals(1f, full.zoom, 0f)
        assertTrue(full.layout().topFraction + full.layout().heightFactor <= 0.926f)
    }

    @Test
    fun persistsPresetAndAdjustmentsAndRepairsInvalidPreferenceValues() {
        val saved = AvatarFraming(FramingPreset.HALF_BODY, 1.15f, 0.08f, transparent = false)
        assertEquals(saved, AvatarFraming.restore(saved.preferenceValue()))
        val invalid = AvatarFraming.restore("REMOVED|NaN|Infinity|incorrect")
        assertEquals(AvatarFraming(), invalid)
        assertEquals(AvatarFraming(FramingPreset.FULL_BODY, 1f, -0.05f, transparent = false),
            AvatarFraming.restore("FULL_BODY|3|-3|false"))
    }

    @Test
    fun bridgeContainsOnlySafeNumericLayoutAndPreset() {
        val preset = AvatarFraming(FramingPreset.HALF_BODY, zoom = Float.NaN, transparent = false)
        val json = JsonParser.parseString(preset.bridgeJson()).asJsonObject
        assertEquals(setOf("preset", "topFraction", "heightFactor", "widthFactor"), json.keySet())
        assertEquals("HALF_BODY", json.get("preset").asString)
        assertEquals(preset.layout().heightFactor, json.get("heightFactor").asFloat, 0f)
        assertFalse(preset.bridgeJson().contains("NaN"))
    }
}
