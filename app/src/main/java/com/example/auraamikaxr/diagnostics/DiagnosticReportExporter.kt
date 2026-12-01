package com.example.auraamikaxr.diagnostics

import com.example.auraamikaxr.audio.MicState
import com.example.auraamikaxr.audio.PlaybackState

import com.example.auraamikaxr.tracking.SpatialTrackingUiState
import com.example.auraamikaxr.xr.XrSessionUiState
import com.example.auraamikaxr.vision.VisionState
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

internal object DiagnosticReportExporter {
    private val httpStatus = Regex("""^HTTP [0-9]{3} · mainFrame=(true|false)\b""")
    private val modelCounts = Regex("""motions=[0-9]{1,5}, emotions=[0-9]{1,3}$""")

    fun format(
        xr: XrSessionUiState,
        tracking: SpatialTrackingUiState,
        entries: List<DiagnosticLogEntry>,
        timestamp: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        vision: VisionState = VisionState(),
        mic: MicState = MicState(),
        playback: PlaybackState = PlaybackState(),
    ): String = buildString {
        appendLine("AuraAmikaXR · Phase 1")
        appendLine("Time: ${timestamp.atZone(zone)}")
        appendLine("XR: ${xr.sessionStatus.label} / ${xr.spaceMode.label} / ${xr.activityLifecycleState.label}")
        appendLine("Capabilities: ${xr.capabilities.formatActiveList()} · Visibility: ${xr.spatialVisibility}")
        appendLine("Permissions: ${tracking.permissions.formatSummary()}")
        appendLine("ARCore: ${tracking.arCoreConfigStatus.label} · Device: ${tracking.deviceTrackingState}")
        appendLine("Placement: ${tracking.placementMode.label} · Anchor: ${tracking.anchorSpaceState}")
        appendLine("Vision: ${vision.phase.label} · active=${vision.active} · CAMERA=${vision.permissionGranted}")
        appendLine("Auto vision: enabled=${vision.autoEnabled} · sharing=${vision.autoActive}")
        vision.capture?.let {
            appendLine("Camera: id=${it.cameraId} · ${it.sourceSize.label} · ${it.format} · ${it.elapsedMs} ms · warm=${it.warm}")
            appendLine("JPEG: original=${it.originalBytes} B · trimmed=${it.trimmedBytes} B · " +
                "normalized=${it.sentBytes} B (${it.sentSize.label}) · recompressed=${it.recompressed}")
        }
        vision.status?.let {
            appendLine("VLM: enabled=${it.enabled} · feed_connected=${it.feedConnected} · camera_clients=${it.cameraClients}")
        }
        appendLine("Microphone: RECORD_AUDIO=${mic.permission} · phase=${mic.phase} · error=${mic.error ?: "-"}")
        mic.lastCapture?.let {
            appendLine("STT: source=${it.source} · input_rate=${it.sampleRate} · wire_rate=16000 · aec=${it.aec}")
        }
        appendLine("TTS: busy=${playback.busy} · queued=${playback.queued} · error=${playback.errorCode ?: "-"}")
        playback.last?.let {
            appendLine("TTS playback: ${it.id.diagnostic} · format=${it.format} · sample_rate=${it.sampleRate} · channels=${it.channels}")
        }
        appendLine()
        entries.forEach { appendLine(forExport(it).formatExportLine(zone)) }
    }

    private fun forExport(entry: DiagnosticLogEntry): DiagnosticLogEntry {
        val details = when {
            entry.category == DiagnosticCategory.WEBVIEW && entry.event == "EXTERNAL_RESOURCE_BLOCKED" ->
                "external_host"
            entry.category == DiagnosticCategory.WEBVIEW && entry.event == "HTTP_ERROR" ->
                httpStatus.find(entry.details)?.value ?: "http_error"
            entry.category == DiagnosticCategory.AVATAR && entry.event == "AVATAR_MODEL_READY" ->
                modelCounts.find(entry.details)?.value ?: "model_ready"
            else -> return entry
        }
        return entry.copy(details = details, throwableSummary = null)
    }

    @Throws(IOException::class)
    fun save(appFiles: File, report: String): File {
        val directory = appFiles.resolve("diagnostics")
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create diagnostics directory")
        }
        val file = File.createTempFile("aura_phase1_", ".txt", directory)
        try {
            file.writeText(report, Charsets.UTF_8)
        } catch (error: IOException) {
            file.delete()
            throw error
        }
        return file
    }
}
