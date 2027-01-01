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
    quickCommands: List<QuickCommand>,
    sidebarCollapsed: Boolean,
    onToggleSidebar: (() -> Unit)?,
    onOpenSession: (String) -> Unit,
    onAct: (suspend PocketSession.() -> Unit) -> Unit,
    onRunQuickCommand: (QuickCommand) -> Unit,
    onOpenSheet: (Sheet) -> Unit,
    onToggleCompose: (() -> Unit)?,
    onPaste: (() -> Unit)?,
    onAttach: (() -> Unit)?,
    currentTermSession: () -> TerminalSession?,
): List<PaletteCommand> {
    val quickGroup = resources.getString(R.string.quick_commands_title)
    val navGroup = resources.getString(R.string.command_group_navigation)
    val termGroup = resources.getString(R.string.command_group_terminal)
    val sessionDetail = resources.getString(R.string.level_session)
    return buildList {
        fun cmd(
            group: String,
            label: String,
            @DrawableRes icon: Int,
            keywords: String,
            subtitle: String? = null,
            detail: String? = null,
            onRun: () -> Unit,
        ) = add(PaletteCommand(group, label, subtitle, detail, icon, keywords = keywords, onRun = onRun))

        fun cmdRes(
            group: String,
            @StringRes labelRes: Int,
            @DrawableRes icon: Int,
            keywords: String,
            onRun: () -> Unit,
        ) = cmd(group, resources.getString(labelRes), icon, keywords, onRun = onRun)

        if (quickCommands.isEmpty()) {
            cmd(
                quickGroup,
                resources.getString(R.string.quick_command_add),
                R.drawable.ic_add,
                "snippet quick commands add new create",
                subtitle = resources.getString(R.string.quick_commands_empty),
            ) {
                onOpenSheet(Sheet.Settings(SettingsStart.AddQuickCommand))
            }
        } else {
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
                onOpenSheet(Sheet.Settings(SettingsStart.QuickCommands))
            }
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
        cmdRes(navGroup, R.string.session_new, R.drawable.ic_add, "new session shell") {
            onAct { createShell() }
        }
        state.sessions.filter { it.id != state.activeSessionId }.forEach { s ->
            cmd(navGroup, s.label, R.drawable.ic_sessions, "session ${s.label}", detail = sessionDetail) {
                onOpenSession(s.id)
            }
        }
        if (onToggleCompose != null) {
            cmdRes(termGroup, R.string.compose_toggle, R.drawable.ic_compose, "compose message input") {
                onToggleCompose()
            }
        }
        if (onPaste != null) {
            cmdRes(termGroup, R.string.key_paste, R.drawable.ic_paste, "paste clipboard") {
                onPaste()
            }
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
