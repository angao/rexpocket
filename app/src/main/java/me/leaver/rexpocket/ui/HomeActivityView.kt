package me.leaver.rexpocket.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.Phase
import kotlin.time.Duration.Companion.seconds

private enum class EyeMenuPage { Root, GroupBy }

private val EYE_MENU_WIDTH = 256.dp
private val EYE_MENU_ANCHOR_GAP = 12.dp
private val EyeMenuRowShape = RoundedCornerShape(Radius.card)

/**
 * Floating Eye activity button on the Home dock. Tapping toggles Activity View (turning the orb
 * into a prominent emerald glass sphere with a filled eye); long-pressing opens [EyeOptionsPopover].
 */
@Composable
internal fun EyeActivityButton(
    active: Boolean,
    hasActivityBadge: Boolean,
    menuOpen: Boolean,
    showIdleProcesses: Boolean,
    groupBy: ActivityGroupBy,
    canMarkAllRead: Boolean,
    popoverOverlay: SheetOverlayState,
    onToggle: () -> Unit,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onToggleIdleProcesses: () -> Unit,
    onSelectGroupBy: (ActivityGroupBy) -> Unit,
    onMarkAllRead: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val spoken = stringResource(R.string.action_show_active)
    val optionsLabel = stringResource(R.string.action_activity_options)
    val stateLabel = stringResource(if (active) R.string.filter_on else R.string.filter_off)

    Box {
        Box(
            Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onToggle,
                    onLongClickLabel = optionsLabel,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onOpenMenu()
                    },
                )
                .semantics {
                    contentDescription = spoken
                    stateDescription = stateLabel
                    customActions = listOf(
                        CustomAccessibilityAction(optionsLabel) {
                            onOpenMenu()
                            true
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(50.dp)
                    .then(
                        if (active) {
                            Modifier.accentGlassOrb(enabled = true, shape = CircleShape, fillAlpha = 1f)
                        } else {
                            Modifier.liquidGlass(touch = GlassTouch.Lift)
                        },
                    )
                    .indication(interaction, LocalIndication.current),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(
                    id = if (active) R.drawable.ic_eye_filled else R.drawable.ic_eye,
                    tint = if (active) Colors.onAccent else Colors.ink,
                    size = 22.dp,
                )
            }
            if (hasActivityBadge && !active) {
                Dot(
                    Colors.accent,
                    7.dp,
                    Modifier.align(Alignment.TopEnd).offset((-8).dp, 8.dp),
                )
            }
        }
        EyeOptionsPopover(
            expanded = menuOpen,
            showIdleProcesses = showIdleProcesses,
            groupBy = groupBy,
            canMarkAllRead = canMarkAllRead,
            overlay = popoverOverlay,
            onToggleIdleProcesses = onToggleIdleProcesses,
            onSelectGroupBy = onSelectGroupBy,
            onMarkAllRead = onMarkAllRead,
            onDismissRequest = onDismissMenu,
        )
    }
}

/**
 * Floating Liquid Glass popover opened by long-pressing the Home Eye button.
 */
