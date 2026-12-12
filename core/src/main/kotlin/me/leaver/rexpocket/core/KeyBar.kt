package me.leaver.rexpocket.core

import org.json.JSONArray
import org.json.JSONObject

// Customizable key bar items, built-in catalog, shortcut helpers, and JSON persistence codec.

enum class KeyBarCategory {
    Control,
    Navigation,
    Shortcuts,
    Symbols,
    Tools,
}

/**
 * Built-in keys available for the scrollable center capsule of the key bar.
 *
 * Keys with [press] send a Rex `client.key` press (optionally carrying [ownMods]). Modifier keys
 * ([modifier]) latch/lock in [KeyModifiers]; tool keys (`Paste`, `Attach`) invoke app actions.
 */
enum class BuiltinKey(
    val wireId: String,
    val category: KeyBarCategory,
    val shortLabel: String,
    val press: KeyPress? = null,
    val ownMods: String = "",
    val modifier: Mod? = null,
) {
    // Control & modifiers
    Escape("escape", KeyBarCategory.Control, "Esc", KeyPress("escape", 0)),
    Tab("tab", KeyBarCategory.Control, "Tab", KeyPress("tab", 0)),
    Ctrl("ctrl", KeyBarCategory.Control, "Ctrl", modifier = Mod.Ctrl),
    CtrlC("ctrl_c", KeyBarCategory.Control, "C-c", KeyPress("key_c", 'c'.code, text = "c"), ownMods = "ctrl"),
    Alt("alt", KeyBarCategory.Control, "Alt", modifier = Mod.Alt),
    Shift("shift", KeyBarCategory.Control, "Shift", modifier = Mod.Shift),
    Enter("enter", KeyBarCategory.Control, "↵", KeyPress("enter", 0)),
    ShiftTab("shift_tab", KeyBarCategory.Control, "S-Tab", KeyPress("tab", 0), ownMods = "shift"),
    NewLine("new_line", KeyBarCategory.Control, "S-↵", KeyPress("enter", 0), ownMods = "shift"),

    // Navigation & editing
    ArrowLeft("arrow_left", KeyBarCategory.Navigation, "←", KeyPress("arrow_left", 0)),
    ArrowUp("arrow_up", KeyBarCategory.Navigation, "↑", KeyPress("arrow_up", 0)),
    ArrowDown("arrow_down", KeyBarCategory.Navigation, "↓", KeyPress("arrow_down", 0)),
    ArrowRight("arrow_right", KeyBarCategory.Navigation, "→", KeyPress("arrow_right", 0)),
    Home("home", KeyBarCategory.Navigation, "Home", KeyPress("home", 0)),
    End("end", KeyBarCategory.Navigation, "End", KeyPress("end", 0)),
    PageUp("page_up", KeyBarCategory.Navigation, "PgUp", KeyPress("page_up", 0)),
    PageDown("page_down", KeyBarCategory.Navigation, "PgDn", KeyPress("page_down", 0)),
    Delete("delete", KeyBarCategory.Navigation, "Del", KeyPress("delete", 0)),

    // Common control chords
    CtrlD("ctrl_d", KeyBarCategory.Shortcuts, "C-d", KeyPress("key_d", 'd'.code, text = "d"), ownMods = "ctrl"),
    CtrlZ("ctrl_z", KeyBarCategory.Shortcuts, "C-z", KeyPress("key_z", 'z'.code, text = "z"), ownMods = "ctrl"),
    CtrlR("ctrl_r", KeyBarCategory.Shortcuts, "C-r", KeyPress("key_r", 'r'.code, text = "r"), ownMods = "ctrl"),
    CtrlL("ctrl_l", KeyBarCategory.Shortcuts, "C-l", KeyPress("key_l", 'l'.code, text = "l"), ownMods = "ctrl"),
    CtrlA("ctrl_a", KeyBarCategory.Shortcuts, "C-a", KeyPress("key_a", 'a'.code, text = "a"), ownMods = "ctrl"),
    CtrlE("ctrl_e", KeyBarCategory.Shortcuts, "C-e", KeyPress("key_e", 'e'.code, text = "e"), ownMods = "ctrl"),
    CtrlW("ctrl_w", KeyBarCategory.Shortcuts, "C-w", KeyPress("key_w", 'w'.code, text = "w"), ownMods = "ctrl"),
    CtrlU("ctrl_u", KeyBarCategory.Shortcuts, "C-u", KeyPress("key_u", 'u'.code, text = "u"), ownMods = "ctrl"),
    CtrlB("ctrl_b", KeyBarCategory.Shortcuts, "C-b", KeyPress("key_b", 'b'.code, text = "b"), ownMods = "ctrl"),

    // Common terminal symbols
    Slash("slash", KeyBarCategory.Symbols, "/", KeyPress("slash", '/'.code, text = "/")),
    Minus("minus", KeyBarCategory.Symbols, "-", KeyPress("minus", '-'.code, text = "-")),
    Pipe("pipe", KeyBarCategory.Symbols, "|", KeyPress("backslash", '\\'.code, shifted = true, text = "\\")),
    Tilde("tilde", KeyBarCategory.Symbols, "~", KeyPress("backquote", '`'.code, shifted = true, text = "`")),
    Backslash("backslash", KeyBarCategory.Symbols, "\\", KeyPress("backslash", '\\'.code, text = "\\")),
    Underscore("underscore", KeyBarCategory.Symbols, "_", KeyPress("minus", '-'.code, shifted = true, text = "-")),
    Backtick("backtick", KeyBarCategory.Symbols, "`", KeyPress("backquote", '`'.code, text = "`")),
    Dollar("dollar", KeyBarCategory.Symbols, "$", KeyPress("digit_4", '4'.code, shifted = true, text = "4")),
    Colon("colon", KeyBarCategory.Symbols, ":", KeyPress("semicolon", ';'.code, shifted = true, text = ";")),
    Semicolon("semicolon", KeyBarCategory.Symbols, ";", KeyPress("semicolon", ';'.code, text = ";")),
    Quote("quote", KeyBarCategory.Symbols, "'", KeyPress("quote", '\''.code, text = "'")),
    DoubleQuote("double_quote", KeyBarCategory.Symbols, "\"", KeyPress("quote", '\''.code, shifted = true, text = "'")),
    BracketLeft("bracket_left", KeyBarCategory.Symbols, "[", KeyPress("bracket_left", '['.code, text = "[")),
    BracketRight("bracket_right", KeyBarCategory.Symbols, "]", KeyPress("bracket_right", ']'.code, text = "]")),
    BraceLeft(
        "brace_left",
        KeyBarCategory.Symbols,
        "{",
        KeyPress("bracket_left", '['.code, shifted = true, text = "[")
    ),
    BraceRight(
        "brace_right",
        KeyBarCategory.Symbols,
        "}",
        KeyPress("bracket_right", ']'.code, shifted = true, text = "]")
    ),
    LessThan("less_than", KeyBarCategory.Symbols, "<", KeyPress("comma", ','.code, shifted = true, text = ",")),
    GreaterThan("greater_than", KeyBarCategory.Symbols, ">", KeyPress("period", '.'.code, shifted = true, text = ".")),
    Ampersand("ampersand", KeyBarCategory.Symbols, "&", KeyPress("digit_7", '7'.code, shifted = true, text = "7")),
    Equal("equal", KeyBarCategory.Symbols, "=", KeyPress("equal", '='.code, text = "=")),
    Question("question", KeyBarCategory.Symbols, "?", KeyPress("slash", '/'.code, shifted = true, text = "/")),
    At("at", KeyBarCategory.Symbols, "@", KeyPress("digit_2", '2'.code, shifted = true, text = "2")),

    // Tools
    Paste("paste", KeyBarCategory.Tools, "Paste"),
    Attach("attach", KeyBarCategory.Tools, "Attach"),
    ;

    companion object {
        private val byWireId = entries.associateBy { it.wireId }

        fun fromWireId(id: String): BuiltinKey? = byWireId[id]
    }
}

