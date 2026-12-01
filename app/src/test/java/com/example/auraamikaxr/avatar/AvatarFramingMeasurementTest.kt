package com.example.auraamikaxr.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AvatarFramingMeasurementTest {
    @Test
    fun logsOnlyNumericGeometryAndTheNativePreset() {
        val result = AvatarFramingMeasurement.parse(
            """{"stageW":480,"stageH":700,"scale":0.625,"posX":240,"posY":956.25,"extra":"ignored"}""",
        )
        assertEquals(AvatarFramingMeasurement(480, 700, 0.625, 240.0, 956.25), result)
        assertEquals(
            "preset=BUST_UP, stageW=480, stageH=700, scale=0.625000, posX=240.000, posY=956.250",
            result?.diagnosticDetails(FramingPreset.BUST_UP),
        )
    }

    @Test
    fun rejectsInvalidOrTransientRendererDimensions() {
        val valid = """{"stageW":480,"stageH":700,"scale":0.625,"posX":240,"posY":956.25}"""
        listOf(null, "null", "true", "{}", valid.replace("480", "0"), valid.replace("480", "480.5"),
            valid.replace("700", "721"), valid.replace("0.625", "0"), valid.replace("240", "1e999"),
            valid.replace("240", "\"240\""),
        ).forEach { assertNull(AvatarFramingMeasurement.parse(it)) }
    }
}
