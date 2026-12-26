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
    private enum class ScopeState { Pending, Allowed, Denied }

    private val lock = Any()
    private val states = HashMap<ClipboardReadScope, ScopeState>()

    fun evaluate(scope: ClipboardReadScope, policy: ClipboardReadPolicy): ClipboardReadDecision =
        synchronized(lock) {
            when (policy) {
                ClipboardReadPolicy.Always -> ClipboardReadDecision.Allow
                ClipboardReadPolicy.Off -> ClipboardReadDecision.Deny
                ClipboardReadPolicy.Ask -> when (states[scope]) {
                    ScopeState.Allowed -> ClipboardReadDecision.Allow
                    ScopeState.Denied, ScopeState.Pending -> ClipboardReadDecision.Deny
                    null -> {
                        states[scope] = ScopeState.Pending
                        ClipboardReadDecision.Prompt
                    }
                }
            }
        }

    fun allowForSession(scope: ClipboardReadScope) = synchronized(lock) {
        states[scope] = ScopeState.Allowed
    }

    fun denyForSession(scope: ClipboardReadScope) = synchronized(lock) {
        states[scope] = ScopeState.Denied
    }

    fun clearHost(hostId: String) = synchronized(lock) {
        states.keys.removeAll { it.hostId == hostId }
    }

    fun clearAll() = synchronized(lock) {
        states.clear()
    }
}
