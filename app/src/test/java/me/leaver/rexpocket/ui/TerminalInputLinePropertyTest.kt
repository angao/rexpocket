package me.leaver.rexpocket.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Property tests for [TerminalInputLine] covering surrogate safety, Java 17 extended grapheme
 * clusters (1da02c4), CJK composition (4e49012), and control-character clipping.
 */
class TerminalInputLinePropertyTest {

    @Test
    fun randomEditsAndCompositionsNeverSplitSurrogatesOrProduceOutOfBoundsOffsets() {
        val rng = Random(20250112L)
        val tokens = listOf(
            "a", "bc", " ", "\n", "\r",
            "你", "好世界",
            "e\u0301", // combining mark
            "👍", "👍🏽", // surrogate + skin tone
            "🇺🇸", // regional indicator pair
            "👨‍👩‍👧‍👦", // ZWJ sequence
        )

        repeat(150) { trial ->
            var line = TerminalInputLine()
            var editor = ""
            repeat(30) { step ->
                val token = tokens[rng.nextInt(tokens.size)]
                // Pick a valid non-surrogate-splitting edit range in editor
                val validBounds = (0..editor.length).filter { !editor.splitsSurrogate(it) }
                val a = validBounds[rng.nextInt(validBounds.size)]
                val b = validBounds[rng.nextInt(validBounds.size)]
                val start = minOf(a, b)
                val end = maxOf(a, b)
                val updated = editor.replaceRange(start, end, token)

                val edit = if (rng.nextInt(3) == 0 && updated.isNotEmpty()) {
                    val uBounds = (0..updated.length).filter { !updated.splitsSurrogate(it) }
                    val c1 = uBounds[rng.nextInt(uBounds.size)]
                    val c2 = uBounds[rng.nextInt(uBounds.size)]
                    val cs = minOf(c1, c2)
                    val ce = maxOf(c1, c2)
                    if (ce > cs) {
                        line.compose(updated, cs, ce, lastCommit = null)
                    } else {
                        line.edit(updated, cs)
                    }
                } else {
                    val uBounds = (0..updated.length).filter { !updated.splitsSurrogate(it) }
                    val sel = if (rng.nextBoolean()) uBounds[rng.nextInt(uBounds.size)] else null
                    line.edit(updated, sel)
                }

                // Invariants on the returned edit and new line
                assertTrue("trial=$trial step=$step backspaces >= 0", edit.backspaces >= 0)
                assertTrue("trial=$trial step=$step from..until in bounds", edit.from in 0..edit.until && edit.until <= updated.length)
                assertFalse("trial=$trial step=$step from splits surrogate", updated.splitsSurrogate(edit.from))
                assertFalse("trial=$trial step=$step until splits surrogate", updated.splitsSurrogate(edit.until))
                assertTrue("trial=$trial step=$step cursor in bounds", edit.line.cursor in 0..edit.line.text.length)
                assertFalse("trial=$trial step=$step cursor splits surrogate", edit.line.text.splitsSurrogate(edit.line.cursor))

                editor = updated.substring(edit.from, edit.until)
                line = edit.line
            }
        }
    }
}