/** Named non-printable and function keys selectable in the custom shortcut editor. */
enum class ShortcutSpecialKey(
    val code: String,
    val label: String,
    val codepoint: Int = 0,
    val text: String = "",
) {
    Escape("escape", "Esc"),
    Tab("tab", "Tab"),
    Enter("enter", "↵"),
    Backspace("backspace", "Bksp"),
    Delete("delete", "Del"),
    Space("space", "Space", ' '.code, " "),
    Home("home", "Home"),
    End("end", "End"),
    PageUp("page_up", "PgUp"),
    PageDown("page_down", "PgDn"),
    ArrowLeft("arrow_left", "←"),
    ArrowUp("arrow_up", "↑"),
    ArrowDown("arrow_down", "↓"),
    ArrowRight("arrow_right", "→"),
    F1("f1", "F1"),
    F2("f2", "F2"),
    F3("f3", "F3"),
    F4("f4", "F4"),
    F5("f5", "F5"),
    F6("f6", "F6"),
    F7("f7", "F7"),
    F8("f8", "F8"),
    F9("f9", "F9"),
    F10("f10", "F10"),
    F11("f11", "F11"),
    F12("f12", "F12"),
    ;

    fun toKeyPress(): KeyPress = KeyPress(code = code, codepoint = codepoint, text = text)

    companion object {
        private val byCode = entries.associateBy { it.code }

        fun fromCode(code: String): ShortcutSpecialKey? = byCode[code]
    }
}

