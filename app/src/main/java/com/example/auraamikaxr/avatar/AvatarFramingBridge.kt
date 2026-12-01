package com.example.auraamikaxr.avatar

/** Dispatches framing changes to the existing stage and keeps the latest choice across its lifecycle. */
internal class AvatarFramingBridge {
    var value = AvatarFraming()
        private set

    private var evaluate: ((FramingPreset, String) -> Unit)? = null

    fun update(next: AvatarFraming) {
        if (next == value) return
        value = next
        dispatch()
    }

    fun ready(evaluate: (FramingPreset, String) -> Unit) {
        this.evaluate = evaluate
        dispatch()
    }

    fun detach() {
        evaluate = null
    }

    private fun dispatch() {
        evaluate?.invoke(value.preset, "window.AuraStage?.setFraming(${value.bridgeJson()})")
    }
}
