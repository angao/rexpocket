package me.leaver.rexpocket.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyModifiersTest {
    @Test
    fun unmappedImeCommitsConsumeOnceButPreserveLocks() {
        for (text in listOf("中文", "ab", "§")) {
            val mods = KeyModifiers().tap(Mod.Shift, 1_000)
                .tap(Mod.Alt, 1_000).tap(Mod.Alt, 1_100)
            assertNull(keyPressFor(text))
            val after = mods.afterTextCommit(text)
            assertEquals(Latch.Off, after[Mod.Shift])
            assertEquals(Latch.Locked, after[Mod.Alt])
        }
        val once = KeyModifiers().tap(Mod.Shift, 1_000)
        assertEquals(once, once.afterTextCommit(""))
    }

    @Test
    fun optionalShiftWorksForTabAndArrowWithoutConsumingText() {
        for (code in listOf("tab", "arrow_up", "enter")) {
            val once = KeyModifiers().tap(Mod.Shift, 1_000)
            val event = once.event(KeyPress(code, 0))
            assertEquals("shift", event.mods)
            assertEquals("", event.consumedMods)
            assertEquals(Latch.Off, once.consume()[Mod.Shift])
        }
    }

    @Test
    fun lockedShiftSurvivesRepeatedArrows() {
        var mods = KeyModifiers().tap(Mod.Shift, 1_000).tap(Mod.Shift, 1_100)
        repeat(5) {
            assertEquals("shift", mods.event(KeyPress("arrow_up", 0)).mods)
            mods = mods.consume()
        }
        assertEquals(Latch.Locked, mods[Mod.Shift])
    }

    private val anyKey = KeyPress("tab", 0)

    @Test
    fun aTapArmsAModifierForOneKey() {
        val armed = KeyModifiers().tap(Mod.Ctrl, now = 1_000)
        assertEquals(Latch.Once, armed[Mod.Ctrl])
        assertEquals("ctrl", armed.event(anyKey).mods)
        val used = armed.consume()
        assertEquals(Latch.Off, used[Mod.Ctrl])
        assertEquals("", used.event(anyKey).mods)
    }

    @Test
    fun aSecondTapSoonAfterLocksAndALaterTapUnlocks() {
        val locked = KeyModifiers().tap(Mod.Shift, now = 1_000).tap(Mod.Shift, now = 1_200)
        assertEquals(Latch.Locked, locked[Mod.Shift])
        assertEquals(Latch.Locked, locked.consume()[Mod.Shift])
        assertEquals(Latch.Off, locked.tap(Mod.Shift, now = 5_000)[Mod.Shift])
    }

    @Test
    fun aSlowSecondTapDisarms() {
        val off = KeyModifiers().tap(Mod.Alt, now = 1_000).tap(Mod.Alt, now = 2_000)
        assertEquals(Latch.Off, off[Mod.Alt])
    }

    @Test
    fun modifiersAreJoinedInRexOrder() {
        val all = KeyModifiers().tap(Mod.Alt, now = 1).tap(Mod.Ctrl, now = 1).tap(Mod.Shift, now = 1)
        assertEquals("shift+ctrl+alt", all.event(anyKey).mods)
        // A key that carries its own modifier, such as a C-r shortcut, adds to the armed ones once.
        assertEquals("ctrl+alt", KeyModifiers().tap(Mod.Alt, now = 1).event(anyKey, setOf(Mod.Ctrl)).mods)
        assertEquals("ctrl", KeyModifiers().tap(Mod.Ctrl, now = 1).event(anyKey, setOf(Mod.Ctrl)).mods)
    }

    @Test
    fun consumingKeepsLockedModifiers() {
        val mixed = KeyModifiers().tap(Mod.Ctrl, now = 1).tap(Mod.Ctrl, now = 2).tap(Mod.Shift, now = 3)
        assertEquals("ctrl", mixed.consume().event(anyKey).mods)
    }

    @Test
    fun typedCharactersBecomePhysicalKeys() {
        assertEquals(KeyPress("key_r", 'r'.code, text = "r"), keyPressFor("r"))
        assertEquals(KeyPress("key_r", 'r'.code, shifted = true, text = "R"), keyPressFor("R"))
        assertEquals(KeyPress("digit_4", '4'.code, text = "4"), keyPressFor("4"))
        assertEquals(KeyPress("digit_4", '4'.code, shifted = true, text = "4"), keyPressFor("$"))
        assertEquals(KeyPress("enter", '\r'.code), keyPressFor("\r"))
        assertEquals(KeyPress("space", ' '.code, text = " "), keyPressFor(" "))
        assertEquals(KeyPress("slash", '/'.code, text = "/"), keyPressFor("/"))
        assertEquals(KeyPress("slash", '/'.code, shifted = true, text = "/"), keyPressFor("?"))
        assertEquals(KeyPress("minus", '-'.code, shifted = true, text = "-"), keyPressFor("_"))
        assertEquals(KeyPress("backspace", 0x7f), keyPressFor("\u007f"))
    }

    // Rex makes a printable character only from the key's text: a letter sent without it, even with
    // shift held, reaches the program as nothing at all.
    @Test
    fun aPrintableKeyCarriesTheCharacterItMakes() {
        val none = KeyModifiers()
        assertEquals(KeyEvent("slash", "", "", "/", '/'.code), none.event(keyPressFor("/")!!))
        val shift = KeyModifiers().tap(Mod.Shift, now = 1)
        assertEquals(KeyEvent("key_x", "shift", "shift", "X", 'x'.code), shift.event(keyPressFor("x")!!))
        assertEquals(KeyEvent("digit_4", "shift", "shift", "$", '4'.code), shift.event(keyPressFor("4")!!))
        // A capital from the keyboard is shift on its own.
        assertEquals(KeyEvent("key_x", "shift", "shift", "X", 'x'.code), none.event(keyPressFor("X")!!))
    }

    @Test
    fun controlAndAltKeepTheUnshiftedCharacter() {
        val ctrl = KeyModifiers().tap(Mod.Ctrl, now = 1)
        assertEquals(KeyEvent("key_r", "ctrl", "", "r", 'r'.code), ctrl.event(keyPressFor("r")!!))
        assertEquals(KeyEvent("minus", "shift+ctrl", "shift", "_", '-'.code), ctrl.event(keyPressFor("_")!!))
        val alt = KeyModifiers().tap(Mod.Alt, now = 1)
        assertEquals(KeyEvent("key_b", "alt", "", "b", 'b'.code), alt.event(keyPressFor("b")!!))
        assertEquals(KeyEvent("slash", "shift+alt", "shift", "?", '/'.code), alt.event(keyPressFor("?")!!))
        // A chord from the ctrl grid brings its own ctrl.
        assertEquals(
            KeyEvent("key_c", "ctrl", "", "c", 'c'.code),
            KeyModifiers().event(keyPressFor("c")!!, own = setOf(Mod.Ctrl)),
        )
    }

    @Test
    fun keysWithoutACharacterSendNoText() {
        val shift = KeyModifiers().tap(Mod.Shift, now = 1)
        assertEquals(KeyEvent("tab", "shift", "", "", 0), shift.event(KeyPress("tab", 0)))
        assertEquals(KeyEvent("enter", "shift", "", "", '\r'.code), shift.event(keyPressFor("\r")!!))
    }

    @Test
    fun textThatIsNotOneKeyStaysText() {
        assertNull(keyPressFor("ab"))
        assertNull(keyPressFor("§"))
        assertNull(keyPressFor("中"))
        assertNull(keyPressFor("\u001b[A"))
        assertNull(keyPressFor(""))
    }

    @Test
    fun modifiersPreserveValueEqualityConsumeAndAllWireMasks() {
        val a = KeyModifiers().tap(Mod.Ctrl, now = 100).tap(Mod.Alt, now = 200).tap(Mod.Alt, now = 300)
        val b = KeyModifiers().tap(Mod.Ctrl, now = 100).tap(Mod.Alt, now = 200).tap(Mod.Alt, now = 300)
        val c = KeyModifiers().tap(Mod.Ctrl, now = 999).tap(Mod.Alt, now = 200).tap(Mod.Alt, now = 300)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertEquals(false, a == c)

        assertEquals(false, KeyModifiers().any)
        assertEquals(true, a.any)
        val consumed = a.consume()
        assertEquals(Latch.Off, consumed[Mod.Ctrl])
        assertEquals(Latch.Locked, consumed[Mod.Alt])
        // Consuming when only Locked modifiers remain is a no-op returning the same instance.
        org.junit.Assert.assertSame(consumed, consumed.consume())
        val unlocked = consumed.tap(Mod.Alt, now = 500)
        assertEquals(false, unlocked.any)

        assertEquals("", formatModsWire(emptySet()))
        assertEquals("shift", formatModsWire(setOf(Mod.Shift)))
        assertEquals("ctrl", formatModsWire(setOf(Mod.Ctrl)))
        assertEquals("alt", formatModsWire(setOf(Mod.Alt)))
        assertEquals("shift+ctrl", formatModsWire(setOf(Mod.Shift, Mod.Ctrl)))
        assertEquals("shift+alt", formatModsWire(setOf(Mod.Shift, Mod.Alt)))
        assertEquals("ctrl+alt", formatModsWire(setOf(Mod.Ctrl, Mod.Alt)))
        assertEquals("shift+ctrl+alt", formatModsWire(setOf(Mod.Shift, Mod.Ctrl, Mod.Alt)))
    }
}
