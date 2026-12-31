package me.leaver.rexpocket.ui

import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketSession
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.ServerActionKind
import me.leaver.rexpocket.data.QuickCommand
import me.leaver.rexpocket.terminal.TerminalSession

internal fun buildTerminalPaletteCommands(
    resources: Resources,
    state: PocketState,
    tabTitles: Map<String, String>,
    quickCommands: List<QuickCommand>,
    sidebarCollapsed: Boolean,
    onToggleSidebar: (() -> Unit)?,
    onOpenSession: (String) -> Unit,
    onCloseTab: (sessionId: String, windowId: String) -> Unit,
    onAct: (suspend PocketSession.() -> Unit) -> Unit,
    onRunQuickCommand: (QuickCommand) -> Unit,
    onOpenSheet: (Sheet) -> Unit,
    onToggleCompose: () -> Unit,
    onPaste: () -> Unit,
    onAttach: (() -> Unit)?,
    currentTermSession: () -> TerminalSession?,
    zoomedPane: Boolean = false,
    onToggleZoom: (() -> Unit)? = null,
): List<PaletteCommand> {
    val view = state.view
    val tab = view?.activeWindow()
    val focused = view?.focusedBlock()
    val panesCount = tab?.blocks.orEmpty().size
    val quickGroup = resources.getString(R.string.quick_commands_title)
    val navGroup = resources.getString(R.string.command_group_navigation)
    val tabsGroup = resources.getString(R.string.command_group_tabs)
    val panesGroup = resources.getString(R.string.command_group_panes)
    val termGroup = resources.getString(R.string.command_group_terminal)
    val sessionGroup = resources.getString(R.string.level_session)
    val tabDetail = resources.getString(R.string.level_tab)
    return buildList {
        fun cmd(
            group: String,
            label: String,
            @DrawableRes icon: Int,
            keywords: String,
            subtitle: String? = null,
            detail: String? = null,
            danger: Boolean = false,
            onRun: () -> Unit,
        ) = add(PaletteCommand(group, label, subtitle, detail, icon, danger, keywords, onRun))

        fun cmdRes(
            group: String,
            @StringRes labelRes: Int,
            @DrawableRes icon: Int,
            keywords: String,
            danger: Boolean = false,
            onRun: () -> Unit,
        ) = cmd(group, resources.getString(labelRes), icon, keywords, danger = danger, onRun = onRun)

        quickCommands.forEach { qc ->
            cmd(
                quickGroup,
                qc.label,
                R.drawable.ic_bolt,
                "snippet quick ${qc.label} ${qc.command}",
                subtitle = qc.command.replace('\n', ' ').takeIf { it != qc.label },
            ) { onRunQuickCommand(qc) }
        }
        cmdRes(
            quickGroup,
            R.string.quick_commands_manage,
            R.drawable.ic_edit,
            "snippet quick commands manage edit add",
        ) {
            onOpenSheet(Sheet.QuickCommands)
        }
        if (onToggleSidebar != null) {
            cmdRes(
                navGroup,
                if (sidebarCollapsed) R.string.action_show_sidebar else R.string.action_hide_sidebar,
                if (sidebarCollapsed) R.drawable.ic_sidebar_open else R.drawable.ic_sidebar_close,
                "sidebar panel fullscreen expand collapse",
                onRun = onToggleSidebar,
            )
        }
        if (view != null) {
            cmdRes(navGroup, R.string.command_tabs_overview, R.drawable.ic_sessions, "tabs grid switcher") {
                onOpenSheet(Sheet.Navigator)
            }
        }
        cmdRes(navGroup, R.string.command_switch_session, R.drawable.ic_swap, "sessions go to") {
            onOpenSheet(Sheet.Sessions)
        }
        cmdRes(navGroup, R.string.session_new, R.drawable.ic_add, "new session shell") {
            onAct { createShell() }
        }
        state.sessions.filter { it.id != state.activeSessionId }.forEach { s ->
            cmd(navGroup, s.label, R.drawable.ic_sessions, "session ${s.label}", detail = sessionGroup) {
                onOpenSession(s.id)
            }
        }
        if (view != null) {
            cmdRes(tabsGroup, R.string.menu_new_tab, R.drawable.ic_add, "new tab window") {
                onAct { newWindow() }
            }
            if (view.windows.size > 1 && tab != null) {
                val idx = view.windows.indexOfFirst { it.id == tab.id }
                if (idx > 0) {
                    cmdRes(tabsGroup, R.string.command_prev_tab, R.drawable.ic_arrow_left, "previous tab left") {
                        onAct { focusWindow(view.windows[idx - 1].id) }
                    }
                }
                if (idx in 0 until view.windows.lastIndex) {
                    cmdRes(tabsGroup, R.string.command_next_tab, R.drawable.ic_arrow_right, "next tab right") {
                        onAct { focusWindow(view.windows[idx + 1].id) }
                    }
                }
                view.windows.filter { it.id != tab.id }.forEach { w ->
                    val title = tabTitles[w.id].orEmpty()
                    cmd(tabsGroup, title, R.drawable.ic_chevron_right, "tab $title", detail = tabDetail) {
                        onAct { focusWindow(w.id) }
                    }
                }
            }
            if (tab != null) {
                val activeTabDefaultTitle = resolveTabTitle(
                    view = view,
                    window = tab,
                    state = state,
                    ignoreWindowLabel = true,
                ) { n -> resources.getString(R.string.tab_number, n) }.fullText
                cmdRes(tabsGroup, R.string.menu_rename_tab, R.drawable.ic_edit, "rename tab") {
                    onOpenSheet(
                        Sheet.RenameTarget(
                            Rename.Tab(tab.id, customTabLabel(tab.label), placeholder = activeTabDefaultTitle),
                        ),
                    )
                }
                cmdRes(tabsGroup, R.string.menu_close_tab, R.drawable.ic_close, "close tab", danger = true) {
                    onCloseTab(view.sessionId, tab.id)
                }
            }
        }
        cmdRes(panesGroup, R.string.menu_split_right, R.drawable.ic_split_right, "split pane right horizontal") {
            onAct { split(vertical = false) }
        }
        cmdRes(panesGroup, R.string.menu_split_below, R.drawable.ic_split_below, "split pane below vertical") {
            onAct { split(vertical = true) }
        }
        if (onToggleZoom != null && panesCount > 1) {
            cmdRes(
                panesGroup,
                if (zoomedPane) R.string.menu_show_split_panes else R.string.menu_focus_pane,
                if (zoomedPane) R.drawable.ic_split_right else R.drawable.ic_unfold_more,
                "zoom focus single split panes layout",
                onRun = onToggleZoom,
            )
        }
        if (focused != null) {
            cmdRes(panesGroup, R.string.menu_rename_pane, R.drawable.ic_edit, "rename pane") {
                onOpenSheet(
                    Sheet.RenameTarget(
                        Rename.Pane(
                            focused.id,
                            customPaneLabel(focused.label),
                            placeholder = defaultPaneTitle(
                                state.programs[focused.id],
                                state.directories[focused.id]?.displayPath,
                            ),
                        ),
                    ),
                )
            }
        }
        if (focused != null && panesCount > 1) {
            cmdRes(panesGroup, R.string.menu_close_pane, R.drawable.ic_close, "close pane", danger = true) {
                onAct { closeBlock(focused.id) }
            }
        }
        cmdRes(termGroup, R.string.compose_toggle, R.drawable.ic_compose, "compose message input") {
            onToggleCompose()
        }
        cmdRes(termGroup, R.string.key_paste, R.drawable.ic_paste, "paste clipboard") {
            onPaste()
        }
        if (onAttach != null) {
            cmdRes(termGroup, R.string.upload_attach, R.drawable.ic_attach_file, "attach upload file image") {
                onAttach()
            }
        }
        cmdRes(termGroup, R.string.command_scroll_top, R.drawable.ic_arrow_up, "scroll top") {
            currentTermSession()?.scroll(-100_000)
        }
        cmdRes(termGroup, R.string.command_scroll_bottom, R.drawable.ic_arrow_down, "scroll bottom") {
            currentTermSession()?.scrollToBottom()
        }
        cmdRes(termGroup, R.string.command_prev_prompt, R.drawable.ic_arrow_up, "previous prompt osc 133 jump") {
            currentTermSession()?.scrollPrompt(-1)
        }
        cmdRes(termGroup, R.string.command_next_prompt, R.drawable.ic_arrow_down, "next prompt osc 133 jump") {
            currentTermSession()?.scrollPrompt(1)
        }
        if (state.phase == Phase.Live) {
            cmdRes(
                termGroup,
                if (state.owning) R.string.action_release else R.string.action_take_over,
                R.drawable.ic_host,
                "take over release holder",
            ) { if (state.owning) onAct { releasePane() } else onAct { takeOver() } }
        }
        if (view != null) {
            cmdRes(sessionGroup, R.string.menu_rename_session, R.drawable.ic_edit, "rename session") {
                onOpenSheet(Sheet.RenameTarget(Rename.Session(view.label)))
            }
            cmdRes(
                sessionGroup,
                R.string.menu_kill_session,
                R.drawable.ic_delete,
                "close end kill session",
                danger = true,
            ) {
                onOpenSheet(Sheet.ConfirmKillSession(view.label))
            }
        }
        cmdRes(termGroup, R.string.settings, R.drawable.ic_settings, "settings preferences theme font keyboard") {
            onOpenSheet(Sheet.Settings)
        }
        state.serverActions.forEach { action ->
            cmd(
                action.category,
                action.title,
                if (action.kind == ServerActionKind.Block) R.drawable.ic_command else R.drawable.ic_bolt,
                "${action.name} ${action.keywords}",
                subtitle = action.description,
            ) {
                if (action.requiredArgs.isEmpty()) {
                    onAct { runServerAction(action) }
                } else {
                    onOpenSheet(Sheet.ServerActionPrompt(action))
                }
            }
        }
    }
}
