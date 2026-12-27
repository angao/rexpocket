package me.leaver.rexpocket.ui

import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.data.SavedHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAddMenuTest {
    private val hostA = SavedHost(id = "host-a", label = "devbox-cn", host = "10.0.0.1", port = 7297, plaintext = true)
    private val hostB =
        SavedHost(id = "host-b", label = "MacBook Pro", host = "10.0.0.2", port = 7297, plaintext = true)
    private val hostC = SavedHost(id = "host-c", label = "empty-host", host = "10.0.0.3", port = 7297, plaintext = true)

    private val sessionSandbox = ListedSession(id = "s-1", label = "sandbox")
    private val sessionTidal = ListedSession(id = "s-2", label = "tidal-tundra")
    private val sessionCached = ListedSession(id = "s-3", label = "cached-shell")

    @Test
    fun `session groups prefer live sessions, keep reconnecting views, fall back to cache, and omit empty hosts`() {
        val states = mapOf(
            hostA.id to PocketState(
                phase = Phase.Live,
                sessions = listOf(sessionSandbox),
            ),
            hostB.id to PocketState(
                phase = Phase.Reconnecting,
                sessions = listOf(sessionTidal),
                views = mapOf(
                    sessionTidal.id to SessionView(
                        revision = 1L,
                        sessionId = sessionTidal.id,
                        label = sessionTidal.label,
                        activeWindowId = null,
                        windows = emptyList(),
                    ),
                ),
            ),
            hostC.id to PocketState(phase = Phase.Idle),
        )
        val cached = mapOf(
            hostA.id to listOf(sessionCached),
            hostB.id to emptyList(),
            hostC.id to emptyList(),
        )

        val groups = buildAddMenuSessionGroups(
            hosts = listOf(hostA, hostB, hostC),
            hostStates = states,
            cachedSessions = { cached[it].orEmpty() },
        )

        assertEquals(
            listOf(
                AddMenuSessionGroup(hostA, listOf(sessionSandbox)),
                AddMenuSessionGroup(hostB, listOf(sessionTidal)),
            ),
            groups,
        )
    }

    @Test
    fun `disconnected, failed, or reconnecting hosts without views fall back to cached sessions`() {
        val states = mapOf(
            hostB.id to PocketState(phase = Phase.Failed, sessions = emptyList()),
            hostC.id to PocketState(phase = Phase.Reconnecting, sessions = listOf(sessionTidal), views = emptyMap()),
        )
        val cached = mapOf(
            hostA.id to listOf(sessionCached),
            hostB.id to listOf(sessionSandbox),
            hostC.id to listOf(sessionCached),
        )
        val groups = buildAddMenuSessionGroups(
            hosts = listOf(hostA, hostB, hostC),
            hostStates = states,
            cachedSessions = { cached[it].orEmpty() },
        )

        assertEquals(
            listOf(
                AddMenuSessionGroup(hostA, listOf(sessionCached)),
                AddMenuSessionGroup(hostB, listOf(sessionSandbox)),
                AddMenuSessionGroup(hostC, listOf(sessionCached)),
            ),
            groups,
        )
    }

    @Test
    fun `bottom-right add menu opens upward above trigger and aligns to trailing edge in LTR and RTL`() {
        val ltr = PopoverPlacement.compute(
            anchorLeft = 324f,
            anchorTop = 766f - 12f,
            anchorRight = 374f,
            anchorBottom = 816f + 12f,
            menuWidth = 268,
            menuHeight = 220,
            rootWidth = 390,
            rootHeight = 844,
            safeLeft = 12,
            safeTop = 48,
            safeRightInset = 12,
            safeBottomInset = 24,
            alignment = PopoverAlignment.End,
            isRtl = false,
        )
        assertTrue(ltr.opensUp)
        assertFalse(ltr.alignLeft)
        assertEquals(374 - 268, ltr.x)
        assertEquals(754 - 220, ltr.y)

        val rtl = PopoverPlacement.compute(
            anchorLeft = 16f,
            anchorTop = 766f - 12f,
            anchorRight = 66f,
            anchorBottom = 816f + 12f,
            menuWidth = 268,
            menuHeight = 220,
            rootWidth = 390,
            rootHeight = 844,
            safeLeft = 12,
            safeTop = 48,
            safeRightInset = 12,
            safeBottomInset = 24,
            alignment = PopoverAlignment.End,
            isRtl = true,
        )
        assertTrue(rtl.opensUp)
        assertTrue(rtl.alignLeft)
        assertEquals(16, rtl.x)
        assertEquals(754 - 220, rtl.y)

        val centered = PopoverPlacement.compute(
            anchorLeft = 40f,
            anchorTop = 400f,
            anchorRight = 350f,
            anchorBottom = 464f,
            menuWidth = 280,
            menuHeight = 200,
            rootWidth = 390,
            rootHeight = 844,
            safeLeft = 12,
            safeTop = 48,
            safeRightInset = 12,
            safeBottomInset = 24,
            alignment = PopoverAlignment.Center,
            isRtl = false,
        )
        assertEquals((40 + 350 - 280) / 2, centered.x)
    }
}
