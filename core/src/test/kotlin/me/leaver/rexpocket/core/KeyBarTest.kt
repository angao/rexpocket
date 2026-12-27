package me.leaver.rexpocket.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyBarTest {
    @Test
    fun defaultsPreserveCanonicalOrder() {
        val base = defaultKeyBarItems()
        assertEquals(
            listOf(
                BuiltinKey.Escape,
                BuiltinKey.Tab,
                BuiltinKey.Ctrl,
                BuiltinKey.CtrlC,
                BuiltinKey.Enter,
                BuiltinKey.Slash,
                BuiltinKey.Minus,
                BuiltinKey.Pipe,
                BuiltinKey.Tilde,
                BuiltinKey.Paste,
                BuiltinKey.Attach,
            ).map { KeyBarItem.Builtin(it) },
            base,
        )
    }

    @Test
    fun codecRoundTripsBuiltinsCustomTextAndCustomShortcuts() {
        val original = listOf(
            KeyBarItem.Builtin(BuiltinKey.Escape),
            KeyBarItem.Builtin(BuiltinKey.ShiftTab),
            KeyBarItem.Custom(
                id = "custom-1",
                label = "&&",
                action = CustomKeyAction.Text(" && "),
            ),
            KeyBarItem.Custom(
                id = "custom-2",
                label = "C-b",
                action = CustomKeyAction.Key(
                    code = "key_b",
                    mods = setOf(Mod.Ctrl),
                    text = "b",
                    codepoint = 'b'.code,
                ),
            ),
            KeyBarItem.Custom(
                id = "custom-3",
                label = "F2",
                action = CustomKeyAction.Key(
                    code = "f2",
                    mods = setOf(Mod.Alt, Mod.Shift),
                ),
            ),
        )

        val encoded = KeyBarCodec.encode(original)
        val decoded = KeyBarCodec.decode(encoded)

        assertNotNull(decoded)
        assertEquals(5, decoded!!.size)
        assertEquals(original[0], decoded[0])
        assertEquals(original[1], decoded[1])
        assertEquals(original[2], decoded[2])
        assertEquals(original[3], decoded[3])
        // Modifier wire order is normalized to shift+alt.
        assertEquals(
            KeyBarItem.Custom(
                id = "custom-3",
                label = "F2",
                action = CustomKeyAction.Key(code = "f2", mods = setOf(Mod.Shift, Mod.Alt)),
            ),
            decoded[4],
        )
    }

    @Test
    fun codecHandlesCorruptUnknownAndDuplicateEntries() {
        assertNull(KeyBarCodec.decode("not json"))
        assertNull(KeyBarCodec.decode("{}"))
        assertEquals(emptyList<KeyBarItem>(), KeyBarCodec.decode("[]"))

        val raw = """
            [
              {"type":"builtin","key":"escape"},
              {"type":"builtin","key":"escape"},
              {"type":"builtin","key":"unknown_future_key"},
              {"type":"text","id":"","label":"bad","text":"x"},
              {"type":"text","id":"t1","label":"","text":"../"},
              {"type":"text","id":"t1","label":"dup","text":"dup"},
              {"type":"text","id":"t2","label":"empty","text":""},
              {"type":"shortcut","id":"s1","label":"","code":"key_x","mods":"alt+ctrl","text":"x","codepoint":120},
              {"type":"shortcut","id":"s2","label":"bad","code":""}
            ]
        """.trimIndent()

        val decoded = KeyBarCodec.decode(raw)
        assertEquals(
            listOf(
                KeyBarItem.Builtin(BuiltinKey.Escape),
                KeyBarItem.Custom("t1", "../", CustomKeyAction.Text("../")),
                KeyBarItem.Custom(
                    "s1",
                    "C-A-X",
                    CustomKeyAction.Key(
                        code = "key_x",
                        mods = setOf(Mod.Ctrl, Mod.Alt),
                        text = "x",
                        codepoint = 'x'.code,
                    ),
                ),
            ),
            decoded,
        )
    }

    @Test
    fun everyBuiltinSymbolProducesItsExpectedCharacterEvent() {
        val none = KeyModifiers()
        val symbolBuiltins = BuiltinKey.entries.filter { it.category == KeyBarCategory.Symbols }
        assertTrue(symbolBuiltins.isNotEmpty())
        for (builtin in symbolBuiltins) {
            val press = builtin.press
            assertNotNull("Missing KeyPress for $builtin", press)
            val event = none.event(press!!, builtin.ownMods)
            assertEquals("Wrong rendered character for $builtin", builtin.shortLabel, event.text)
        }
    }

    @Test
    fun listMutationsReorderToggleUpsertAndRemoveCleanly() {
        val initial = listOf(
            KeyBarItem.Builtin(BuiltinKey.Escape),
            KeyBarItem.Builtin(BuiltinKey.Tab),
            KeyBarItem.Builtin(BuiltinKey.Ctrl),
        )

        assertEquals(
            listOf(
                KeyBarItem.Builtin(BuiltinKey.Tab),
                KeyBarItem.Builtin(BuiltinKey.Escape),
                KeyBarItem.Builtin(BuiltinKey.Ctrl),
            ),
            initial.moveItem(0, 1),
        )
        assertEquals(initial, initial.moveItem(-1, 1))
        assertEquals(initial, initial.moveItem(0, 5))

        val withShift = initial.toggleBuiltin(BuiltinKey.Shift)
        assertTrue(withShift.hasBuiltin(BuiltinKey.Shift))
        assertEquals(setOf(Mod.Ctrl, Mod.Shift), withShift.activeModifiers())

        val withoutShift = withShift.toggleBuiltin(BuiltinKey.Shift)
        assertFalse(withoutShift.hasBuiltin(BuiltinKey.Shift))
        assertEquals(setOf(Mod.Ctrl), withoutShift.activeModifiers())

        val custom = KeyBarItem.Custom("c1", "&&", CustomKeyAction.Text("&&"))
        val added = initial.upsertCustom(custom)
        assertEquals(4, added.size)
        val updated = added.upsertCustom(custom.copy(label = "AND"))
        assertEquals(4, updated.size)
        assertEquals("AND", (updated.last() as KeyBarItem.Custom).label)
        assertEquals(initial, updated.removeById("c1"))
    }

    @Test
    fun shortcutCharResolutionNormalizesLettersAndShiftedSymbols() {
        assertEquals(KeyPress("key_b", 'b'.code, text = "b"), shortcutKeyPressForChar('B'))
        assertEquals(KeyPress("key_b", 'b'.code, text = "b"), shortcutKeyPressForChar('b'))
        assertEquals(KeyPress("digit_5", '5'.code, text = "5"), shortcutKeyPressForChar('5'))
        assertEquals(KeyPress("backslash", '\\'.code, shifted = true, text = "\\"), shortcutKeyPressForChar('|'))
        assertNull(shortcutKeyPressForChar('中'))

        assertEquals("C-S-B", defaultShortcutLabel(setOf(Mod.Ctrl, Mod.Shift), "B"))
        assertEquals("A-F2", defaultShortcutLabel(setOf(Mod.Alt), "F2"))
        assertEquals("␣", defaultCustomTextLabel("   "))
        assertEquals(
            "Ctrl+Alt+B",
            describeShortcutAction(CustomKeyAction.Key("key_b", setOf(Mod.Ctrl, Mod.Alt), "b", 'b'.code)),
        )
        val dollarPress = shortcutKeyPressForChar('$')!!
        val ctrlDollar = CustomKeyAction.Key(
            code = dollarPress.code,
            mods = setOf(Mod.Ctrl),
            text = dollarPress.text,
            codepoint = dollarPress.codepoint,
            shifted = dollarPress.shifted,
        )
        assertEquals("$", shortcutKeyDisplayName(ctrlDollar))
        assertEquals("Ctrl+$", describeShortcutAction(ctrlDollar))
    }

    @Test
    fun lastCodePointTextPreservesSurrogatePairsAndClampsRepeatedInput() {
        assertEquals("", lastCodePointText(""))
        assertEquals("a", lastCodePointText("a"))
        assertEquals("a", lastCodePointText("aa"))
        assertEquals("b", lastCodePointText("ab"))
        assertEquals("中", lastCodePointText("a中"))
        assertEquals("😀", lastCodePointText("😀"))
        assertEquals("😀", lastCodePointText("a😀"))
        assertEquals("", lastCodePointText("\uD83D"))
        assertEquals("", lastCodePointText("\uDE00"))
        assertEquals("x", lastCodePointText("x\uD83D"))
        assertEquals("a😀😀😀😀", defaultCustomTextLabel("a😀😀😀😀"))
        assertEquals("a😀😀😀😀😀😀😀", defaultCustomTextLabel("a😀😀😀😀😀😀😀😀"))
        assertEquals("␣", defaultCustomTextLabel("\uD83D\uDE00".take(1)))
    }

    @Test
    fun everyBuiltinKeyHasConsistentActionMetadata() {
        val toolKeys = setOf(BuiltinKey.Paste, BuiltinKey.Attach)
        for (builtin in BuiltinKey.entries) {
            when {
                builtin in toolKeys -> {
                    assertNull("Tool $builtin should not define press", builtin.press)
                    assertNull("Tool $builtin should not define modifier", builtin.modifier)
                }

                builtin.modifier != null -> {
                    assertNull("Modifier $builtin should not define press", builtin.press)
                }

                else -> {
                    assertNotNull("Key $builtin must define press", builtin.press)
                }
            }
        }
    }

    @Test
    fun decodeRejectsCustomItemCollidingWithBuiltinId() {
        val raw = """[
            {"type":"text","id":"builtin:escape","label":"Fake","text":"x"},
            {"type":"shortcut","id":"builtin:tab","label":"FakeTab","code":"tab"},
            {"type":"builtin","key":"escape"}
        ]"""
        val decoded = KeyBarCodec.decode(raw)!!
        assertEquals(1, decoded.size)
        assertEquals(KeyBarItem.Builtin(BuiltinKey.Escape), decoded.single())
    }
}
