package com.example.auraamikaxr.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.auraamikaxr.vision.VisionPhase
import com.example.auraamikaxr.vision.VisionState
import com.example.auraamikaxr.vision.WINDOW_MS
import com.example.auraamikaxr.vision.visionNowMs
import java.util.Locale
import kotlinx.coroutines.delay

internal fun visionRemainingMs(deadline: Long?, nowMs: Long): Long =
    deadline?.let { (it - nowMs).coerceIn(0L, WINDOW_MS) } ?: 0L

@Composable
internal fun VisionControls(
    state: VisionState,
    feedback: String?,
    dialogReady: Boolean,
    onCapture: () -> Unit,
    onClose: () -> Unit,
    onKeepWarm: (Boolean) -> Unit,
    onAutoEnabled: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val deadline = state.windowEndsAtMs
    val remaining by produceState(visionRemainingMs(deadline, visionNowMs()), deadline) {
        do {
            value = visionRemainingMs(deadline, visionNowMs())
            if (value != 0L) delay(250)
        } while (value != 0L)
    }
    val phaseColor = when (state.phase) {
        VisionPhase.Described -> colors.primary
        VisionPhase.Waiting, VisionPhase.Capturing -> colors.tertiary
        VisionPhase.Error -> colors.error
        VisionPhase.Idle -> colors.onSurfaceVariant
    }
    val status = state.status
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Vision", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
            StatusPill(state.phase.label, phaseColor)
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LabeledSwitch(
                "自動ビジョン", state.autoEnabled,
                tooltip = "前景で会話中、約1.75秒ごとに視界を自動共有します",
                onCheckedChange = onAutoEnabled,
            )
            val sharing = when {
                state.autoActive -> "自動共有中"
                !state.permissionGranted -> "カメラ未許可"
                state.autoEnabled && !dialogReady -> "接続待ち"
                state.autoEnabled -> "共有停止中"
                else -> "カメラ許可済み"
            }
            if (state.autoActive) StatusPill(sharing, colors.primary)
            else Text(sharing, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PanelButton(
                "撮って見せる", onCapture, icon = PanelIcon.Camera,
                tooltip = if (state.autoEnabled) "次の周期を待たず、追加で1枚撮って送る" else "写真を1枚撮って OpenAmika に送る",
                enabled = state.phase != VisionPhase.Capturing && !state.awaitingHandoff && (!state.autoEnabled || dialogReady),
                primary = true,
                modifier = Modifier.weight(1f).heightIn(min = 56.dp),
            )
            PanelButton("視覚を閉じる", onClose, tooltip = "視界の共有を停止する", enabled = state.active || state.autoEnabled)
        }
        Surface(
            Modifier.fillMaxWidth().weight(1f), shape = MaterialTheme.shapes.medium,
            color = colors.surfaceContainer, contentColor = colors.onSurface, border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("最新の描写", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                val description = status?.description.orEmpty()
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val lineHeight = with(androidx.compose.ui.platform.LocalDensity.current) {
                        MaterialTheme.typography.bodyLarge.lineHeight.toDp()
                    }
                    Text(
                        description.ifBlank { if (state.active) "描写を待っています。" else "撮影すると、ここに描写が表示されます。" },
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (description.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                        maxLines = (maxHeight / lineHeight).toInt().coerceAtLeast(1), overflow = TextOverflow.Ellipsis,
                    )
                }
                if (description.isNotBlank()) {
                    Text("OpenAmika の共有描写", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                }
            }
        }
        val age = status?.descriptionAgeSeconds?.let { String.format(Locale.JAPAN, "%.1f 秒前", it) } ?: "—"
        val seconds = if (remaining > 0L) "${(remaining + 999L) / 1000L} 秒" else "—"
        Text(if (state.autoEnabled) "鮮度 $age" else "鮮度 $age　·　残り $seconds",
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        if (!state.autoEnabled) {
            LinearProgressIndicator(
                progress = { remaining.toFloat() / WINDOW_MS }, color = phaseColor,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "視覚ウィンドウ残り時間" },
            )
        }
        val capture = state.capture
        Text(
            capture?.let { "ID ${it.cameraId} · ${it.sentSize.label} · ${it.sentBytes / 1024} KiB · ${it.elapsedMs} ms" }
                ?: "カメラ未選定",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        )
        LabeledSwitch(if (state.autoActive) "手動時のカメラ保持" else "カメラ保持", state.keepWarm,
            onCheckedChange = onKeepWarm)
        val warning = feedback ?: state.detail ?: "質問を転送後に視覚を閉じます。".takeIf { state.awaitingHandoff }
        if (warning != null) {
            Text(warning, style = MaterialTheme.typography.bodySmall,
                color = if (state.awaitingHandoff) colors.onSurfaceVariant else colors.error, maxLines = 2)
        }
    }
}
