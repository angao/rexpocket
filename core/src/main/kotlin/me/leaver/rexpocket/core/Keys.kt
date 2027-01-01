package me.leaver.rexpocket.core

// The modifier keys of the key row, and how a typed character becomes a key Rex can modify.

/** A modifier on the key row, in the order Rex writes them in a key's `mods`. */
enum class Mod(val wire: String) { Shift("shift"), Ctrl("ctrl"), Alt("alt") }

private val MODS_WIRE = arrayOf(
    "",
    "shift",
    "ctrl",
    "shift+ctrl",
    "alt",
    "shift+alt",
    "ctrl+alt",
    "shift+ctrl+alt",
)

/** Joins [mods] in canonical Rex modifier order (`shift+ctrl+alt`). */
fun formatModsWire(mods: Set<Mod>): String {
    if (mods.isEmpty()) return ""
    var mask = 0
    if (Mod.Shift in mods) mask = mask or 1
    if (Mod.Ctrl in mods) mask = mask or 2
    if (Mod.Alt in mods) mask = mask or 4
    return MODS_WIRE[mask]
}

internal fun parseModSet(mods: String): Set<Mod> {
    if (mods.isBlank()) return emptySet()
    val parts = mods.split('+').map { it.trim().lowercase() }.toSet()
    return Mod.entries.filterTo(LinkedHashSet()) { it.wire in parts }
}

/** Off; on for the next key only; or on until tapped again. */
enum class Latch { Off, Once, Locked }

/**
 * The modifiers the key row holds. A tap turns one on for the next key, a second tap soon after
 * keeps it on, and a tap on a held one lets it go - the way a phone keyboard's shift works.
 */
@ConsistentCopyVisibility
data class KeyModifiers private constructor(
    private val shift: Latch,
    private val ctrl: Latch,
    private val alt: Latch,
    private val shiftAt: Long,
    private val ctrlAt: Long,
    private val altAt: Long,
) {
    constructor() : this(Latch.Off, Latch.Off, Latch.Off, NO_TAP, NO_TAP, NO_TAP)

    operator fun get(mod: Mod): Latch = when (mod) {
        Mod.Shift -> shift
        Mod.Ctrl -> ctrl
        Mod.Alt -> alt
    }

    val any: Boolean get() = shift != Latch.Off || ctrl != Latch.Off || alt != Latch.Off

    fun tap(mod: Mod, now: Long): KeyModifiers {
        val lastAt = when (mod) {
            Mod.Shift -> shiftAt
            Mod.Ctrl -> ctrlAt
            Mod.Alt -> altAt
        }
        val next = when (get(mod)) {
            Latch.Off -> Latch.Once
            Latch.Once -> if (now - lastAt < DOUBLE_TAP_MS) Latch.Locked else Latch.Off
            Latch.Locked -> Latch.Off
        }
        return when (mod) {
            Mod.Shift -> copy(shift = next, shiftAt = now)
            Mod.Ctrl -> copy(ctrl = next, ctrlAt = now)
            Mod.Alt -> copy(alt = next, altAt = now)
        }
    }

    /** After a key: the modifiers that were on for it alone are off again. */
    fun consume(): KeyModifiers {
        val s = if (shift == Latch.Once) Latch.Off else shift
        val c = if (ctrl == Latch.Once) Latch.Off else ctrl
        val a = if (alt == Latch.Once) Latch.Off else alt
        return if (s == shift && c == ctrl && a == alt) this else copy(shift = s, ctrl = c, alt = a)
    }

    /** A non-key IME commit consumes one-shot modifiers, but empty input is not a key. */
    fun afterTextCommit(text: String): KeyModifiers = if (text.isEmpty()) this else consume()

    /**
     * [press] as Rex's `client.key` wants it, with these modifiers and the ones it carries itself.
     * Rex makes a printable character only from the key's text, so a printable key always sends its
     * character: shifted, with shift marked as used for it, when shift is on.
     */
    fun event(press: KeyPress, own: Set<Mod> = emptySet()): KeyEvent {
        var mask = 0
        if (press.shifted || shift != Latch.Off) mask = mask or 1
        if (ctrl != Latch.Off) mask = mask or 2
        if (alt != Latch.Off) mask = mask or 4
        if (own.isNotEmpty()) {
            if (Mod.Shift in own) mask = mask or 1
            if (Mod.Ctrl in own) mask = mask or 2
            if (Mod.Alt in own) mask = mask or 4
        }
        val shifted = (mask and 1) != 0
        val mods = MODS_WIRE[mask]
        val base = press.text.lowercase()
        val text = if (base.isEmpty()) {
            ""
        } else if (shifted) {
            shiftPrintable(base)
        } else {
            base
        }
        val consumed = if (shifted && text.isNotEmpty()) Mod.Shift.wire else ""
        return KeyEvent(press.code, mods, consumed, text, press.codepoint)
    }

    private companion object {
        /** Two taps closer than this hold the modifier, as the platform's double tap does. */
        const val DOUBLE_TAP_MS = 320L
        const val NO_TAP = Long.MIN_VALUE / 2
    }
}

