package com.example.auraamikaxr.ui

import com.example.auraamikaxr.dialog.DialogTurn
import com.example.auraamikaxr.dialog.DialogReply
import com.example.auraamikaxr.network.ReplyLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class CompanionCaptionText(
    val entries: List<CompanionCaptionEntry> = emptyList(),
    val partial: String = "",
    val window: Long = 0,
    val revision: Long = 0,
    val fadingOut: Boolean = false,
) {
    val visible get() = (entries.isNotEmpty() && !fadingOut) || partial.isNotBlank()
}

internal data class CompanionCaptionEntry(val text: String, val layer: ReplyLayer)

internal data class CompanionReply(val entries: List<CompanionCaptionEntry>) {
    companion object {
        fun from(turn: DialogTurn?): CompanionReply? {
            if (turn == null) return null
            return listOf(
                CompanionCaptionEntry(turn.surface.captionText(), ReplyLayer.Surface),
                CompanionCaptionEntry(turn.deep.captionText(), ReplyLayer.Deep),
            ).filter { it.text.isNotBlank() }.distinctBy(CompanionCaptionEntry::text)
                .takeIf { it.isNotEmpty() }?.let(::CompanionReply)
        }

        private val controlTags = Regex("【[^【】]*】")

        private fun DialogReply.captionText(): String {
            val visible = text.replace(controlTags, "")
            val danglingOpen = visible.lastIndexOf('【')
            // Streaming chunks can split a tag between two messages.
            return if (!final && danglingOpen > visible.lastIndexOf('】')) {
                visible.substring(0, danglingOpen).trim()
            } else visible.trim()
        }
    }
}

internal class CompanionCaption(private val scope: CoroutineScope) {
    private val mutableState = MutableStateFlow(CompanionCaptionText())
    val state = mutableState.asStateFlow()
    private var previousTurns: List<DialogTurn> = emptyList()
    private val displayedReplies = linkedMapOf<Long, CompanionReply>()
    private var displayedUserTurn: Long? = null
    private var enabled = true
    private var latestPartial = ""
    private var playbackBusy = false
    private var voiceOutput = true
    private var generating = false
    private var atEnd = false
    private var replyTimeout: Job? = null
    private var partialTimeout: Job? = null

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        if (!enabled) {
            clearReply()
            updatePartial("")
        }
    }

    fun update(turns: List<DialogTurn>, voiceOutput: Boolean, playbackBusy: Boolean, partial: String) {
        val replyChanged = updateReplies(turns)
        val stillGenerating = turns.any { it.key in displayedReplies && it.inProgress }
        if (replyChanged || this.playbackBusy != playbackBusy || this.voiceOutput != voiceOutput || generating != stillGenerating) {
            this.playbackBusy = playbackBusy
            this.voiceOutput = voiceOutput
            generating = stillGenerating
            refreshExpiry()
        }
        updatePartial(if (enabled) partial else "")
    }

    fun updateReadingPosition(revision: Long, atEnd: Boolean) {
        if (revision != state.value.revision || this.atEnd == atEnd || state.value.entries.isEmpty()) return
        this.atEnd = atEnd
        refreshExpiry()
    }

    private fun updateReplies(turns: List<DialogTurn>): Boolean {
        if (turns === previousTurns) return false
        val previous = previousTurns
        previousTurns = turns
        if (!enabled) return false

        val newestUserTurn = turns.lastOrNull { it.userText != null && it.turnId != null && !it.proactive }?.key
        val oldByKey = previous.associateBy(DialogTurn::key)
        var newWindow = false
        var changed = false
        for (turn in turns) {
            if (newestUserTurn != null && turn.key < newestUserTurn) continue
            val old = oldByKey[turn.key]
            if (old != null && old.surface == turn.surface && old.deep == turn.deep) continue
            val reply = CompanionReply.from(turn) ?: continue
            if (reply == CompanionReply.from(old)) continue
            if (!changed && (displayedReplies.isEmpty() || displayedUserTurn != newestUserTurn)) {
                displayedReplies.clear()
                displayedUserTurn = newestUserTurn
                newWindow = true
            }
            displayedReplies[turn.key] = reply
            changed = true
        }
        if (!changed) return false
        val entries = displayedReplies.values.flatMap(CompanionReply::entries).distinctBy(CompanionCaptionEntry::text)
        val current = state.value
        if (!newWindow && current.entries == entries) return false
        atEnd = false
        mutableState.value = current.copy(
            entries = entries, window = current.window + if (newWindow) 1 else 0,
            revision = current.revision + 1, fadingOut = false,
        )
        return true
    }

    private fun refreshExpiry() {
        replyTimeout?.cancel()
        replyTimeout = null
        mutableState.update { it.copy(fadingOut = false) }
        if (!atEnd || generating || (voiceOutput && playbackBusy) || state.value.entries.isEmpty()) return
        replyTimeout = scope.launch {
            delay(if (voiceOutput) 3_500 else 4_000)
            mutableState.update { it.copy(fadingOut = true) }
            delay(FADE_MS.toLong())
            clearReply()
        }
    }

    private fun clearReply() {
        replyTimeout?.cancel()
        replyTimeout = null
        displayedReplies.clear()
        displayedUserTurn = null
        atEnd = false
        mutableState.update { it.copy(entries = emptyList(), fadingOut = false) }
    }

    private fun updatePartial(partial: String) {
        if (partial != latestPartial) {
            latestPartial = partial
            partialTimeout?.cancel()
            mutableState.update { it.copy(partial = partial) }
            if (partial.isNotBlank()) {
                partialTimeout = scope.launch {
                    delay(2_000)
                    mutableState.update { it.copy(partial = "") }
                }
            }
        }
    }

    companion object {
        const val FADE_MS = 200
    }
}