/** Action dispatched when a user-defined custom key is tapped. */
sealed interface CustomKeyAction {
    /** Sends literal text or symbol sequence to the active terminal. */
    data class Text(val text: String) : CustomKeyAction

    /** Sends a Rex `client.key` press with optional own modifiers (e.g. `"ctrl"`, `"shift+ctrl"`). */
    data class Key(
        val code: String,
        val mods: String = "",
        val text: String = "",
        val codepoint: Int = 0,
        val shifted: Boolean = false,
    ) : CustomKeyAction {
        fun toKeyPress(): KeyPress = KeyPress(code = code, codepoint = codepoint, shifted = shifted, text = text)

        fun modifierSet(): Set<Mod> = parseModSet(mods)
    }
}

/** One item in the customizable center capsule of the key bar. */
sealed interface KeyBarItem {
    val id: String

    data class Builtin(val key: BuiltinKey) : KeyBarItem {
        override val id: String get() = "builtin:${key.wireId}"
    }

    data class Custom(
        override val id: String,
        val label: String,
        val action: CustomKeyAction,
    ) : KeyBarItem
}

/**
 * Default key bar items in the canonical order, optionally preserving legacy `keybar_alt` and
 * `keybar_shift` toggles when migrating an existing install.
 */
fun defaultKeyBarItems(
    includeAlt: Boolean = false,
    includeShift: Boolean = false,
): List<KeyBarItem> = buildList {
    add(KeyBarItem.Builtin(BuiltinKey.Escape))
    add(KeyBarItem.Builtin(BuiltinKey.Tab))
    add(KeyBarItem.Builtin(BuiltinKey.Ctrl))
    add(KeyBarItem.Builtin(BuiltinKey.CtrlC))
    if (includeAlt) add(KeyBarItem.Builtin(BuiltinKey.Alt))
    if (includeShift) add(KeyBarItem.Builtin(BuiltinKey.Shift))
    add(KeyBarItem.Builtin(BuiltinKey.Enter))
    add(KeyBarItem.Builtin(BuiltinKey.Slash))
    add(KeyBarItem.Builtin(BuiltinKey.Minus))
    add(KeyBarItem.Builtin(BuiltinKey.Pipe))
    add(KeyBarItem.Builtin(BuiltinKey.Tilde))
    add(KeyBarItem.Builtin(BuiltinKey.Paste))
    add(KeyBarItem.Builtin(BuiltinKey.Attach))
}

/** Modifiers currently present on the bar; removing a modifier clears its latch state. */
fun List<KeyBarItem>.activeModifiers(): Set<Mod> =
    mapNotNullTo(LinkedHashSet()) { (it as? KeyBarItem.Builtin)?.key?.modifier }