/**
 * One key on a US layout: Rex's name for it, the character it makes without shift as a code point,
 * and as [text] when it prints one. [shifted] says the keyboard typed it with shift, as a capital.
 */
data class KeyPress(val code: String, val codepoint: Int, val shifted: Boolean = false, val text: String = "")

/** The fields of one `client.key` press. */
data class KeyEvent(val code: String, val mods: String, val consumedMods: String, val text: String, val codepoint: Int)

/** What shift makes of [base] on a US layout. */
internal fun shiftPrintable(base: String): String {
    if (base.length != 1) return base
    val c = base[0]
    if (c in 'a'..'z') return c.uppercase()
    val idx = UNSHIFTED_SYMBOLS.indexOf(c)
    return if (idx >= 0) SHIFTED_SYMBOLS[idx].toString() else base
}

private const val UNSHIFTED_SYMBOLS = "1234567890-=[]\\;',./`"
private const val SHIFTED_SYMBOLS = "!@#$%^&*()_+{}|:\"<>?~"

private fun plainKeyCode(c: Char): String? = when (c) {
    ' ' -> "space"
    '\r' -> "enter"
    '\t' -> "tab"
    '\u007f' -> "backspace"
    '-' -> "minus"
    '=' -> "equal"
    '[' -> "bracket_left"
    ']' -> "bracket_right"
    '\\' -> "backslash"
    ';' -> "semicolon"
    '\'' -> "quote"
    ',' -> "comma"
    '.' -> "period"
    '/' -> "slash"
    '`' -> "backquote"
    else -> null
}

/**
 * The key that types [text], when it is one US-layout key: what the phone keyboard sends while a
 * modifier on the key row is on, so chords like C-r, Alt-b, C-_ or Alt-? can be typed directly.
 * Multi-character text, non-ASCII characters and escape sequences stay literal text.
 */
fun keyPressFor(text: String): KeyPress? {
    if (text.length != 1) return null
    return when (val c = text[0]) {
        in 'a'..'z' -> KeyPress("key_$c", c.code, text = text)

        in 'A'..'Z' -> KeyPress("key_${c.lowercaseChar()}", c.lowercaseChar().code, shifted = true, text = text)

        in '0'..'9' -> KeyPress("digit_$c", c.code, text = text)

        // Return, Tab and Backspace print nothing; the key alone says what they are.
        '\r', '\t', '\u007f' -> plainKeyCode(c)?.let { KeyPress(it, c.code) }

        else -> plainKeyCode(c)?.let { KeyPress(it, c.code, text = text) }
            ?: run {
                val idx = SHIFTED_SYMBOLS.indexOf(c)
                if (idx < 0) return null
                val base = UNSHIFTED_SYMBOLS[idx]
                val unshifted = base.toString()
                if (base in '0'..'9') {
                    KeyPress("digit_$base", base.code, shifted = true, text = unshifted)
                } else {
                    plainKeyCode(base)?.let { KeyPress(it, base.code, shifted = true, text = unshifted) }
                }
            }
    }
}

internal fun asciiKeyPress(text: String): KeyPress = requireNotNull(keyPressFor(text))
