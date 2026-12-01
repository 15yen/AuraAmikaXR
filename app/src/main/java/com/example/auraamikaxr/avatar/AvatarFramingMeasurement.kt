package com.example.auraamikaxr.avatar

import com.google.gson.JsonParser
import java.util.Locale

internal data class AvatarFramingMeasurement(
    val stageWidth: Int,
    val stageHeight: Int,
    val scale: Double,
    val posX: Double,
    val posY: Double,
) {
    fun diagnosticDetails(preset: FramingPreset): String = String.format(
        Locale.US, "preset=%s, stageW=%d, stageH=%d, scale=%.6f, posX=%.3f, posY=%.3f",
        preset.name, stageWidth, stageHeight, scale, posX, posY,
    )

    companion object {
        fun parse(result: String?): AvatarFramingMeasurement? {
            if (result == null || result.length > 256 || !result.startsWith('{')) return null
            return runCatching {
                val fields = JsonParser.parseString(result).asJsonObject
                fun number(name: String): Double = fields.getAsJsonPrimitive(name).let {
                    require(it.isNumber)
                    it.asDouble.also { value -> require(value.isFinite()) }
                }
                val width = number("stageW")
                val height = number("stageH")
                require(width in 1.0..520.0 && width == width.toInt().toDouble())
                require(height in 1.0..720.0 && height == height.toInt().toDouble())
                val scale = number("scale")
                require(scale > 0)
                AvatarFramingMeasurement(width.toInt(), height.toInt(), scale, number("posX"), number("posY"))
            }.getOrNull()
        }
    }
}
