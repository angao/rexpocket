package me.leaver.rexpocket.data

import android.content.res.AssetManager
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import java.io.File
import kotlin.math.roundToInt

internal const val BUNDLED_CJK_FONT_ASSET = "fonts/LXGWWenKaiMonoLite-Regular.ttf"

internal const val DEFAULT_FONT_SIZE_SP = 13f
internal const val MIN_FONT_SIZE_SP = 8f
internal const val MAX_FONT_SIZE_SP = 24f

internal fun clampFontSizeSp(sp: Float): Float =
    if (sp.isFinite()) sp.coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP).roundToInt().toFloat() else DEFAULT_FONT_SIZE_SP

internal fun formatFontSizeSp(sp: Float): String = "${clampFontSizeSp(sp).toInt()} sp"

internal fun loadBundledCjkTypeface(assets: AssetManager): Typeface =
    Typeface.createFromAsset(assets, BUNDLED_CJK_FONT_ASSET)

/**
 * Whether [codePoint] should render with the bundled Chinese fallback font instead of the primary
 * monospace font's system fallback. Keeps ASCII, Latin, Box Drawing, Nerd icons, symbols and emoji
 * on the primary or system symbol fonts.
 */
internal fun isCjkFallbackCodePoint(codePoint: Int): Boolean {
    if (codePoint < 0x2E80) return false
    return when (codePoint) {
        in 0x2E80..0x2FDF, // CJK Radicals Supplement, Kangxi Radicals
        in 0x2FF0..0x2FFF, // Ideographic Description Characters
        in 0x3000..0x303F, // CJK Symbols and Punctuation (。、「」《》【】)
        in 0x3100..0x312F, // Bopomofo
        in 0x31A0..0x31EF, // Bopomofo Extended, CJK Strokes
        in 0x3400..0x4DBF, // CJK Unified Ideographs Extension A
        in 0x4E00..0x9FFF, // CJK Unified Ideographs
        in 0xF900..0xFAFF, // CJK Compatibility Ideographs
        in 0xFE30..0xFE6F, // CJK Compatibility Forms, Small Form Variants
        in 0xFF01..0xFF60, // Fullwidth ASCII variants and punctuation (，：；！？（）)
        in 0xFFE0..0xFFE6, // Fullwidth symbol variants (￥)
        in 0x20000..0x2FA1F, // CJK Unified Ideographs Extensions B–F, Compatibility Supplement
        in 0x30000..0x323AF, // CJK Unified Ideographs Extensions G–I
        -> true
        else -> false
    }
}

internal fun containsCjkFallback(text: CharSequence): Boolean {
    var i = 0
    while (i < text.length) {
        val cp = Character.codePointAt(text, i)
        if (isCjkFallbackCodePoint(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

internal fun bundledTypeface(assets: AssetManager, font: TerminalFont): Typeface =
    Typeface.createFromAsset(assets, "${checkNotNull(font.bundledAssetDir)}/${font.assets.first().name}")

internal fun downloadedTypeface(files: File, font: TerminalFont): Typeface {
    fun face(asset: FontAsset): Font = Font.Builder(File(files, asset.name))
        .setWeight(asset.weight)
        .setSlant(if (asset.italic) FontStyle.FONT_SLANT_ITALIC else FontStyle.FONT_SLANT_UPRIGHT)
        .build()
    val family = FontFamily.Builder(face(font.assets.first()))
    font.assets.drop(1).forEach { family.addFont(face(it)) }
    return Typeface.CustomFallbackBuilder(family.build()).setSystemFallback("monospace").build()
}

internal sealed interface TerminalFontActivity {
    data object Idle : TerminalFontActivity
    data object Initializing : TerminalFontActivity
    data object Importing : TerminalFontActivity
    data object Changing : TerminalFontActivity
    data class Downloading(val fontId: String, val progress: Float = 0f) : TerminalFontActivity
}

internal enum class TerminalFontError { TooLarge, Proportional, Unreadable, DownloadFailed, RemoveFailed }

internal data class TerminalFontState(
    val selected: String = SYSTEM_FONT,
    val available: Set<String> = emptySet(),
    val imported: List<ImportedFont> = emptyList(),
    val activity: TerminalFontActivity = TerminalFontActivity.Initializing,
    val error: TerminalFontError? = null,
) {
    val busy: Boolean get() = activity != TerminalFontActivity.Idle
}
