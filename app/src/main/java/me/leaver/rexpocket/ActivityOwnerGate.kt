package me.leaver.rexpocket

/**
 * Process-local Activity admission, confined to the Android main thread.
 * A non-owner must never obtain the connection-owning ViewModel or render its UI.
 * Release is identity-based so disposal of a refused instance cannot clear the real owner.
 */
internal class ActivityOwnerGate<T : Any> {
    var current: T? = null
        private set

    fun claim(
        candidate: T,
        canReplace: (T) -> Boolean = { false },
        onReplace: (T) -> Unit = {},
    ): Boolean {
        val existing = current
        if (existing != null && existing !== candidate && !canReplace(existing)) return false
        current = candidate
        if (existing != null && existing !== candidate) onReplace(existing)
        return true
    }

    fun release(candidate: T) {
        if (current === candidate) current = null
    }
}
