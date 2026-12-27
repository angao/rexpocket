package me.leaver.rexpocket.terminal

import me.leaver.rexpocket.data.ClipboardReadPolicy

/** Identifies the host session a temporary clipboard-read grant applies to. */
data class ClipboardReadScope(val hostId: String, val sessionId: String)

enum class ClipboardReadDecision { Allow, Deny, Prompt }

/**
 * Mediates program-initiated clipboard reads (OSC 52 / OSC 5522) across the emulator worker thread
 * and the UI thread.
 *
 * When the policy is [ClipboardReadPolicy.Ask], the first read request for a session is denied and
 * returns [ClipboardReadDecision.Prompt] once so the UI can ask the user without blocking the
 * synchronous libghostty-vt callback. Repeated requests while the prompt is open return
 * [ClipboardReadDecision.Deny] until the user decides.
 */
internal class ClipboardReadGate {
    private val lock = Any()
    // Maps each prompted scope to whether reads are allowed (`true`) or denied / awaiting prompt (`false`).
    private val allowedByScope = HashMap<ClipboardReadScope, Boolean>()

    fun evaluate(scope: ClipboardReadScope, policy: ClipboardReadPolicy): ClipboardReadDecision =
        synchronized(lock) {
            when (policy) {
                ClipboardReadPolicy.Always -> ClipboardReadDecision.Allow
                ClipboardReadPolicy.Off -> ClipboardReadDecision.Deny
                ClipboardReadPolicy.Ask -> when (allowedByScope[scope]) {
                    true -> ClipboardReadDecision.Allow
                    false -> ClipboardReadDecision.Deny
                    null -> {
                        allowedByScope[scope] = false
                        ClipboardReadDecision.Prompt
                    }
                }
            }
        }

    fun allowForSession(scope: ClipboardReadScope) = synchronized(lock) {
        allowedByScope[scope] = true
    }

    fun denyForSession(scope: ClipboardReadScope) = synchronized(lock) {
        allowedByScope[scope] = false
    }

    fun clearHost(hostId: String) = synchronized(lock) {
        allowedByScope.keys.removeAll { it.hostId == hostId }
    }

    fun clearAll() = synchronized(lock) {
        allowedByScope.clear()
    }
}
