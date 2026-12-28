package me.leaver.rexpocket.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.data.SavedHost

internal data class AddMenuSessionGroup(val host: SavedHost, val sessions: List<ListedSession>)

internal fun buildAddMenuSessionGroups(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    cachedSessions: (String) -> List<ListedSession>,
): List<AddMenuSessionGroup> = hosts.mapNotNull { host ->
    val state = hostStates[host.id]
    val sessions = if (state != null && shouldShowHostViews(state)) {
        state.sessions
    } else {
        cachedSessions(host.id)
    }
    if (sessions.isEmpty()) null else AddMenuSessionGroup(host, sessions)
}

private enum class AddMenuPage { Root, ChooseSession, ChooseHost }

private val ADD_MENU_WIDTH = 268.dp
private val ADD_MENU_ANCHOR_GAP = 12.dp
private val AddMenuRowShape = RoundedCornerShape(Radius.card)

/**
 * Floating Liquid Glass add menu anchored to the bottom-right `+` button on [HomeScreen].
 * Offers New Tab (grouped session chooser), New Session (host chooser), and Add Host in one
 * multi-page [GlassPopover] over the live home [LayerBackdrop].
 */
@Composable
internal fun HomeAddMenu(
    expanded: Boolean,
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    cachedSessions: (String) -> List<ListedSession>,
    overlay: SheetOverlayState,
    onNewTab: (SavedHost, String) -> Unit,
    onNewSession: (SavedHost) -> Unit,
    onHostError: (SavedHost) -> Unit,
    onAddHost: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    var page by remember { mutableStateOf(AddMenuPage.Root) }

    fun dispatchForHost(host: SavedHost, action: () -> Unit) {
        onDismissRequest()
        val state = hostStates[host.id]
        if (state?.phase == Phase.Failed && state.problem != null) {
            onHostError(host)
        } else {
            action()
        }
    }

    GlassPopover(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        overlay = overlay,
        minWidth = ADD_MENU_WIDTH,
        maxWidth = ADD_MENU_WIDTH,
        alignment = PopoverAlignment.End,
        anchorGap = ADD_MENU_ANCHOR_GAP,
        dimScale = 1f,
        onBack = {
            if (page != AddMenuPage.Root) page = AddMenuPage.Root else onDismissRequest()
        },
        onExitFinished = { page = AddMenuPage.Root },
    ) {
        val sessionGroups = remember(hosts, hostStates, cachedSessions) {
            buildAddMenuSessionGroups(hosts, hostStates, cachedSessions)
        }
        AnimatedContent(
            targetState = page,
            transitionSpec = { popoverPageTransition(forward = targetState != AddMenuPage.Root) },
            label = "homeAddMenuPage",
        ) { currentPage ->
            when (currentPage) {
                AddMenuPage.Root -> AddMenuRootPage(
                    hasSessions = sessionGroups.isNotEmpty(),
                    onNewTab = { page = AddMenuPage.ChooseSession },
                    onNewSession = { page = AddMenuPage.ChooseHost },
                    onAddHost = {
                        onDismissRequest()
                        onAddHost()
                    },
                )

                AddMenuPage.ChooseSession -> AddMenuChooseSessionPage(
                    sessionGroups = sessionGroups,
                    onBack = { page = AddMenuPage.Root },
                    onSelect = { host, sessionId ->
                        dispatchForHost(host) { onNewTab(host, sessionId) }
                    },
                )

                AddMenuPage.ChooseHost -> AddMenuChooseHostPage(
                    hosts = hosts,
                    hostStates = hostStates,
                    onBack = { page = AddMenuPage.Root },
                    onSelect = { host ->
                        dispatchForHost(host) { onNewSession(host) }
                    },
                )
            }
        }
    }
}

@Composable
private fun AddMenuRootPage(
    hasSessions: Boolean,
    onNewTab: () -> Unit,
    onNewSession: () -> Unit,
    onAddHost: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        AddMenuActionRow(
            icon = R.drawable.ic_add,
            title = stringResource(R.string.menu_new_tab),
            subtitle = stringResource(
                if (hasSessions) R.string.add_menu_choose_session else R.string.add_menu_no_sessions,
            ),
            showChevron = hasSessions,
            enabled = hasSessions,
            onClick = onNewTab,
        )
        AddMenuActionRow(
            icon = R.drawable.ic_session_add,
            title = stringResource(R.string.session_new),
            subtitle = stringResource(R.string.add_menu_choose_host),
            showChevron = true,
            enabled = true,
            onClick = onNewSession,
        )
        AddMenuActionRow(
            icon = R.drawable.ic_host_add,
            title = stringResource(R.string.action_add_host),
            subtitle = stringResource(R.string.add_menu_add_host_subtitle),
            showChevron = false,
            enabled = true,
            onClick = onAddHost,
        )
    }
}

@Composable
private fun AddMenuActionRow(
    @DrawableRes icon: Int,
    title: String,
    subtitle: String,
    showChevron: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val iconTint = if (enabled) Colors.accent else Colors.muted.copy(alpha = 0.5f)
    val titleTint = if (enabled) Colors.ink else Colors.muted
    Row(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.97f)
            .heightIn(min = 64.dp)
            .clip(AddMenuRowShape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, iconTint, size = 24.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = titleTint,
                fontSize = TextStyles.body,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                color = Colors.muted,
                fontSize = TextStyles.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (showChevron) {
            Spacer(Modifier.width(8.dp))
            Glyph(R.drawable.ic_chevron_right, Colors.muted, size = 20.dp)
        }
    }
}

@Composable
private fun AddMenuChooseSessionPage(
    sessionGroups: List<AddMenuSessionGroup>,
    onBack: () -> Unit,
    onSelect: (SavedHost, String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        GlassPopoverSubPageHeader(
            title = stringResource(R.string.add_menu_choose_session_title),
            onBack = onBack,
        )
        if (sessionGroups.isEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.add_menu_no_sessions),
                    color = Colors.muted,
                    fontSize = TextStyles.subhead,
                )
            }
        } else {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                sessionGroups.forEachIndexed { index, group ->
                    if (index > 0) Spacer(Modifier.height(6.dp))
                    Text(
                        group.host.label,
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    group.sessions.forEach { session ->
                        AddMenuChoiceRow(
                            icon = R.drawable.ic_session_stack,
                            iconTint = Colors.muted,
                            label = session.label,
                            onClick = { onSelect(group.host, session.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddMenuChooseHostPage(
    hosts: List<SavedHost>,
    hostStates: Map<String, PocketState>,
    onBack: () -> Unit,
    onSelect: (SavedHost) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        GlassPopoverSubPageHeader(
            title = stringResource(R.string.add_menu_choose_host_title),
            onBack = onBack,
        )
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            hosts.forEach { host ->
                val phase = hostStates[host.id]?.phase
                AddMenuChoiceRow(
                    icon = host.icon.drawableRes,
                    iconTint = if (phase == Phase.Live) Colors.ink else Colors.muted,
                    label = host.label,
                    onClick = { onSelect(host) },
                )
            }
        }
    }
}

@Composable
private fun AddMenuChoiceRow(@DrawableRes icon: Int, iconTint: Color, label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.97f)
            .heightIn(min = 48.dp)
            .clip(AddMenuRowShape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, iconTint, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            color = Colors.ink,
            fontSize = TextStyles.body,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
