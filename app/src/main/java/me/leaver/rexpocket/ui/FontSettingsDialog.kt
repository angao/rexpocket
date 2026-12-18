package me.leaver.rexpocket.ui

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.leaver.rexpocket.R
import me.leaver.rexpocket.data.FontCatalog
import me.leaver.rexpocket.data.SYSTEM_FONT
import me.leaver.rexpocket.data.TerminalFontActivity
import me.leaver.rexpocket.data.TerminalFontError
import me.leaver.rexpocket.data.TerminalFontState
import me.leaver.rexpocket.data.containsCjkFallback

@Composable
internal fun SheetScope.FontSettingsBody(
    state: TerminalFontState,
    typeface: Typeface,
    cjkFallbackTypeface: Typeface? = null,
    fontSizeSp: Float,
    onFontSizeSp: (Float) -> Unit,
    onSelect: (String) -> Unit,
    onImport: () -> Unit,
    onRemove: (String) -> Unit,
    onClearError: () -> Unit,
) {
    DisposableEffect(Unit) {
        onDispose { onClearError() }
    }
    val enabled = !state.busy
    Spacer(Modifier.height(Space.s))
    FontPreviewCard(typeface, cjkFallbackTypeface, fontSizeSp)
    Group(icons = false) {
        FontSizeControl(fontSizeSp = fontSizeSp, onFontSizeSp = onFontSizeSp)
    }

    val error = when (state.error) {
        TerminalFontError.TooLarge -> R.string.terminal_font_import_size
        TerminalFontError.Proportional -> R.string.terminal_font_import_proportional
        TerminalFontError.Unreadable -> R.string.terminal_font_import_unreadable
        TerminalFontError.DownloadFailed -> R.string.terminal_font_download_failed
        TerminalFontError.RemoveFailed -> R.string.terminal_font_remove_failed
        null -> null
    }
    if (error != null) {
        Spacer(Modifier.height(Space.m))
        Text(
            stringResource(error),
            color = Colors.danger,
            fontSize = TextStyles.label,
            lineHeight = labelLeading,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(Radius.groupCard))
                .background(Colors.danger.copy(alpha = 0.10f))
                .padding(horizontal = Space.l, vertical = Space.m),
        )
    }
    if (state.activity == TerminalFontActivity.Initializing) {
        Spacer(Modifier.height(Space.s))
        Text(
            stringResource(R.string.terminal_font_loading),
            color = Colors.muted,
            fontSize = TextStyles.label,
            modifier = Modifier.padding(horizontal = Space.l),
        )
    }

    Group(label = stringResource(R.string.terminal_font_section_custom)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onImport)
                .padding(horizontal = Space.l),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val color = if (enabled) Colors.accent else Colors.muted
            Glyph(R.drawable.ic_add, tint = color, size = 24.dp)
            Spacer(Modifier.width(Space.l))
            Text(
                stringResource(
                    if (state.activity == TerminalFontActivity.Importing) {
                        R.string.terminal_font_importing
                    } else {
                        R.string.terminal_font_import
                    },
                ),
                color = color,
                fontSize = TextStyles.body,
                fontWeight = FontWeight.Medium,
            )
        }
    }
    if (state.imported.isNotEmpty()) {
        Group(icons = false, selectable = true) {
            for ((id, name) in state.imported) {
                FontRow(
                    title = name,
                    detail = stringResource(R.string.terminal_font_imported),
                    selected = state.selected == id,
                    enabled = enabled,
                    onRemove = { onRemove(id) },
                    onSelect = { onSelect(id) },
                )
            }
        }
    }

    Group(label = stringResource(R.string.terminal_font_section_catalog), icons = false, selectable = true) {
        FontRow(
            title = stringResource(R.string.terminal_font_system),
            detail = stringResource(R.string.terminal_font_system_detail),
            selected = state.selected == SYSTEM_FONT,
            enabled = enabled,
            onSelect = { onSelect(SYSTEM_FONT) },
        )
        val downloading = state.activity as? TerminalFontActivity.Downloading
        for (font in FontCatalog.fonts) {
            val downloaded = font.id in state.available
            val detail = when {
                font.bundled -> stringResource(R.string.terminal_font_bundled)
                downloading?.fontId == font.id -> stringResource(
                    R.string.terminal_font_downloading,
                    (downloading.progress * 100).toInt(),
                )

                downloaded -> stringResource(R.string.terminal_font_saved)
                else -> stringResource(R.string.terminal_font_download, font.downloadMb)
            }
            FontRow(
                title = font.name,
                detail = detail,
                selected = state.selected == font.id,
                enabled = enabled,
                removeLabel = R.string.terminal_font_delete_download,
                onRemove = if (downloaded) ({ onRemove(font.id) }) else null,
                onSelect = { onSelect(font.id) },
            )
        }
    }

    SheetFooter(stringResource(R.string.terminal_font_credit), verticalPadding = Space.l)
}

@Composable
private fun FontPreviewCard(typeface: Typeface, cjkFallbackTypeface: Typeface?, fontSizeSp: Float) {
    val family = remember(typeface) { FontFamily(typeface) }
    val cjkFamily = remember(cjkFallbackTypeface) { cjkFallbackTypeface?.let(::FontFamily) }
    val preview = stringResource(R.string.terminal_font_preview_text)
    val previewSize = fontSizeSp.sp
    val previewLineHeight = (previewSize.value * 1.45f).sp
    val termColors = Colors.activeTerminalPreset.colors(Colors.appIsDark)
    val line1 = remember(termColors) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = termColors.palette[2], fontWeight = FontWeight.SemiBold)) { append("❯ ") }
            withStyle(SpanStyle(color = termColors.foreground)) { append("Aa 0O 1l {} [] => != ->") }
        }
    }
    val line2 = remember(preview, cjkFamily) {
        buildAnnotatedString {
            if (cjkFamily != null && containsCjkFallback(preview)) {
                withStyle(SpanStyle(fontFamily = cjkFamily)) { append(preview) }
            } else {
                append(preview)
            }
            append("  \uE0B0 \uF07B \uE718 \uDB80\uDE4B")
        }
    }
    TerminalPreviewSurface(termColors) {
        Text(
            line1,
            fontFamily = family,
            fontSize = previewSize,
            lineHeight = previewLineHeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(Space.xs))
        Text(
            line2,
            color = termColors.foreground.copy(alpha = 0.72f),
            fontFamily = family,
            fontSize = previewSize,
            lineHeight = previewLineHeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FontRow(
    title: String,
    detail: String,
    selected: Boolean,
    enabled: Boolean,
    onRemove: (() -> Unit)? = null,
    removeLabel: Int = R.string.terminal_font_remove,
    onSelect: () -> Unit,
) {
    val hasSubtitle = detail.isNotBlank()
    Row(
        Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.65f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .heightIn(min = if (hasSubtitle) 64.dp else 56.dp)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
                .padding(
                    start = Space.l,
                    end = if (onRemove == null) Space.l else Space.xs,
                    top = 10.dp,
                    bottom = 10.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = Colors.ink,
                    fontSize = TextStyles.body,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasSubtitle) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        detail,
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (selected) {
                Spacer(Modifier.width(Space.m))
                Glyph(R.drawable.ic_check, Colors.accent, size = 20.dp)
            }
        }
        onRemove?.let { remove ->
            RoundButton(
                icon = R.drawable.ic_delete,
                spoken = stringResource(removeLabel, title),
                onClick = remove,
                tint = Colors.muted,
                iconSize = 18.dp,
                enabled = enabled,
                modifier = Modifier.padding(end = Space.xs),
            )
        }
    }
}