@Composable
private fun EyeOptionsPopover(
    expanded: Boolean,
    showIdleProcesses: Boolean,
    groupBy: ActivityGroupBy,
    canMarkAllRead: Boolean,
    overlay: SheetOverlayState,
    onToggleIdleProcesses: () -> Unit,
    onSelectGroupBy: (ActivityGroupBy) -> Unit,
    onMarkAllRead: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    var page by remember { mutableStateOf(EyeMenuPage.Root) }

    GlassPopover(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        overlay = overlay,
        minWidth = EYE_MENU_WIDTH,
        maxWidth = EYE_MENU_WIDTH,
        alignment = PopoverAlignment.Center,
        anchorGap = EYE_MENU_ANCHOR_GAP,
        dimScale = 1f,
        onBack = {
            if (page != EyeMenuPage.Root) page = EyeMenuPage.Root else onDismissRequest()
        },
        onExitFinished = { page = EyeMenuPage.Root },
    ) {
        AnimatedContent(
            targetState = page,
            transitionSpec = { popoverPageTransition(forward = targetState != EyeMenuPage.Root) },
            label = "eyeOptionsPage",
        ) { currentPage ->
            when (currentPage) {
                EyeMenuPage.Root -> Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    EyeMenuRow(
                        checked = showIdleProcesses,
                        icon = R.drawable.ic_idle_zzz,
                        label = stringResource(R.string.activity_menu_idle_processes),
                        onClick = {
                            onToggleIdleProcesses()
                            onDismissRequest()
                        },
                    )
                    EyeMenuRow(
                        checked = null,
                        icon = R.drawable.ic_flag,
                        label = stringResource(R.string.activity_menu_group_by),
                        showChevron = true,
                        onClick = { page = EyeMenuPage.GroupBy },
                    )
                    EyeMenuRow(
                        checked = null,
                        icon = R.drawable.ic_check_circle,
                        label = stringResource(R.string.activity_menu_mark_all_read),
                        enabled = canMarkAllRead,
                        onClick = {
                            onMarkAllRead()
                            onDismissRequest()
                        },
                    )
                }

                EyeMenuPage.GroupBy -> Column(Modifier.fillMaxWidth()) {
                    GlassPopoverSubPageHeader(
                        title = stringResource(R.string.activity_menu_group_by),
                        onBack = { page = EyeMenuPage.Root },
                    )
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .selectableGroup()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        EyeGroupChoiceRow(
                            selected = groupBy == ActivityGroupBy.Status,
                            label = stringResource(R.string.activity_group_status),
                            onClick = {
                                onSelectGroupBy(ActivityGroupBy.Status)
                                onDismissRequest()
                            },
                        )
                        EyeGroupChoiceRow(
                            selected = groupBy == ActivityGroupBy.Session,
                            label = stringResource(R.string.activity_group_session),
                            onClick = {
                                onSelectGroupBy(ActivityGroupBy.Session)
                                onDismissRequest()
                            },
                        )
                        EyeGroupChoiceRow(
                            selected = groupBy == ActivityGroupBy.Host,
                            label = stringResource(R.string.activity_group_host),
                            onClick = {
                                onSelectGroupBy(ActivityGroupBy.Host)
                                onDismissRequest()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EyeMenuRow(
    checked: Boolean?,
    @DrawableRes icon: Int,
    label: String,
    showChevron: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val iconTint = if (enabled) Colors.accent else Colors.muted.copy(alpha = 0.5f)
    val labelTint = if (enabled) Colors.ink else Colors.muted
    val actionModifier = if (checked != null) {
        Modifier.toggleable(
            value = checked,
            enabled = enabled,
            interactionSource = interaction,
            indication = LocalIndication.current,
            role = Role.Checkbox,
            onValueChange = { onClick() },
        )
    } else {
        Modifier.clickable(
            interactionSource = interaction,
            indication = LocalIndication.current,
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.97f)
            .heightIn(min = 48.dp)
            .clip(EyeMenuRowShape)
            .then(actionModifier)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) {
            if (checked == true) Glyph(R.drawable.ic_check, Colors.accent, size = 16.dp)
        }
        Spacer(Modifier.width(6.dp))
        Glyph(icon, iconTint, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            color = labelTint,
            fontSize = TextStyles.body,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (showChevron) {
            Spacer(Modifier.width(6.dp))
            Glyph(R.drawable.ic_chevron_right, Colors.muted, size = 18.dp)
        }
    }
}

@Composable
private fun EyeGroupChoiceRow(selected: Boolean, label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.97f)
            .heightIn(min = 48.dp)
            .clip(EyeMenuRowShape)
            .selectable(
                selected = selected,
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) {
            if (selected) Glyph(R.drawable.ic_check, Colors.accent, size = 17.dp)
        }
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            color = Colors.ink,
            fontSize = TextStyles.body,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Activity list shown when the Home Eye mode is active, grouping tracked processes by status
 * (Working, Needs Attention, Done, Idle), session, or host.
 */
@Composable
internal fun HomeActivityList(
    groups: List<ActivityGroup>,
    groupBy: ActivityGroupBy,
    visibleHostsEmpty: Boolean,
    hostFilterMode: HostFilterMode,
    searchOpen: Boolean,
    detail: Boolean,
    sideInset: Dp,
    navBottom: Dp,
    listState: LazyListState,
    pullOffsetPx: () -> Float,
    selectedHostId: String?,
    opening: Opening?,
    collapsedSections: Set<String>,
    onToggleSectionCollapse: (String) -> Unit,
    onRenameTab: (
        hostId: String,
        sessionId: String,
        windowId: String,
        currentLabel: String,
        defaultTitle: String,
    ) -> Unit,
    onResetFilters: () -> Unit,
    actions: HomeActions,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (groups.isNotEmpty()) {
        LaunchedEffect(lifecycleOwner) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    nowMs = System.currentTimeMillis()
                    delay(30.seconds)
                }
            }
        }
    }

    LazyColumn(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = pullOffsetPx() * 0.55f },
        state = listState,
        contentPadding = PaddingValues(
            start = sideInset,
            end = sideInset,
            top = if (searchOpen || detail) 0.dp else 8.dp,
            bottom = if (searchOpen) 16.dp else navBottom + 110.dp,
        ),
    ) {
        groups.forEachIndexed { index, group ->
            val expanded = group.id !in collapsedSections || searchOpen
            item(key = "activity-header-${group.id}", contentType = "activity-header") {
                Column(Modifier.animateItem()) {
                    if (index > 0) Spacer(Modifier.height(10.dp))
                    ActivitySectionHeader(
                        title = group.title,
                        expanded = expanded,
                        onToggle = {
                            actions.onBrowse()
                            if (!searchOpen) onToggleSectionCollapse(group.id)
                        },
                    )
                }
            }
            if (expanded) {
                item(key = "activity-card-${group.id}", contentType = "activity-card") {
                    Column(Modifier.animateItem()) {
                        ActivityCard(
                            group = group,
                            groupBy = groupBy,
                            nowMs = nowMs,
                            detail = detail,
                            selectedHostId = selectedHostId,
                            opening = opening,
                            swipeEnabled = !searchOpen,
                            onOpen = { item ->
                                actions.onOpenTab(item.host, item.session.id, item.window.id, item.recordBlockId)
                            },
                            onRenameTab = { item, defaultTitle ->
                                onRenameTab(
                                    item.host.id,
                                    item.session.id,
                                    item.window.id,
                                    customTabLabel(item.window.label),
                                    defaultTitle,
                                )
                            },
                            onCloseTab = { item ->
                                actions.onCloseTab(item.host.id, item.session.id, item.window.id)
                            },
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
        if (groups.isEmpty()) {
            item(key = "no-activity", contentType = "empty") {
                NotFound(
                    text = stringResource(
                        when {
                            visibleHostsEmpty && hostFilterMode == HostFilterMode.Online ->
                                R.string.host_filter_no_online

                            visibleHostsEmpty && hostFilterMode == HostFilterMode.Selected ->
                                R.string.host_filter_no_selected

                            searchOpen -> R.string.search_none

                            else -> R.string.no_activity
                        },
                    ),
                    onReset = onResetFilters,
                )
            }
        }
    }
}

@Composable
private fun ActivitySectionHeader(title: String, expanded: Boolean, onToggle: () -> Unit) {
    val folded = stringResource(R.string.state_folded)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(Radius.chip))
            .clickable(onClick = onToggle)
            .semantics { if (!expanded) stateDescription = folded }
            .padding(start = KEY_MARK),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            color = Colors.muted,
            fontSize = TextStyles.subhead,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        FoldChevron(expanded)
    }
}

@Composable
private fun ActivityCard(
    group: ActivityGroup,
    groupBy: ActivityGroupBy,
    nowMs: Long,
    detail: Boolean,
    selectedHostId: String?,
    opening: Opening?,
    swipeEnabled: Boolean,
    onOpen: (ActivityItem) -> Unit,
    onRenameTab: (ActivityItem, defaultTitle: String) -> Unit,
    onCloseTab: (ActivityItem) -> Unit,
) {
    val cardBg = Colors.cardGlass.compositeOver(Colors.bg)
    val rimBrush = glassSheetRimBrush(Colors.isDark)
    val resources = LocalResources.current
    val renameLabel = stringResource(R.string.menu_rename_tab)
    val closeLabel = stringResource(R.string.menu_close_tab)

    SwipeableCardGroup(
        groupKey = "activity-${group.id}",
        items = group.items,
        itemId = { it.itemKey },
        cardRadius = TAB_CARD_RADIUS,
        surfaceColor = cardBg,
        rimBrush = rimBrush,
        dividerStart = KEY_TEXT,
        dividerEnd = KEY_MARK,
        swipeEnabled = swipeEnabled,
        restingContainerModifier = Modifier.glassCard(TabCardShape),
        rowEnabled = { item ->
            item.state.phase == Phase.Live &&
                opening?.blocks(Opening.Existing(item.host.id, item.session.id, item.window.id)) != true
        },
        primaryAction = { item ->
            val defaultTitle = defaultTabTitle(item.view, item.window, item.state).fullText
            SwipeAction(
                icon = R.drawable.ic_edit,
                label = renameLabel,
                fill = Colors.accentFill,
                contentColor = Colors.onAccent,
                onClick = { onRenameTab(item, defaultTitle) },
            )
        },
        secondaryAction = { item ->
            SwipeAction(
                icon = R.drawable.ic_close,
                label = closeLabel,
                fill = Colors.dangerFill,
                contentColor = Colors.onDangerFill,
                onClick = { onCloseTab(item) },
            )
        },
    ) { item ->
        val tabOpening = opening?.blocks(Opening.Existing(item.host.id, item.session.id, item.window.id)) == true
        val isOpen = detail &&
            selectedHostId == item.host.id &&
            item.state.activeSessionId == item.session.id &&
            item.state.view?.activeWindowId == item.window.id
        ActivityRow(
            item = item,
            subtitle = if (groupBy == ActivityGroupBy.Session) item.host.label else item.session.label,
            elapsed = formatActivityElapsed(item.record.updatedAtMs, nowMs, resources),
            cardBg = cardBg,
            opening = tabOpening,
            open = isOpen,
            onOpen = { onOpen(item) },
        )
    }
}

@Composable
private fun ActivityRow(
    item: ActivityItem,
    subtitle: String,
    elapsed: String?,
    cardBg: Color,
    opening: Boolean,
    open: Boolean,
    onOpen: () -> Unit,
) {
    val selected = stringResource(R.string.state_selected)
    val statusWordText = statusWord(item.record)
    val working = item.record.state == "working"
    val blocked = item.record.state == "blocked"
    val failed = item.record.state == "error"
    val badgeText = item.record.msg?.trim()?.takeIf { it.isNotEmpty() }
        ?: if (blocked || failed) statusWordText else null
    val badgeTextColor = when {
        blocked -> Colors.amber
        failed -> Colors.danger
        else -> Colors.muted
    }

    Box(
        Modifier
            .fillMaxWidth()
            .background(if (open) Colors.keyOn else Color.Transparent)
            .clickable(enabled = !opening, role = Role.Button, onClick = onOpen)
            .semantics {
                val parts = buildList {
                    if (open) add(selected)
                    statusWordText?.let(::add)
                    if (!badgeText.isNullOrEmpty() && badgeText != statusWordText) add(badgeText)
                }
                if (parts.isNotEmpty()) stateDescription = parts.joinToString(", ")
            },
    ) {
        if (open) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 4.dp)
                    .size(width = 3.dp, height = 28.dp)
                    .clip(CircleShape)
                    .background(Colors.accent),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .padding(start = KEY_MARK, end = 12.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val surface = if (open) Colors.keyOn.compositeOver(cardBg) else cardBg
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TabPaneIcons(item.window, item.state, size = TILE, outline = surface)
                    Spacer(Modifier.width(KEY_TEXT - KEY_MARK - TILE))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TabTitleLabel(
                                title = item.title,
                                color = Colors.ink,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            if (working) {
                                Spacer(Modifier.width(8.dp))
                                TabWorkingDots()
                            } else if (blocked) {
                                Spacer(Modifier.width(8.dp))
                                Dot(Colors.amber, 7.dp)
                            } else if (failed) {
                                Spacer(Modifier.width(8.dp))
                                Dot(Colors.danger, 7.dp)
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                subtitle,
                                color = Colors.muted,
                                fontSize = TextStyles.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (elapsed != null) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    elapsed,
                                    color = Colors.muted,
                                    fontSize = TextStyles.label,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                if (badgeText != null) {
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier
                            .padding(start = KEY_TEXT - KEY_MARK)
                            .clip(CapsuleShape)
                            .background(Colors.key)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            badgeText,
                            color = badgeTextColor,
                            fontSize = TextStyles.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            Glyph(R.drawable.ic_chevron_right, Colors.muted, size = 22.dp)
        }
    }
}
