package com.example.auraamikaxr.dialog

internal enum class DialogConnection { Disconnected, Connecting, Ready, Occupied, Error }

internal enum class TurnProgress { AwaitingCommit, Streaming, Complete, Interrupted, Failed }

internal data class DialogReply(
    val text: String = "",
    val tones: List<String> = emptyList(),
    val final: Boolean = false,
)

internal data class DialogTurn(
    val key: Long,
    val connectionId: Long,
    val turnId: String? = null,
    val userText: String? = null,
    val proactive: Boolean = false,
    val progress: TurnProgress = TurnProgress.Streaming,
    val surface: DialogReply = DialogReply(),
    val deep: DialogReply = DialogReply(),
    val error: String? = null,
    val brainStarted: Boolean = false,
    val mode: String? = null,
) {
    val inProgress: Boolean get() = progress == TurnProgress.Streaming || progress == TurnProgress.AwaitingCommit
}

internal data class DialogState(
    val connection: DialogConnection = DialogConnection.Disconnected,
    val connectionRequested: Boolean = false,
    val conversationPending: Boolean = false,
    val detail: String? = null,
    val turns: List<DialogTurn> = emptyList(),
    val voiceOutput: Boolean = true,
    val recognizing: Boolean = false,
    val interimSpeech: String = "",
) {
    val canSend: Boolean
        get() = connection == DialogConnection.Ready && turns.none { it.progress == TurnProgress.AwaitingCommit }
}
