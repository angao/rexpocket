package me.leaver.rexpocket.ui

import android.app.Application
import android.graphics.Typeface
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.leaver.rexpocket.data.FontCatalog
import me.leaver.rexpocket.data.FontFiles
import me.leaver.rexpocket.data.FontImportException
import me.leaver.rexpocket.data.HostStore
import me.leaver.rexpocket.data.IMPORTED_FONT_PREFIX
import me.leaver.rexpocket.data.ImportedFont
import me.leaver.rexpocket.data.ImportedFonts
import me.leaver.rexpocket.data.SYSTEM_FONT
import me.leaver.rexpocket.data.TerminalFontActivity
import me.leaver.rexpocket.data.TerminalFontError
import me.leaver.rexpocket.data.TerminalFontState
import me.leaver.rexpocket.data.bundledTypeface
import me.leaver.rexpocket.data.downloadedTypeface
import me.leaver.rexpocket.data.loadBundledCjkTypeface
import okhttp3.OkHttpClient
import java.io.File

/**
 * Manages terminal font selection, catalog downloads, local font imports, and cached [Typeface]s.
 */
internal class TerminalFontController(
    private val app: Application,
    private val store: HostStore,
    private val scope: CoroutineScope,
    private val baseHttp: () -> OkHttpClient,
) {
    private val fontRoot = File(app.filesDir, "terminal-fonts")
    private val fontFiles = FontCatalog.fonts.filterNot { it.bundled }.associate {
        it.id to
            FontFiles(fontRoot, it, baseHttp)
    }
    private val importedFonts = ImportedFonts(File(fontRoot, "imported"))
    private val fontFaces = mutableMapOf<String, Typeface>()
    private val opMutex = Mutex()

    val terminalTypeface = MutableStateFlow(Typeface.MONOSPACE)
    val cjkFallbackTypeface = MutableStateFlow<Typeface?>(null)
    val terminalFont = MutableStateFlow(TerminalFontState())

    private class RestoredInitial(
        val face: Typeface?,
        val cjkFace: Typeface?,
        val imported: List<ImportedFont>?,
        val savedDownloadedAvailable: Boolean,
    )

    fun restore() {
        scope.launch {
            try {
                opMutex.withLock {
                    val saved = store.terminalFont()
                    // Load the CJK fallback and the saved font first so the terminal renders with the
                    // chosen typeface immediately without waiting to hash every unused catalog font.
                    val initial = withContext(Dispatchers.IO) {
                        val cjkFace = loadBundledCjkTypeface(app.assets)
                        val font = FontCatalog.find(saved)
                        val imported = if (saved.startsWith(IMPORTED_FONT_PREFIX)) importedFonts.list() else null
                        val savedImport = imported?.firstOrNull { it.id == saved }
                        val savedDownloaded = font != null && !font.bundled && fontFiles[saved]?.available() == true
                        val face = runCatching {
                            when {
                                savedImport != null -> importedFonts.load(savedImport)

                                font != null && font.bundled -> bundledTypeface(app.assets, font)

                                font != null && savedDownloaded -> downloadedTypeface(
                                    fontFiles.getValue(saved).directory,
                                    font,
                                )

                                else -> null
                            }
                        }.getOrNull()
                        RestoredInitial(face, cjkFace, imported, savedDownloaded)
                    }
                    val selected = if (initial.face != null) saved else SYSTEM_FONT
                    cjkFallbackTypeface.value = initial.cjkFace
                    apply(selected, initial.face ?: Typeface.MONOSPACE, persist = selected != saved)

                    val (available, imported) = withContext(Dispatchers.IO) {
                        val avail = fontFiles.filter { (id, files) ->
                            if (id == saved) initial.savedDownloadedAvailable else files.available()
                        }.keys.toSet()
                        val imp = initial.imported ?: importedFonts.list()
                        avail to imp
                    }
                    val font = FontCatalog.find(saved)
                    val error = when {
                        saved == SYSTEM_FONT || initial.face != null -> null

                        saved.startsWith(IMPORTED_FONT_PREFIX) || font?.bundled == true -> TerminalFontError.Unreadable

                        font != null -> TerminalFontError.DownloadFailed

                        // A family dropped from the catalog falls back to system monospace silently.
                        else -> null
                    }
                    terminalFont.value = TerminalFontState(
                        selected = selected,
                        available = available,
                        imported = imported,
                        activity = TerminalFontActivity.Idle,
                        error = error,
                    )
                }
            } finally {
                if (terminalFont.value.activity == TerminalFontActivity.Initializing) {
                    terminalFont.update { it.copy(activity = TerminalFontActivity.Idle) }
                }
            }
        }
    }

    fun clearError() {
        terminalFont.update { it.copy(error = null) }
    }

    fun select(id: String) {
        val state = terminalFont.value
        if (state.busy) return
        if (id == SYSTEM_FONT) {
            apply(SYSTEM_FONT, Typeface.MONOSPACE)
            terminalFont.update { it.copy(selected = SYSTEM_FONT, error = null) }
            return
        }
        val font = FontCatalog.find(id)
        val imported = state.imported.firstOrNull { it.id == id }
        if (font == null && imported == null) return
        val failure = if (font != null &&
            !font.bundled
        ) {
            TerminalFontError.DownloadFailed
        } else {
            TerminalFontError.Unreadable
        }
        val activity = font?.id
            ?.takeIf { !font.bundled && it !in state.available }
            ?.let { TerminalFontActivity.Downloading(it) }
            ?: TerminalFontActivity.Changing
        change(failure, activity = activity) {
            val face = fontFaces[id] ?: withContext(Dispatchers.IO) {
                when {
                    font == null -> importedFonts.load(checkNotNull(imported))

                    font.bundled -> bundledTypeface(app.assets, font)

                    else -> {
                        val store = fontFiles.getValue(id)
                        val onProgress: (Float) -> Unit = { progress ->
                            // A previously available family may be downloaded again if its files are damaged.
                            terminalFont.update {
                                it.copy(activity = TerminalFontActivity.Downloading(font.id, progress))
                            }
                        }
                        val wasAvailable = store.available()
                        val files = store.install(progress = onProgress)
                        try {
                            downloadedTypeface(files, font)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (!wasAvailable) throw e
                            terminalFont.update { it.copy(activity = TerminalFontActivity.Downloading(font.id)) }
                            downloadedTypeface(store.install(progress = onProgress, force = true), font)
                        }
                    }
                }
            }
            apply(id, face)
            terminalFont.update {
                val added = font?.id?.takeIf { !font.bundled }
                it.copy(selected = id, available = it.available + listOfNotNull(added))
            }
        }
    }

    fun import(uri: Uri) {
        change(TerminalFontError.Unreadable, activity = TerminalFontActivity.Importing) {
            val (font, face) = withContext(Dispatchers.IO) {
                val ctx = currentCoroutineContext()
                importedFonts.install(app.contentResolver, uri, checkActive = { ctx.ensureActive() })
            }
            apply(font.id, face)
            terminalFont.update { state ->
                val entries = state.imported.filterNot { it.id == font.id } + font
                state.copy(selected = font.id, imported = entries.sortedBy { it.name.lowercase() })
            }
        }
    }

    fun remove(id: String) {
        val state = terminalFont.value
        if (state.busy) return
        val imported = state.imported.firstOrNull { it.id == id }
        val cached = fontFiles[id]?.takeIf { id in state.available }
        if (imported == null && cached == null) return
        change(TerminalFontError.RemoveFailed) {
            try {
                withContext(Dispatchers.IO) {
                    if (imported != null) importedFonts.remove(imported) else checkNotNull(cached).remove()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed recursive delete may still leave a preset incomplete.
                if (cached != null && !withContext(Dispatchers.IO) { cached.available() }) {
                    forget(id)
                }
                throw e
            }
            forget(id)
        }
    }

    private fun change(
        failure: TerminalFontError,
        activity: TerminalFontActivity = TerminalFontActivity.Changing,
        block: suspend () -> Unit,
    ) {
        scope.launch {
            suspend fun runChange() {
                terminalFont.update { it.copy(activity = activity, error = null) }
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    terminalFont.update { it.copy(error = (e as? FontImportException)?.reason ?: failure) }
                } finally {
                    terminalFont.update { it.copy(activity = TerminalFontActivity.Idle) }
                }
            }
            if (activity == TerminalFontActivity.Importing) {
                // Serialize queued imports so results arriving while restoring or importing are never dropped.
                opMutex.withLock { runChange() }
            } else if (opMutex.tryLock()) {
                try {
                    runChange()
                } finally {
                    opMutex.unlock()
                }
            }
        }
    }

    private fun forget(id: String) {
        fontFaces.remove(id)
        val resetToSystem = terminalFont.value.selected == id
        if (resetToSystem) apply(SYSTEM_FONT, Typeface.MONOSPACE)
        terminalFont.update {
            it.copy(
                selected = if (resetToSystem) SYSTEM_FONT else it.selected,
                available = it.available - id,
                imported = it.imported.filterNot { font -> font.id == id },
            )
        }
    }

    private fun apply(id: String, face: Typeface, persist: Boolean = true) {
        fontFaces[id] = face
        terminalTypeface.value = face
        if (persist) store.setTerminalFont(id)
    }
}
