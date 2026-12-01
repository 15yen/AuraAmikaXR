package com.example.auraamikaxr.network

import com.example.auraamikaxr.audio.ClipId
import com.example.auraamikaxr.audio.ClipPayload
import com.example.auraamikaxr.audio.TtsAck
import com.example.auraamikaxr.audio.TtsClip

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader

internal enum class ReplyLayer { Surface, Deep }

internal sealed interface DialogEvent {
    data class Ready(val brain: Boolean, val tts: Boolean? = null) : DialogEvent
    data class Commit(val turnId: String?, val text: String, val input: String? = null) : DialogEvent
    data object SpeechStart : DialogEvent
    data class Partial(val text: String) : DialogEvent
    data object RecognitionCancelled : DialogEvent
    data class Tts(val clip: TtsClip) : DialogEvent
    data class TtsError(val id: ClipId?, val surfaceLast: Boolean = false) : DialogEvent
    data object StopAudio : DialogEvent
    data class Begin(val turnId: String, val proactive: Boolean) : DialogEvent
    data class Chunk(val turnId: String, val layer: ReplyLayer, val text: String, val emotion: String?) : DialogEvent
    data class Done(
        val turnId: String,
        val layer: ReplyLayer,
        val text: String,
        val tones: List<String>,
        val mode: String? = null,
        val surfaceTtsDone: Boolean = false,
    ) : DialogEvent
    data class End(val turnId: String) : DialogEvent
    data class Error(val turnId: String?, val message: String?, val code: String?) : DialogEvent
}

internal object DialogWire {
    const val MAX_TEXT_CHARACTERS = 12_000
    const val RESET = """{"type":"reset"}"""
    const val STOP = """{"type":"stop"}"""
    const val MAX_WAV_BYTES = 16 * 1024 * 1024
    const val MAX_BASE64_LENGTH = ((MAX_WAV_BYTES + 2) / 3) * 4
    private const val MAX_EVENT_LENGTH = MAX_BASE64_LENGTH + 4096
    private val AUDIO_ID = Regex("[A-Za-z0-9_:-]{1,100}")
    private val AUDIO_FORMAT = Regex("[a-z0-9_-]{1,16}")

    fun settings(voiceOutput: Boolean): String = """{"type":"settings","voice_output":$voiceOutput}"""

    fun playbackAck(ack: TtsAck, id: ClipId): String = JsonObject().apply {
        addProperty("type", ack.eventType)
        addProperty("turn_id", id.turnId)
        addProperty("idx", id.idx)
    }.toString()

    fun characterCount(text: String): Int = text.codePointCount(0, text.length)

    fun text(input: String): String? {
        val normalized = input.trim()
        if (normalized.isEmpty() || characterCount(normalized) > MAX_TEXT_CHARACTERS) return null
        return JsonObject().apply {
            addProperty("type", "text")
            addProperty("text", normalized)
        }.toString()
    }

    fun parse(text: String): DialogEvent? {
        if (text.length > MAX_EVENT_LENGTH) return null
        val obj = readObject(text) ?: return null
        val turnId = obj.string("turn_id")?.takeIf { it.isNotBlank() }
        return when (obj.string("type")) {
            "ready" -> obj.boolean("brain")?.let { DialogEvent.Ready(it, obj.boolean("tts")) }
            "commit" -> {
                val committed = obj.string("text") ?: return null
                if (turnId == null && committed.isNotBlank()) return null
                DialogEvent.Commit(turnId, committed, obj.string("input"))
            }
            "speech_start" -> DialogEvent.SpeechStart
            "partial" -> DialogEvent.Partial(obj.string("text") ?: return null)
            "cancel" -> DialogEvent.RecognitionCancelled
            "tts_audio", "tts_sfx" -> {
                val id = obj.clipId() ?: return null
                val payload = if (obj.string("type") == "tts_sfx") ClipPayload.Sfx(obj.string("file").orEmpty())
                else ClipPayload.Encoded(
                    obj.string("audio_b64")?.takeIf { it.length <= MAX_BASE64_LENGTH }.orEmpty(),
                    obj.string("audio_format")?.lowercase()?.takeIf(AUDIO_FORMAT::matches) ?: "unknown",
                )
                val pauseMs = obj.number("pause_after")?.toDoubleOrNull()?.takeIf(Double::isFinite)
                    ?.coerceIn(0.0, 10.0)?.times(1000)?.toLong() ?: 0L
                DialogEvent.Tts(TtsClip(id, payload, pauseMs, obj.string("kind"),
                    obj.boolean("surface_last") == true, obj.string("emotion")))
            }
            "tts_error" -> DialogEvent.TtsError(obj.clipId(), obj.boolean("surface_last") == true)
            "stop_audio" -> DialogEvent.StopAudio
            "ai_begin" -> DialogEvent.Begin(turnId ?: return null, obj.boolean("proactive") == true)
            "ai_surface_chunk", "ai_deep_chunk" -> DialogEvent.Chunk(
                turnId ?: return null, obj.layer(), obj.string("text") ?: return null,
                obj.string("emotion"),
            )
            "ai_surface_done" -> DialogEvent.Done(
                turnId ?: return null, ReplyLayer.Surface, obj.string("reply") ?: obj.string("speech").orEmpty(),
                listOfNotNull(obj.string("tone")), obj.string("mode"), obj.boolean("surface_tts_done") == true,
            )
            "ai_deep_done" -> deepDone(turnId ?: return null, obj)
            "ai_end" -> DialogEvent.End(turnId ?: return null)
            "ai_error" -> DialogEvent.Error(turnId, obj.string("message"), obj.string("code"))
            else -> null
        }
    }

    private fun readObject(text: String): JsonObject? = try {
        JsonReader(StringReader(text)).use { reader ->
            reader.strictness = Strictness.STRICT
            val value = JsonParser.parseReader(reader)
            if (value.isJsonObject && reader.peek() == JsonToken.END_DOCUMENT) value.asJsonObject else null
        }
    } catch (_: JsonParseException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun deepDone(turnId: String, obj: JsonObject): DialogEvent.Done {
        val segments = obj.get("segments")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.filter { it.isJsonObject }?.map { it.asJsonObject }.orEmpty()
        val speech = segments.mapNotNull { it.string("text")?.takeIf(String::isNotBlank) }
            .joinToString(" ").ifEmpty { obj.string("speech").orEmpty() }
        val tones = segments.mapNotNull { it.string("tone") }.distinct()
        return DialogEvent.Done(turnId, ReplyLayer.Deep, speech, tones, obj.string("mode"))
    }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.number(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString

    private fun JsonObject.clipId(): ClipId? {
        val id = string("turn_id")?.takeIf(AUDIO_ID::matches) ?: return null
        val idx = number("idx")?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
        return ClipId(id, idx).takeIf { id.endsWith("-$idx") && it.conversationId.isNotEmpty() }
    }

    private fun JsonObject.boolean(name: String): Boolean? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    private fun JsonObject.layer(): ReplyLayer =
        if (string("type") == "ai_surface_chunk") ReplyLayer.Surface else ReplyLayer.Deep
}
