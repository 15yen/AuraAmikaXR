package com.example.auraamikaxr.diagnostics

import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Output sink abstraction for diagnostic logs so local JVM unit tests can replace
 * [android.util.Log] without mocking Android framework statics.
 */
fun interface DiagnosticLogSink {
    fun write(
        level: DiagnosticLogLevel,
        tag: String,
        message: String,
        throwable: Throwable?,
    )
}

/**
 * Default production sink that forwards structured logs to Android Logcat.
 */
object AndroidLogcatSink : DiagnosticLogSink {
    override fun write(
        level: DiagnosticLogLevel,
        tag: String,
        message: String,
        throwable: Throwable?,
    ) {
        when (level) {
            DiagnosticLogLevel.DEBUG -> {
                if (throwable != null) Log.d(tag, message, throwable) else Log.d(tag, message)
            }
            DiagnosticLogLevel.INFO -> {
                if (throwable != null) Log.i(tag, message, throwable) else Log.i(tag, message)
            }
            DiagnosticLogLevel.WARN -> {
                if (throwable != null) Log.w(tag, message, throwable) else Log.w(tag, message)
            }
            DiagnosticLogLevel.ERROR -> {
                if (throwable != null) Log.e(tag, message, throwable) else Log.e(tag, message)
            }
        }
    }
}

/**
 * No-op sink useful for previews or JVM unit tests where Logcat output is not needed.
 */
object NoOpDiagnosticLogSink : DiagnosticLogSink {
    override fun write(
        level: DiagnosticLogLevel,
        tag: String,
        message: String,
        throwable: Throwable?,
    ) = Unit
}

/**
 * Centralized structured diagnostic logger for AuraAmikaXR.
 *
 * Emits all events under a unified Logcat tag ([tag]) and retains a bounded in-memory ring buffer
 * for display in the XR diagnostic panel and text report export.
 */
class DiagnosticLogger(
    val tag: String = DEFAULT_TAG,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val sink: DiagnosticLogSink = AndroidLogcatSink,
    private val clockMillis: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
    }

    private val lock = Any()
    private val nextId = AtomicLong(1L)
    private val ringBuffer = ArrayDeque<DiagnosticLogEntry>(minOf(maxEntries, 64))

    private val _entries = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    val entries: StateFlow<List<DiagnosticLogEntry>> = _entries.asStateFlow()

    fun debug(category: DiagnosticCategory, event: String, details: String) {
        log(DiagnosticLogLevel.DEBUG, category, event, details)
    }

    fun info(category: DiagnosticCategory, event: String, details: String) {
        log(DiagnosticLogLevel.INFO, category, event, details)
    }

    fun warn(
        category: DiagnosticCategory,
        event: String,
        details: String,
        throwable: Throwable? = null,
    ) {
        log(DiagnosticLogLevel.WARN, category, event, details, throwable)
    }

    fun error(
        category: DiagnosticCategory,
        event: String,
        details: String,
        throwable: Throwable? = null,
    ) {
        log(DiagnosticLogLevel.ERROR, category, event, details, throwable)
    }

    fun log(
        level: DiagnosticLogLevel,
        category: DiagnosticCategory,
        event: String,
        details: String,
        throwable: Throwable? = null,
    ): DiagnosticLogEntry {
        val entry = DiagnosticLogEntry(
            id = nextId.getAndIncrement(),
            timestampMillis = clockMillis(),
            level = level,
            category = category,
            event = event,
            details = details,
            throwableSummary = throwable?.let { "${it::class.java.simpleName}: ${it.message ?: "(no message)"}" },
        )

        sink.write(level, tag, entry.formatLogcatPayload(), throwable)

        synchronized(lock) {
            if (ringBuffer.size >= maxEntries) {
                ringBuffer.removeFirst()
            }
            ringBuffer.addLast(entry)
            _entries.value = ringBuffer.toList()
        }
        return entry
    }

    fun clear() {
        synchronized(lock) {
            ringBuffer.clear()
            _entries.value = emptyList()
        }
        sink.write(
            DiagnosticLogLevel.INFO,
            tag,
            "[${DiagnosticCategory.DIAGNOSTICS.wireName}][LOG_BUFFER_CLEARED] In-memory diagnostic log buffer cleared",
            null,
        )
    }

    companion object {
        const val DEFAULT_TAG: String = "AuraAmikaXR"
        const val DEFAULT_MAX_ENTRIES: Int = 500
    }
}
