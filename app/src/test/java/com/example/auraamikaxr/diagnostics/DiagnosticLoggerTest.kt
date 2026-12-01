package com.example.auraamikaxr.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticLoggerTest {

    private data class CapturedSinkRecord(
        val level: DiagnosticLogLevel,
        val tag: String,
        val message: String,
        val throwable: Throwable?,
    )

    @Test
    fun emitsStructuredPayloadToInjectedSinkWithoutAndroidLog() {
        val captured = mutableListOf<CapturedSinkRecord>()
        val logger = DiagnosticLogger(
            maxEntries = 10,
            sink = DiagnosticLogSink { level, tag, message, throwable ->
                captured.add(CapturedSinkRecord(level, tag, message, throwable))
            },
            clockMillis = { 1763870000000L },
        )

        val failure = IllegalStateException("test error")
        logger.info(DiagnosticCategory.LIFECYCLE, "ON_RESUMED", "STARTED -> RESUMED")
        logger.error(DiagnosticCategory.XR_SESSION, "ATTACH_FAILED", "scene unavailable", failure)

        assertEquals(2, captured.size)
        assertEquals(DiagnosticLogger.DEFAULT_TAG, captured[0].tag)
        assertEquals(DiagnosticLogLevel.INFO, captured[0].level)
        assertEquals("[LIFECYCLE][ON_RESUMED] STARTED -> RESUMED", captured[0].message)

        assertEquals(DiagnosticLogLevel.ERROR, captured[1].level)
        assertEquals(failure, captured[1].throwable)
        assertTrue(captured[1].message.contains("IllegalStateException: test error"))

        assertEquals(2, logger.entries.value.size)
        assertEquals(1L, logger.entries.value[0].id)
        assertEquals(2L, logger.entries.value[1].id)
    }

    @Test
    fun enforcesRingBufferLimitAndSupportsClear() {
        val logger = DiagnosticLogger(
            maxEntries = 3,
            sink = NoOpDiagnosticLogSink,
            clockMillis = { 1763870000000L },
        )

        repeat(5) { index ->
            logger.debug(DiagnosticCategory.SYSTEM, "TICK", "step=$index")
        }

        val entries = logger.entries.value
        assertEquals(3, entries.size)
        assertEquals("step=2", entries[0].details)
        assertEquals("step=3", entries[1].details)
        assertEquals("step=4", entries[2].details)

        logger.clear()
        assertTrue(logger.entries.value.isEmpty())
    }
}
