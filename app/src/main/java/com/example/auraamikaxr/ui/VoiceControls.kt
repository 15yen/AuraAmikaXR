package com.example.auraamikaxr.ui

import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auraamikaxr.audio.MicPhase
import com.example.auraamikaxr.audio.MicState
import com.example.auraamikaxr.audio.PlaybackState
import com.example.auraamikaxr.dialog.DialogState
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun VoiceControls(
    dialog: DialogState,
    mic: MicState,
    playback: PlaybackState,
    micGateClosed: Boolean,
    micLevel: StateFlow<Float>,
    rms: StateFlow<Float>,
    onVoiceOutput: (Boolean) -> Unit,
    onMicToggle: () -> Unit,
    onStopPlayback: () -> Unit,
    composing: Boolean,
    onToggleComposer: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val recording = mic.phase == MicPhase.Recording
    val inConversation = mic.phase == MicPhase.Starting || recording
    val conversationAction = when {
        mic.phase == MicPhase.Stopping -> "会話終了中"
        inConversation || dialog.conversationPending -> "会話終了"
        else -> "会話開始"
    }
    val conversationHint = when {
        dialog.conversationPending -> "接続を待っている会話開始を取り消す"
        inConversation -> "マイクを止めて発話を確定する"
        else -> "OpenAmika に接続してマイクで話す"
    }
    val micStatus = when (mic.phase) {
        MicPhase.Off -> if (dialog.conversationPending) "接続待ち" else "待機中"
        MicPhase.Starting -> "会話を開始中"
        MicPhase.Recording -> "会話中"
        MicPhase.Stopping -> "発話を確定中"
    }
    val playing = playback.playing != null
    val micWaiting = inConversation && micGateClosed
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PanelButton(
            label = conversationAction,
            onClick = onMicToggle,
            modifier = Modifier.weight(1f).heightIn(min = 54.dp),
            enabled = mic.phase != MicPhase.Stopping,
            icon = if (inConversation || dialog.conversationPending) PanelIcon.Stop else PanelIcon.Mic,
            tooltip = conversationHint,
            primary = !inConversation,
            alert = inConversation,
        )
        PanelIconButton(
            PanelIcon.Stop, "再生停止", enabled = playback.busy, selected = playing,
            tooltip = if (playback.busy) "Amika の音声再生を止める" else "停止できる音声はありません",
            onClick = onStopPlayback,
        )
        PanelIconButton(
            PanelIcon.Keyboard, if (composing) "テキスト入力を閉じる" else "テキスト入力を開く",
            selected = composing, onClick = onToggleComposer,
        )
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LabeledSwitch("音声出力", dialog.voiceOutput, onCheckedChange = onVoiceOutput)
        Column(Modifier.weight(1f)) {
            val label = when {
                micWaiting && playback.busy -> "応答中（マイク待機）"
                micWaiting -> "マイク再開待ち"
                recording && playing -> "会話中 · 音声再生中"
                playing -> "音声再生中"
                playback.busy && !inConversation -> "音声再生準備中"
                else -> micStatus
            }
            Text(label, style = MaterialTheme.typography.labelMedium,
                color = if (recording && !micWaiting) colors.error else colors.onSurfaceVariant)
            if (playing || (recording && !micWaiting)) {
                val level by (if (playing) rms else micLevel).collectAsStateWithLifecycle()
                LinearProgressIndicator(
                    progress = { level },
                    color = if (playing) colors.primary else colors.error,
                    modifier = Modifier.fillMaxWidth().padding(top = 5.dp).semantics {
                        contentDescription = if (playing) "再生音量" else "マイク入力レベル"
                    },
                )
            }
        }
    }
    val error = mic.error?.let { "マイクを使用できませんでした（$it）。" }
        ?: playback.errorCode?.let { "音声をスキップしました（$it）。" }
    if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = colors.error)
}

@Composable
internal fun LabeledSwitch(label: String, checked: Boolean, tooltip: String? = null, onCheckedChange: (Boolean) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val content: @Composable () -> Unit = {
        Row(
            Modifier.heightIn(min = 48.dp).hoverable(interaction, enabled = tooltip != null).toggleable(
                value = checked, role = Role.Switch, onValueChange = onCheckedChange,
            ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(checked = checked, onCheckedChange = null)
            Text(
                "$label: ${if (checked) "ON" else "OFF"}",
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
    if (tooltip == null) {
        content()
    } else {
        val hovered by interaction.collectIsHoveredAsState()
        PanelTooltip(tooltip, hovered, content = content)
    }
}
