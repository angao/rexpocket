package me.leaver.rexpocket.data

internal const val SYSTEM_FONT = "system"

internal data class TerminalFont(
    val id: String,
    val name: String,
    val source: String,
    val assets: List<FontAsset>,
    val downloadMb: Int,
    val bundledAssetDir: String? = null,
) {
    val bundled: Boolean get() = bundledAssetDir != null
    val cacheKey: String get() = "$id-v3.4.0"
}

/** Immutable upstream revisions and hashes: never accept an unverified font download. */
internal object FontCatalog {
    private const val NERD =
        "https://raw.githubusercontent.com/ryanoasis/nerd-fonts/" +
            "fa7b859994228a9c8759f99c55a8d31ee92a1b5e/patched-fonts"
    val fonts = listOf(
        TerminalFont(
            "jetbrains-nerd",
            "JetBrains Mono Nerd Font",
            "$NERD/JetBrainsMono/Ligatures",
            listOf(
                FontAsset(
                    "JetBrainsMonoNerdFontMono-Regular.ttf",
                    "f01031f40e48dc29e1112e6b0b0450a2c6cd097f3f35cfff05c55cb311f8034c",
                    "Regular",
                ),
                FontAsset(
                    "JetBrainsMonoNerdFontMono-Italic.ttf",
                    "ccd88b36d325e6a905edc8dd3f2522718d9690d9bed3fbb4684c7e746c34f846",
                    "Italic",
                    italic = true,
                ),
            ),
            5,
        ),
        TerminalFont(
            "roboto-mono-nerd",
            "Roboto Mono Nerd Font",
            "$NERD/RobotoMono",
            listOf(
                FontAsset(
                    "RobotoMonoNerdFontMono-Regular.ttf",
                    "b34b5b95d78fb5788d52af55339adb2e2ca91279c2043c60d0fb1208b88c7533",
                    "Regular",
                ),
            ),
            downloadMb = 0,
            bundledAssetDir = "fonts/roboto-mono-nerd",
        ),
    )

    fun find(id: String): TerminalFont? = fonts.find { it.id == id }
}
