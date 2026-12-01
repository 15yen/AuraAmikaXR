package com.example.auraamikaxr.network

import com.example.auraamikaxr.audio.ClipId
import com.example.auraamikaxr.audio.ClipPayload
import com.example.auraamikaxr.audio.TtsAck
import com.example.auraamikaxr.audio.TtsClip

import com.google.gson.JsonParser
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DialogWireTest {
    @Test
    fun derivesWsOrWssAndPreservesHostAndPort() {
        val lan = ServerEndpoint.parse("http://10.0.0.10:8080/", allowLanHttp = true)
        val tls = ServerEndpoint.parse("https://amika.example:8447", allowLanHttp = false)
        val ipv6 = ServerEndpoint.parse("https://[2001:db8::1]:8443", allowLanHttp = false)
        assertEquals("ws://10.0.0.10:8080/ws/dialog", lan.dialogUrl.toString())
        assertEquals("wss://amika.example:8447/ws/dialog", tls.dialogUrl.toString())
        assertEquals("wss://[2001:db8::1]:8443/ws/dialog", ipv6.dialogUrl.toString())
    }

    @Test
    fun serializesControlAndEscapesMultilineUnicodeInput() {
        val input = "  こんにちは\n「引用」 \"quote\" 🫧  "
        val json = JsonParser.parseString(DialogWire.text(input)).asJsonObject
        assertEquals("text", json.get("type").asString)
        assertEquals(input.trim(), json.get("text").asString)
        assertEquals("""{"type":"settings","voice_output":false}""", DialogWire.settings(false))
        assertEquals("""{"type":"settings","voice_output":true}""", DialogWire.settings(true))
        assertEquals("""{"type":"stop"}""", DialogWire.STOP)
        assertEquals("""{"type":"reset"}""", DialogWire.RESET)
        assertNull(DialogWire.text("　 \n "))
        assertNull(DialogWire.text("あ".repeat(12_001)))
        assertNotNull(DialogWire.text("🫧".repeat(12_000)))
    }

    @Test
    fun parsesRecognitionAndEveryAudioEventAndSerializesExactClipAcks() {
        assertEquals(DialogEvent.SpeechStart, DialogWire.parse("""{"type":"speech_start","ts":100}"""))
        assertEquals(DialogEvent.Partial("途中"), DialogWire.parse("""{"type":"partial","text":"途中","raw":"私的"}"""))
        assertEquals(DialogEvent.RecognitionCancelled, DialogWire.parse("""{"type":"cancel"}"""))
        assertEquals(DialogEvent.Commit(null, ""), DialogWire.parse("""{"type":"commit","text":""}"""))
        assertEquals(DialogEvent.StopAudio, DialogWire.parse("""{"type":"stop_audio"}"""))
        assertEquals(
            DialogEvent.Tts(TtsClip(ClipId("part-a-3", 3), ClipPayload.Encoded("QVNQ", "wav"),
                125, "deep", true, "happy")),
            DialogWire.parse("""{"type":"tts_audio","turn_id":"part-a-3","idx":3,"audio_b64":"QVNQ",
                "audio_format":"WAV","pause_after":0.125,"kind":"deep","surface_last":true,"emotion":"happy"}"""),
        )
        assertEquals(
            DialogEvent.Tts(TtsClip(ClipId("part-a-4", 4), ClipPayload.Sfx("applause.wav"), kind = "surface")),
            DialogWire.parse("""{"type":"tts_sfx","turn_id":"part-a-4","idx":4,"file":"applause.wav","kind":"surface"}"""),
        )
        assertEquals(DialogEvent.TtsError(ClipId("part-a-2", 2)), DialogWire.parse(
            """{"type":"tts_error","turn_id":"part-a-2","idx":2,"error":"ignored"}""",
        ))
        assertNull(DialogWire.parse("""{"type":"tts_audio","turn_id":"part-a-4","idx":3,"audio_b64":"QVNQ"}"""))
        assertEquals("""{"type":"tts_playing","turn_id":"part-a-3","idx":3}""",
            DialogWire.playbackAck(TtsAck.Playing, ClipId("part-a-3", 3)))
        assertEquals("""{"type":"tts_finished","turn_id":"part-a-3","idx":3}""",
            DialogWire.playbackAck(TtsAck.Finished, ClipId("part-a-3", 3)))
    }

    @Test
    fun parsesReadyCommitAndProactiveBegin() {
        assertEquals(DialogEvent.Ready(true, false), DialogWire.parse("""{"type":"ready","brain":true,"tts":false}"""))
        assertEquals(DialogEvent.Ready(true, true), DialogWire.parse("""{"type":"ready","brain":true,"tts":true}"""))
        assertEquals(DialogEvent.Ready(false), DialogWire.parse("""{"type":"ready","brain":false}"""))
        assertEquals(DialogEvent.Commit("a", "こんにちは", "text"), DialogWire.parse(
            """{"type":"commit","text":"こんにちは","turn_id":"a","raw":"ignored","ts":17,"input":"text"}""",
        ))
        assertEquals(DialogEvent.Begin("b", true), DialogWire.parse(
            """{"type":"ai_begin","turn_id":"b","proactive":true,"reply_lang":"ja"}""",
        ))
    }

    @Test
    fun parsesStreamingAndFinalRepliesWithTones() {
        assertEquals(DialogEvent.Chunk("a", ReplyLayer.Surface, "仮", "joy"), DialogWire.parse(
            """{"type":"ai_surface_chunk","turn_id":"a","text":"仮","emotion":"joy"}""",
        ))
        assertEquals(DialogEvent.Chunk("a", ReplyLayer.Deep, "\n", null), DialogWire.parse(
            """{"type":"ai_deep_chunk","turn_id":"a","text":"\n","emotion":null}""",
        ))
        assertEquals(DialogEvent.Done("a", ReplyLayer.Surface, "表層", listOf("calm")), DialogWire.parse(
            """{"type":"ai_surface_done","turn_id":"a","reply":"表層","tone":"calm","raw":"ignored"}""",
        ))
        assertEquals(DialogEvent.Done("a", ReplyLayer.Surface, "", emptyList(), "think", surfaceTtsDone = true),
            DialogWire.parse("""{"type":"ai_surface_done","turn_id":"a","mode":"think","surface_tts_done":true}"""))
        assertEquals(DialogEvent.TtsError(ClipId("a-0", 0), surfaceLast = true),
            DialogWire.parse("""{"type":"tts_error","turn_id":"a-0","idx":0,"surface_last":true}"""))
        assertEquals(DialogEvent.Done("a", ReplyLayer.Deep, "ひとつ ふたつ", listOf("calm", "joy")), DialogWire.parse(
            """{"type":"ai_deep_done","turn_id":"a","speech":"fallback","thought":"ignored",
                "segments":[null,{"text":"ひとつ","tone":"calm"},{"text":"ふたつ","tone":"joy"}]}""",
        ))
        assertEquals(DialogEvent.Done("a", ReplyLayer.Deep, "深層", emptyList()), DialogWire.parse(
            """{"type":"ai_deep_done","turn_id":"a","speech":"深層","segments":[]}""",
        ))
        assertEquals(DialogEvent.End("a"), DialogWire.parse("""{"type":"ai_end","turn_id":"a"}"""))
    }

    @Test
    fun parsesErrorsAndIgnoresUnknownOrMalformedFrames() {
        assertEquals(DialogEvent.Error(null, "占有", "pet_session"), DialogWire.parse(
            """{"type":"ai_error","message":"占有","code":"pet_session"}""",
        ))
        assertEquals(DialogEvent.Error("a", "失敗", null), DialogWire.parse(
            """{"type":"ai_error","turn_id":"a","message":"失敗","provider":true}""",
        ))
        for (frame in listOf(
            """{"type":"ai_timeline","turn_id":"a"}""",
            """{"type":"tts_audio","audio_b64":"ignored"}""",
            """{"type":"ready","brain":"true"}""",
            """{"type":"commit","turn_id":null,"text":"x"}""",
            """{"type":"ai_end","turn_id":17}""",
            """{"type":"ai_deep_chunk","turn_id":"a","text":{"nested":"invalid"}}""",
            """["ready"]""",
            """{"type":""",
            """{'type':'ready','brain':true}""",
            """{"type":"ready","brain":true} {"trailing":true}""",
        )) assertNull(frame, DialogWire.parse(frame))
    }

    @Test
    fun classifiesConnectivityAndUpgradeFailuresWithoutRawErrorText() {
        assertEquals(DialogFailure.Tls, classifyDialogFailure(SSLHandshakeException("untrusted"), null).kind)
        assertEquals(DialogFailure.Dns, classifyDialogFailure(UnknownHostException(), null).kind)
        assertEquals(DialogFailure.Timeout, classifyDialogFailure(SocketTimeoutException(), null).kind)
        assertEquals(DialogFailure.Unreachable, classifyDialogFailure(ConnectException(), null).kind)
        assertEquals(DialogTransportEvent.Failed(DialogFailure.Http, 502), classifyDialogFailure(ProtocolException(), 502))
        assertEquals(DialogTransportEvent.Failed(DialogFailure.Protocol), classifyDialogFailure(ProtocolException(), 101))
    }
}
