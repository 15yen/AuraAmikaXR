package com.example.auraamikaxr.diagnostics

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Severity levels for structured diagnostic logs.
 */
enum class DiagnosticLogLevel(val shortLabel: String) {
    DEBUG("D"),
    INFO("I"),
    WARN("W"),
    ERROR("E"),
}

/**
 * Domain categories for structured diagnostic logs.
 */
enum class DiagnosticCategory(val wireName: String) {
    LIFECYCLE("LIFECYCLE"),
    XR_SESSION("XR_SESSION"),
    TRACKING("TRACKING"),
    CAMERA("CAMERA"),
    AUDIO("AUDIO"),
    AVATAR("AVATAR"),
    VISION("VISION"),
    NETWORK("NETWORK"),
    WEBVIEW("WEBVIEW"),
    DIAGNOSTICS("DIAGNOSTICS"),
    SYSTEM("SYSTEM"),
}

/**
 * Immutable structured diagnostic log record shared between Logcat output, UI history, and export.
 */
data class DiagnosticLogEntry(
    val id: Long,
    val timestampMillis: Long,
    val level: DiagnosticLogLevel,
    val category: DiagnosticCategory,
    val event: String,
    val details: String,
    val throwableSummary: String? = null,
) {
    fun formatTimestamp(zoneId: ZoneId = ZoneId.systemDefault()): String {
        return TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(timestampMillis).atZone(zoneId))
    }

    fun formatLogcatPayload(): String {
        val base = "[${category.wireName}][$event] $details"
        return if (throwableSummary.isNullOrBlank()) {
            base
        } else {
            "$base | error=$throwableSummary"
        }
    }

    fun formatExportLine(zoneId: ZoneId = ZoneId.systemDefault()): String {
        return "${formatTimestamp(zoneId)} ${level.shortLabel}/${DiagnosticLogger.DEFAULT_TAG} ${formatLogcatPayload()}"
    }

    companion object {
        private val TIMESTAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    }
}
