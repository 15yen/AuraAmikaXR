package com.example.auraamikaxr.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.auraamikaxr.audio.MicState
import com.example.auraamikaxr.audio.PlaybackState
import com.example.auraamikaxr.dialog.DialogConnection
import com.example.auraamikaxr.dialog.DialogReply
import com.example.auraamikaxr.dialog.DialogState
import com.example.auraamikaxr.dialog.DialogTurn
import com.example.auraamikaxr.dialog.TurnProgress
import com.example.auraamikaxr.network.DialogWire
import com.example.auraamikaxr.network.ReplyLayer
import com.example.auraamikaxr.ui.theme.replyCardColors
import com.example.auraamikaxr.vision.VisionPhase
import com.example.auraamikaxr.vision.VisionState
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun ChatHeader(
    state: DialogState,
    feedback: String?,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    tools: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val (label, tint) = when (state.connection) {
        DialogConnection.Ready -> "接続済み" to colors.primary
        DialogConnection.Connecting -> "接続中" to colors.tertiary
        DialogConnection.Occupied -> "使用中" to colors.tertiary
        DialogConnection.Error -> "接続エラー" to colors.error
        DialogConnection.Disconnected -> "未接続" to colors.onSurfaceVariant
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Amika", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
            StatusPill(label, tint)
            if (state.connectionRequested) {
                PanelButton("切断", onDisconnect)
            } else {
                PanelButton("接続", onConnect, primary = true)
            }
        }
        tools()
        (feedback ?: state.detail)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 3)
        }
    }
}

@Composable
internal fun ConversationPage(
    state: DialogState,
    input: String,
    onInput: (String) -> Unit,
    vision: VisionState,
    mic: MicState,
    playback: PlaybackState,
    micGateClosed: Boolean,
    micLevel: StateFlow<Float>,
    rms: StateFlow<Float>,
    onVoiceOutput: (Boolean) -> Unit,
    onMicToggle: () -> Unit,
    onStopPlayback: () -> Unit,
    onSend: () -> Unit,
    visionBesideChat: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val history = rememberLazyListState()
    val editorFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var composing by rememberSaveable { mutableStateOf(false) }
    val latest = state.turns.lastOrNull()
    val canAsk = state.canSend && !vision.awaitingHandoff
    val tooLong = DialogWire.characterCount(input.trim()) > DialogWire.MAX_TEXT_CHARACTERS
    val canSend = canAsk && input.isNotBlank() && !tooLong
    LaunchedEffect(latest, state.interimSpeech) {
        if (latest != null) history.scrollToItem(0)
    }
    LaunchedEffect(composing) {
        if (composing) editorFocus.requestFocus()
    }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.turns.isEmpty() && !state.recognizing && state.interimSpeech.isBlank()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    if (visionBesideChat) "「会話開始」で話しかけるか、左の Vision で景色を見せてください。"
                    else "「会話開始」で話しかけるか、Vision で景色を見せてください。",
                    modifier = Modifier.widthIn(max = 300.dp).padding(16.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                state = history,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.turns.asReversed(), key = { it.key }) { turn -> TurnBubbles(turn) }
            }
        }
        if (state.recognizing || state.interimSpeech.isNotBlank()) {
            Surface(
                Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                border = BorderStroke(1.dp, colors.secondary.copy(alpha = 0.45f)),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Text("認識中", color = colors.secondary, style = MaterialTheme.typography.labelMedium)
                    Text(state.interimSpeech.ifBlank { "聞き取っています…" }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Surface(
            Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = colors.surfaceContainerLow,
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (composing) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = input,
                            onValueChange = onInput,
                            label = { Text("メッセージ") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
                            isError = tooLong,
                            maxLines = 2,
                            modifier = Modifier.weight(1f).focusRequester(editorFocus),
                        )
                        val sendLabel = if (vision.active && vision.phase != VisionPhase.Described) "画像なしで送信" else "送信"
                        PanelIconButton(PanelIcon.Send, sendLabel, enabled = canSend, onClick = onSend)
                    }
                    if (tooLong) Text("12,000 文字以内にしてください。", color = colors.error)
                }
                VoiceControls(
                    state, mic, playback, micGateClosed, micLevel, rms, onVoiceOutput, onMicToggle, onStopPlayback,
                    composing = composing, onToggleComposer = {
                        if (composing) focusManager.clearFocus()
                        composing = !composing
                    },
                )
            }
        }
    }
}

@Composable
private fun TurnBubbles(turn: DialogTurn) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        turn.userText?.let {
            Surface(
                Modifier.align(Alignment.End).widthIn(max = 485.dp),
                color = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer,
                shape = MaterialTheme.shapes.medium,
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text("あなた", style = MaterialTheme.typography.labelMedium)
                    Text(it, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        ReplyBubble(turn.surface, ReplyLayer.Surface)
        ReplyBubble(turn.deep, ReplyLayer.Deep)
        val status = when (turn.progress) {
            TurnProgress.AwaitingCommit -> "受理確認中"
            TurnProgress.Streaming -> "応答中"
            TurnProgress.Complete -> null
            TurnProgress.Interrupted -> "未完了"
            TurnProgress.Failed -> turn.error ?: "応答エラー"
        }
        if (status != null) {
            Text(status, style = MaterialTheme.typography.bodySmall,
                color = if (turn.progress == TurnProgress.Failed) colors.error else colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReplyBubble(reply: DialogReply, layer: ReplyLayer) {
    if (reply.text.isBlank()) return
    val colors = MaterialTheme.colorScheme
    val card = colors.replyCardColors(layer)
    Surface(
        Modifier.fillMaxWidth(0.94f),
        shape = MaterialTheme.shapes.medium,
        color = card.background,
        contentColor = card.content,
        border = BorderStroke(1.dp, card.border),
    ) {
        Column(Modifier.padding(horizontal = 15.dp, vertical = 10.dp)) {
            Text("Amika", style = MaterialTheme.typography.labelLarge)
            Text(reply.text, style = MaterialTheme.typography.bodyLarge)
            if (!reply.final) {
                Text("仮表示", Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
        }
    }
}
