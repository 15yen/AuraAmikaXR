package com.example.auraamikaxr.avatar

/** Keeps one stage instance while its hosts or their dimensions change. */
internal class StageResource<C, T : Any> {
    private var create: ((C) -> T)? = null
    var current: T? = null
        private set

    fun open(factory: (C) -> T) {
        check(create == null)
        create = factory
    }

    fun mount(context: C): T? = current ?: create?.invoke(context)?.also { current = it }

    fun close(): T? {
        create = null
        val old = current
        current = null
        return old
    }
}
