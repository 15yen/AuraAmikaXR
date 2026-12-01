package com.example.auraamikaxr.avatar

import com.google.gson.JsonObject

internal enum class FramingPreset(val label: String, val visibleHeight: Float, val widthFraction: Float) {
    BUST_UP("バストアップ", 0.32f, 0.34f),
    HALF_BODY("上半身", 0.52f, 0.53f),
    FULL_BODY("全身", 1f, 1f),
}

internal data class FramingLayout(val topFraction: Float, val heightFactor: Float, val widthFactor: Float)

internal data class AvatarFraming(
    val preset: FramingPreset = FramingPreset.BUST_UP,
    val zoom: Float = 1f,
    val vertical: Float = 0f,
    val transparent: Boolean = true,
) {
    val zoomRange get() = if (preset == FramingPreset.FULL_BODY) 0.8f..1f else 0.8f..1.25f
    private val safeZoom: Float get() = zoom.takeIf(Float::isFinite)?.coerceIn(zoomRange) ?: 1f
    private val safeVertical: Float get() = vertical.takeIf(Float::isFinite)?.coerceIn(VERTICAL_RANGE) ?: 0f

    fun withPreset(next: FramingPreset): AvatarFraming =
        copy(preset = next).let { it.copy(zoom = it.safeZoom) }

    fun layout(): FramingLayout {
        val top = (0.075f + safeVertical).coerceAtLeast(0.035f)
        val heightFactor = (1f - top - 0.075f) * safeZoom / preset.visibleHeight
        return FramingLayout(top, heightFactor, 0.94f / preset.widthFraction)
    }

    fun preferenceValue(): String = "${preset.name}|$safeZoom|$safeVertical|$transparent"

    fun bridgeJson(): String = layout().let { layout ->
        JsonObject().apply {
            addProperty("preset", preset.name)
            addProperty("topFraction", layout.topFraction)
            addProperty("heightFactor", layout.heightFactor)
            addProperty("widthFactor", layout.widthFactor)
        }.toString()
    }

    companion object {
        const val PREF_KEY = "live2d_framing"
        val VERTICAL_RANGE = -0.05f..0.13f

        fun restore(saved: String?): AvatarFraming {
            val fields = saved?.split('|') ?: return AvatarFraming()
            val preset = FramingPreset.entries.find { it.name == fields.firstOrNull() } ?: FramingPreset.BUST_UP
            val decoded = AvatarFraming(
                preset,
                fields.getOrNull(1)?.toFloatOrNull() ?: 1f,
                fields.getOrNull(2)?.toFloatOrNull() ?: 0f,
                fields.getOrNull(3)?.toBooleanStrictOrNull() ?: true,
            )
            return decoded.copy(zoom = decoded.safeZoom, vertical = decoded.safeVertical)
        }
    }
}