fun List<KeyBarItem>.hasBuiltin(key: BuiltinKey): Boolean =
    any { it is KeyBarItem.Builtin && it.key == key }

fun List<KeyBarItem>.moveItem(fromIndex: Int, toIndex: Int): List<KeyBarItem> {
    if (fromIndex !in indices || toIndex !in indices || fromIndex == toIndex) return this
    val copy = toMutableList()
    val item = copy.removeAt(fromIndex)
    copy.add(toIndex, item)
    return copy
}

fun List<KeyBarItem>.toggleBuiltin(key: BuiltinKey): List<KeyBarItem> =
    if (hasBuiltin(key)) {
        filterNot { it is KeyBarItem.Builtin && it.key == key }
    } else {
        this + KeyBarItem.Builtin(key)
    }

fun List<KeyBarItem>.upsertCustom(item: KeyBarItem.Custom): List<KeyBarItem> {
    val index = indexOfFirst { it.id == item.id }
    return if (index >= 0) {
        toMutableList().apply { this[index] = item }
    } else {
        this + item
    }
}

fun List<KeyBarItem>.removeById(id: String): List<KeyBarItem> = filterNot { it.id == id }

/** Joins [mods] in canonical Rex modifier order (`shift+ctrl+alt`). */
fun formatModsWire(mods: Set<Mod>): String =
    Mod.entries.filter { it in mods }.joinToString("+") { it.wire }

fun parseModSet(mods: String): Set<Mod> {
    if (mods.isBlank()) return emptySet()
    val parts = mods.split('+').map { it.trim().lowercase() }.toSet()
    return Mod.entries.filterTo(LinkedHashSet()) { it.wire in parts }
}

/**
 * Extracts the last Unicode code point from [input] so single-key fields never split UTF-16
 * surrogate pairs (e.g. emoji) into lone surrogates.
 */
fun lastCodePointText(input: String): String {
    if (input.isEmpty()) return ""
    return String(Character.toChars(input.codePointBefore(input.length)))
}

/**
 * Resolves a single ASCII character to an unshifted US-layout [KeyPress] suitable for shortcut
 * chords (uppercase letters are normalized to lowercase so the Shift chip controls Shift explicitly;
 * shifted punctuation resolves to its underlying key with `shifted = true`).
 */
fun shortcutKeyPressForChar(ch: Char): KeyPress? {
    val normalized = if (ch in 'A'..'Z') ch.lowercaseChar() else ch
    keyPressFor(normalized.toString())?.let { return it }
    val unshifted = REVERSE_SHIFTED[ch] ?: return null
    val base = keyPressFor(unshifted.toString()) ?: return null
    return base.copy(shifted = true)
}

/** Compact label for a custom shortcut key, e.g. `C-b`, `A-f`, `C-S-c`, `F2`. */
fun defaultShortcutLabel(mods: Set<Mod>, keyLabel: String): String {
    val prefix = buildString {
        if (Mod.Ctrl in mods) append("C-")
        if (Mod.Alt in mods) append("A-")
        if (Mod.Shift in mods) append("S-")
    }
    return prefix + keyLabel
}

/** Compact label for a custom text key when the user leaves the label blank. */
fun defaultCustomTextLabel(text: String): String {
    val compact = text.replace('\r', ' ').replace('\n', ' ').trim()
    return if (compact.isEmpty()) "␣" else compact.take(8)
}

/** Human-readable summary of a [CustomKeyAction.Key] for list rows, e.g. `Ctrl+B` or `F2`. */
fun describeShortcutAction(action: CustomKeyAction.Key): String {
    val mods = action.modifierSet()
    val parts = buildList {
        if (Mod.Ctrl in mods) add("Ctrl")
        if (Mod.Alt in mods) add("Alt")
        if (Mod.Shift in mods) add("Shift")
        add(shortcutKeyDisplayName(action))
    }
    return parts.joinToString("+")
}

