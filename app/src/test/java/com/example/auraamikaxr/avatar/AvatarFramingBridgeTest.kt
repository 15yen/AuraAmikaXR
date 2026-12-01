package com.example.auraamikaxr.avatar

import org.junit.Assert.assertEquals
import org.junit.Test

class AvatarFramingBridgeTest {
    @Test
    fun rapidPresetSwitchesAlwaysResendTheSameGeometryRequestForEachPreset() {
        val bridge = AvatarFramingBridge()
        val presets = FramingPreset.entries
        val expected = presets.associateWith { preset -> AvatarFraming().withPreset(preset).bridgeJson() }
        var calls = 0
        bridge.ready { preset, script ->
            assertEquals("window.AuraStage?.setFraming(${expected.getValue(preset)})", script)
            calls++
        }
        repeat(100) {
            presets.forEach { preset -> bridge.update(bridge.value.withPreset(preset)) }
        }
        // Initial readiness sends BUST_UP once, and reselecting it immediately is a no-op.
        assertEquals(300, calls)
    }

    @Test
    fun aReadyStageReceivesPresetAndSliderChangesInTheSameCall() {
        val bridge = AvatarFramingBridge()
        val calls = mutableListOf<Pair<FramingPreset, String>>()
        bridge.ready { preset, script -> calls.add(preset to script) }
        val half = bridge.value.withPreset(FramingPreset.HALF_BODY)
        val adjusted = half.copy(zoom = 1.17f, vertical = 0.05f)
        val full = adjusted.withPreset(FramingPreset.FULL_BODY)
        for (value in listOf(half, adjusted, full)) {
            bridge.update(value)
            assertEquals(value.preset to "window.AuraStage?.setFraming(${value.bridgeJson()})", calls.last())
            assertEquals(value, AvatarFraming.restore(value.preferenceValue()))
        }
        bridge.update(full)
        assertEquals(4, calls.size)
    }

    @Test
    fun latestChangeReachesNewlyReadyStageAndDetachedStageReceivesNothing() {
        val bridge = AvatarFramingBridge()
        val received = mutableListOf<FramingPreset>()
        bridge.update(AvatarFraming(FramingPreset.HALF_BODY))
        bridge.update(AvatarFraming(FramingPreset.FULL_BODY))
        bridge.ready { preset, _ -> received.add(preset) }
        assertEquals(listOf(FramingPreset.FULL_BODY), received)
        bridge.detach()
        bridge.update(AvatarFraming())
        assertEquals(listOf(FramingPreset.FULL_BODY), received)
        bridge.ready { preset, _ -> received.add(preset) }
        assertEquals(listOf(FramingPreset.FULL_BODY, FramingPreset.BUST_UP), received)
    }
}
