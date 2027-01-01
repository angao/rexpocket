package me.leaver.rexpocket.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DragReorderTest {
    @Test
    fun `reorderItem moves elements cleanly and ignores invalid or no-op indices`() {
        val items = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), items.reorderItem(0, 2))
        assertEquals(listOf("a", "d", "b", "c"), items.reorderItem(3, 1))
        assertEquals(items, items.reorderItem(1, 1))
        assertEquals(items, items.reorderItem(-1, 2))
        assertEquals(items, items.reorderItem(1, 4))
        assertEquals(emptyList<String>(), emptyList<String>().reorderItem(0, 0))
    }

    @Test
    fun `resolveDragSwap swaps only past neighbor midpoint and adjusts offset across variable heights`() {
        val heights = listOf(100, 120, 80)

        // Below midpoint of row 1 (60px): stays at index 0.
        assertEquals(DragSwapStep(0, 55f), resolveDragSwap(currentIndex = 0, offsetY = 55f, rowHeights = heights))

        // Past midpoint of row 1 (60px) but not past row 2 midpoint: swaps to 1 with remaining offset.
        assertEquals(DragSwapStep(1, -40f), resolveDragSwap(currentIndex = 0, offsetY = 80f, rowHeights = heights))

        // Fast drag down past both row 1 (120) and row 2 midpoint (40): jumps straight to index 2.
        assertEquals(DragSwapStep(2, -10f), resolveDragSwap(currentIndex = 0, offsetY = 190f, rowHeights = heights))

        // Upward drag from index 2 past row 1 (120) and row 0 midpoint (50): jumps to index 0 and clamps above top.
        assertEquals(DragSwapStep(0, 20f), resolveDragSwap(currentIndex = 2, offsetY = -200f, rowHeights = heights))
        assertEquals(DragSwapStep(0, 0f), resolveDragSwap(currentIndex = 2, offsetY = -300f, rowHeights = heights))

        // Boundary drags beyond first/last keep index and offset clamped inside the card.
        assertEquals(DragSwapStep(0, 0f), resolveDragSwap(currentIndex = 0, offsetY = -50f, rowHeights = heights))
        assertEquals(DragSwapStep(2, 0f), resolveDragSwap(currentIndex = 2, offsetY = 90f, rowHeights = heights))
    }

    @Test
    fun `sheet dismiss guard blocks only when dirty and forwards confirmation callback`() {
        val guard = SheetDismissGuard()
        var dirty = false
        var pendingConfirm: (() -> Unit)? = null
        val handler: (onConfirmed: () -> Unit) -> Boolean = { onConfirmed ->
            if (dirty) {
                pendingConfirm = onConfirmed
                false
            } else {
                true
            }
        }
        guard.register(handler)

        var dismissed = false
        assertTrue(guard.allowDismiss { dismissed = true })
        assertFalse(dismissed)
        assertEquals(null, pendingConfirm)

        dirty = true
        assertFalse(guard.allowDismiss { dismissed = true })
        assertFalse(dismissed)
        pendingConfirm?.invoke()
        assertTrue(dismissed)

        // Unregistering a different handler must not clear the active guard.
        guard.unregister { false }
        assertFalse(guard.allowDismiss {})

        // Unregistering the active handler restores immediate dismissal.
        guard.unregister(handler)
        assertTrue(guard.allowDismiss {})
    }
}