fun shortcutKeyDisplayName(action: CustomKeyAction.Key): String {
    ShortcutSpecialKey.fromCode(action.code)?.let { return it.label }
    if (action.code.startsWith("key_") && action.code.length == 5) {
        return action.code.substring(4).uppercase()
    }
    if (action.code.startsWith("digit_") && action.code.length == 7 && !action.shifted) {
        return action.code.substring(6)
    }
    return KeyModifiers().event(action.toKeyPress()).text.ifEmpty { action.text.ifEmpty { action.code } }
}

private val REVERSE_SHIFTED = mapOf(
    '!' to '1',
    '@' to '2',
    '#' to '3',
    '$' to '4',
    '%' to '5',
    '^' to '6',
    '&' to '7',
    '*' to '8',
    '(' to '9',
    ')' to '0',
    '_' to '-',
    '+' to '=',
    '{' to '[',
    '}' to ']',
    '|' to '\\',
    ':' to ';',
    '"' to '\'',
    '<' to ',',
    '>' to '.',
    '?' to '/',
    '~' to '`',
)

/** JSON serialization/deserialization for [KeyBarItem] lists stored in app preferences. */
object KeyBarCodec {
    fun encode(items: List<KeyBarItem>): String {
        val arr = JSONArray()
        for (item in items) {
            when (item) {
                is KeyBarItem.Builtin -> arr.put(
                    JSONObject()
                        .put("type", "builtin")
                        .put("key", item.key.wireId),
                )

                is KeyBarItem.Custom -> when (val action = item.action) {
                    is CustomKeyAction.Text -> arr.put(
                        JSONObject()
                            .put("type", "text")
                            .put("id", item.id)
                            .put("label", item.label)
                            .put("text", action.text),
                    )

                    is CustomKeyAction.Key -> arr.put(
                        JSONObject()
                            .put("type", "shortcut")
                            .put("id", item.id)
                            .put("label", item.label)
                            .put("code", action.code)
                            .put("mods", formatModsWire(action.modifierSet()))
                            .put("text", action.text)
                            .put("codepoint", action.codepoint)
                            .put("shifted", action.shifted),
                    )
                }
            }
        }
        return arr.toString()
    }

    /**
     * Parses a JSON array produced by [encode]. Returns `null` when [raw] is not valid JSON array
     * data so callers can fall back to defaults, and skips unknown or malformed entries while
     * deduplicating built-in keys and custom IDs.
     */
    fun decode(raw: String): List<KeyBarItem>? {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return null
        val seenBuiltins = HashSet<BuiltinKey>()
        val seenIds = HashSet<String>()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                when (o.optString("type")) {
                    "builtin" -> {
                        val key = BuiltinKey.fromWireId(o.optString("key")) ?: continue
                        if (seenBuiltins.add(key)) add(KeyBarItem.Builtin(key))
                    }

                    "text" -> {
                        val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                        val text = o.optString("text", "")
                        if (text.isEmpty() || !seenIds.add(id)) continue
                        val label = o.optString("label").trim().ifEmpty { defaultCustomTextLabel(text) }
                        add(KeyBarItem.Custom(id = id, label = label, action = CustomKeyAction.Text(text)))
                    }

                    "shortcut" -> {
                        val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
                        val code = o.optString("code").trim().takeIf { it.isNotEmpty() } ?: continue
                        if (!seenIds.add(id)) continue
                        val mods = formatModsWire(parseModSet(o.optString("mods", "")))
                        val text = o.optString("text", "")
                        val codepoint = o.optInt("codepoint", 0)
                        val shifted = o.optBoolean("shifted", false)
                        val action = CustomKeyAction.Key(
                            code = code,
                            mods = mods,
                            text = text,
                            codepoint = codepoint,
                            shifted = shifted,
                        )
                        val label = o.optString("label").trim().ifEmpty {
                            defaultShortcutLabel(action.modifierSet(), shortcutKeyDisplayName(action))
                        }
                        add(KeyBarItem.Custom(id = id, label = label, action = action))
                    }
                }
            }
        }
    }
}
