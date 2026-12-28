package me.leaver.rexpocket.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.backdrop.backdrops.layerBackdrop
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.ListedSession
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.data.HostIcon
import me.leaver.rexpocket.data.SavedHost

internal fun sessionGridPages(state: PocketState, fallbackView: SessionView): List<ListedSession> =
    state.sessions.ifEmpty { listOf(ListedSession(fallbackView.sessionId, fallbackView.label)) }

internal fun resolveSessionGridPageIndex(
    pages: List<ListedSession>,
    trackedSessionId: String?,
    fallbackIndex: Int,
): Int {
    if (pages.isEmpty()) return 0
    val trackedIndex = trackedSessionId?.let { id -> pages.indexOfFirst { it.id == id } } ?: -1
    return if (trackedIndex >= 0) trackedIndex else fallbackIndex.coerceIn(0, pages.lastIndex)
}

internal fun sessionGridViewFor(state: PocketState, fallbackView: SessionView, sessionId: String): SessionView? =
    state.views[sessionId] ?: fallbackView.takeIf { it.sessionId == sessionId }

/**
 * Full-screen Liquid Glass multitasking tab switcher inspired by Rex iOS:
 * a horizontal pager over the current host's sessions, where each page shows an adaptive
 * multi-column grid of terminal-themed tab preview cards, with a bottom host/session pill
 * and interactive session page dots.
 */
@Composable
internal fun SessionGridSheet(
    state: PocketState,
    view: SessionView,
    hostId: String?,
    hosts: List<SavedHost>,
    hostLabel: String,
    onDismiss: () -> Unit,
    onSelectTab: (sessionId: String, windowId: String) -> Unit,
    onTabActions: (sessionId: String, windowId: String) -> Unit,
    onNewTab: (sessionId: String) -> Unit,
    onOpenSession: (sessionId: String) -> Unit,
    onSelectHost: (SavedHost) -> Unit,
    onAddHost: () -> Unit,
    onOpenActions: (sessionId: String) -> Unit,
    hostStatesFlow: StateFlow<Map<String, PocketState>>? = null,
    hostIcon: HostIcon = HostIcon.Desktop,
) {
    var hostMenuOpen by remember { mutableStateOf(false) }
    val popoverOverlay = remember { SheetOverlayState() }
    val pages = sessionGridPages(state, view)
    val pageIds = pages.map { it.id }
    val initialIndex = remember {
        resolveSessionGridPageIndex(pages, state.activeSessionId ?: view.sessionId, 0)
    }
    val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val themeColors = Colors.activeTerminalPreset.colors(Colors.appIsDark)

    val trackedSessionId = remember { MutableRef(pages.getOrNull(initialIndex)?.id ?: view.sessionId) }
    val hapticSessionId = remember { MutableRef(trackedSessionId.value) }
    val lastPageIds = remember { MutableRef(pageIds) }
    LaunchedEffect(pagerState.currentPage, pageIds) {
        if (pageIds != lastPageIds.value) {
            lastPageIds.value = pageIds
            val target = resolveSessionGridPageIndex(pages, trackedSessionId.value, pagerState.currentPage)
            if (target != pagerState.currentPage) {
                pagerState.scrollToPage(target)
            }
            val nextId = pages.getOrNull(target)?.id ?: trackedSessionId.value
            trackedSessionId.value = nextId
            hapticSessionId.value = nextId
        } else {
            trackedSessionId.value = pages.getOrNull(pagerState.currentPage)?.id ?: trackedSessionId.value
        }
    }

    LaunchedEffect(pagerState.settledPage, pageIds) {
        if (pageIds != lastPageIds.value) return@LaunchedEffect
        val settledId = pages.getOrNull(pagerState.settledPage)?.id ?: return@LaunchedEffect
        if (settledId != hapticSessionId.value) {
            hapticSessionId.value = settledId
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    val currentPageIndex = pagerState.currentPage.coerceIn(0, pages.lastIndex)
    val currentPageSession = pages[currentPageIndex]
    val currentPageView = sessionGridViewFor(state, view, currentPageSession.id)
    val headerTab = currentPageView?.activeWindow()
    val headerTitle = headerTab?.let { tabTitle(currentPageView, it, state) }
    val headerSessionLabel = currentPageView?.label ?: currentPageSession.label

    val blurActive = LocalModalWindowBlur.current == true
    val enterScale = remember { Animatable(0.95f) }
    val enterAlpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        launch { enterScale.animateTo(1f, spring(dampingRatio = 0.88f, stiffness = 360f)) }
        launch { enterAlpha.animateTo(1f, tween(220, easing = SheetEaseOut)) }
    }
    val sheetBase = if (blurActive) Colors.glassSheet else Colors.glassSheetOpaque
    val opaqueGridBase = sheetBase.compositeOver(Colors.bg)
    val gridBackdrop = rememberGlassBackdrop(baseColor = opaqueGridBase)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = enterScale.value
                scaleY = enterScale.value
                alpha = enterAlpha.value
            },
    ) {
        val gridColumns = when {
            maxWidth >= 900.dp -> 4
            maxWidth >= 600.dp -> 3
            else -> 2
        }
        val gridMaxWidth = 1040.dp
        val gridSideInset = if (maxWidth > gridMaxWidth) (maxWidth - gridMaxWidth) / 2 + 16.dp else 16.dp
        val hasSessionDots = pages.size > 1
        // Single backdrop capture over the sheet base for floating controls.
        Box(Modifier.fillMaxSize().layerBackdrop(gridBackdrop).background(sheetBase)) {
            Box(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .displayCutoutPadding(),
            ) {
                HorizontalPager(
                    state = pagerState,
                    key = { pages[it].id },
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    val pageSession = pages[page]
                    val pageView = sessionGridViewFor(state, view, pageSession.id)
                    val isCurrentSession = pageSession.id == state.activeSessionId
                    if (pageView != null) {
                        val pageActiveTab = pageView.activeWindow()
                        val gridItems = remember(pageView.windows) { pageView.windows + listOf<WindowInfo?>(null) }
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(gridColumns),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = gridSideInset,
                                end = gridSideInset,
                                top = 76.dp,
                                bottom = if (hasSessionDots) 152.dp else 126.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            items(
                                items = gridItems,
                                key = { it?.id ?: "__new__" },
                                contentType = { if (it != null) "tab" else "new" },
                            ) { item ->
                                if (item != null) {
                                    TabPreviewCard(
                                        view = pageView,
                                        window = item,
                                        state = state,
                                        active = isCurrentSession && item.id == pageActiveTab?.id,
                                        themeColors = themeColors,
                                        iconOutline = opaqueGridBase,
                                        onClick = { onSelectTab(pageSession.id, item.id) },
                                        onLongClick = { onTabActions(pageSession.id, item.id) },
                                    )
                                } else {
                                    NewTabGridCard(onClick = { onNewTab(pageSession.id) })
                                }
                            }
                        }
                    } else {
                        SessionUnloadedGridPage(
                            sessionLabel = pageSession.label,
                            sideInset = gridSideInset,
                            bottomInset = if (hasSessionDots) 152.dp else 126.dp,
                            onOpen = { onOpenSession(pageSession.id) },
                        )
                    }
                }
            }
        }

        // Floating Liquid Glass top bar and bottom host switcher over the grid.
        CompositionLocalProvider(LocalGlassBackdrop provides gridBackdrop) {
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                    .displayCutoutPadding()
                    .height(64.dp)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundButton(
                    R.drawable.ic_close,
                    stringResource(R.string.action_close),
                    onDismiss,
                    floating = true,
                    size = 50.dp,
                    iconSize = 22.dp,
                )
                Spacer(Modifier.width(8.dp))
                Row(
                    Modifier
                        .weight(1f)
                        .height(50.dp)
                        .liquidGlass(shape = CapsuleShape)
                        .padding(start = 10.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TabPaneIcons(
                        headerTab,
                        state,
                        size = 28.dp,
                        outline = Colors.glassFillSolid,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        if (headerTitle != null) {
                            TabTitleLabel(
                                title = headerTitle,
                                color = Colors.ink,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                headerSessionLabel,
                                color = Colors.muted,
                                fontSize = TextStyles.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Text(
                                headerSessionLabel,
                                color = Colors.ink,
                                fontSize = TextStyles.subhead,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                RoundButton(
                    R.drawable.ic_more,
                    stringResource(R.string.action_more),
                    { onOpenActions(currentPageSession.id) },
                    floating = true,
                    size = 50.dp,
                    iconSize = 22.dp,
                )
            }

            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = 14.dp,
                        bottom = if (hasSessionDots) 12.dp else 24.dp,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box {
                    Row(
                        Modifier
                            .heightIn(min = 48.dp)
                            .liquidGlass(CapsuleShape, touch = GlassTouch.Lift)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.action_switch_host),
                                onClick = { hostMenuOpen = !hostMenuOpen },
                            )
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph(hostIcon.drawableRes, Colors.ink, size = 18.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            hostLabel.ifBlank { stringResource(R.string.sessions) },
                            color = Colors.ink,
                            fontSize = TextStyles.subhead,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(6.dp))
                        Glyph(R.drawable.ic_swap, Colors.muted, size = 16.dp)
                    }
                    HostSwitcherPopover(
                        expanded = hostMenuOpen,
                        hosts = hosts,
                        hostStatesFlow = hostStatesFlow,
                        currentHostId = hostId,
                        overlay = popoverOverlay,
                        onSelectHost = { host ->
                            hostMenuOpen = false
                            if (host.id != hostId) onSelectHost(host)
                        },
                        onAddHost = {
                            hostMenuOpen = false
                            onAddHost()
                        },
                        onDismissRequest = { hostMenuOpen = false },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    headerSessionLabel,
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasSessionDots) {
                    val selectedText = stringResource(R.string.state_selected)
                    val dotSwipeThresholdPx = with(LocalDensity.current) { 36.dp.toPx() }
                    val latestPageCount by rememberUpdatedState(pages.size)
                    val latestCurrentPage by rememberUpdatedState(currentPageIndex)
                    Row(
                        Modifier
                            .horizontalScroll(rememberScrollState())
                            .pointerInput(dotSwipeThresholdPx, isRtl) {
                                var dotDragTotal = 0f
                                detectHorizontalDragGestures(
                                    onDragStart = { dotDragTotal = 0f },
                                    onDragCancel = { dotDragTotal = 0f },
                                    onDragEnd = {
                                        if (kotlin.math.abs(dotDragTotal) >= dotSwipeThresholdPx) {
                                            val effective = if (isRtl) -dotDragTotal else dotDragTotal
                                            val target = (latestCurrentPage + if (effective < 0f) 1 else -1)
                                                .coerceIn(0, (latestPageCount - 1).coerceAtLeast(0))
                                            if (target != latestCurrentPage) {
                                                scope.launch { pagerState.animateScrollToPage(target) }
                                            }
                                        }
                                        dotDragTotal = 0f
                                    },
                                    onHorizontalDrag = { _, dragAmount -> dotDragTotal += dragAmount },
                                )
                            }
                            .selectableGroup(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        pages.forEachIndexed { index, session ->
                            val current = index == currentPageIndex
                            Box(
                                Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .selectable(
                                        selected = current,
                                        role = Role.Tab,
                                        onClick = {
                                            if (!current) {
                                                scope.launch { pagerState.animateScrollToPage(index) }
                                            }
                                        },
                                    )
                                    .semantics {
                                        contentDescription = session.label
                                        if (current) stateDescription = selectedText
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier
                                        .size(if (current) 8.dp else 6.dp)
                                        .clip(CircleShape)
                                        .background(if (current) Colors.ink else Colors.muted.copy(alpha = 0.45f)),
                                )
                            }
                        }
                    }
                }
            }
        }
        SheetOverlayHost(popoverOverlay, gridBackdrop)
    }
}

private val HostMenuRowShape = RoundedCornerShape(Radius.card)

@Composable
private fun HostSwitcherPopover(
    expanded: Boolean,
    hosts: List<SavedHost>,
    hostStatesFlow: StateFlow<Map<String, PocketState>>?,
    currentHostId: String?,
    overlay: SheetOverlayState,
    onSelectHost: (SavedHost) -> Unit,
    onAddHost: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    GlassPopover(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        overlay = overlay,
        minWidth = 232.dp,
        maxWidth = 268.dp,
        alignment = PopoverAlignment.Center,
        anchorGap = 12.dp,
        dimScale = 0.45f,
    ) {
        val hostStates = hostStatesFlow?.collectAsStateWithLifecycle()?.value.orEmpty()
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Column(
                Modifier.fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                hosts.forEach { host ->
                    val phase = hostStates[host.id]?.phase
                    HostSwitcherRow(
                        icon = host.icon.drawableRes,
                        iconTint = when (phase) {
                            Phase.Live -> Colors.ink
                            Phase.Failed -> Colors.danger
                            else -> Colors.muted
                        },
                        statusDot = when (phase) {
                            Phase.Failed -> Colors.danger
                            else -> null
                        },
                        label = host.label,
                        selected = host.id == currentHostId,
                        onClick = { onSelectHost(host) },
                    )
                }
            }
            if (hosts.isNotEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .height(0.5.dp)
                        .background(Colors.line),
                )
            }
            HostSwitcherRow(
                icon = R.drawable.ic_host_add,
                iconTint = Colors.accent,
                statusDot = null,
                label = stringResource(R.string.action_add_host),
                selected = null,
                onClick = onAddHost,
            )
        }
    }
}

@Composable
private fun HostSwitcherRow(
    icon: Int,
    iconTint: Color,
    statusDot: Color?,
    label: String,
    selected: Boolean?,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val clickModifier = if (selected != null) {
        Modifier.selectable(
            selected = selected,
            interactionSource = interaction,
            indication = LocalIndication.current,
            role = Role.RadioButton,
            onClick = onClick,
        )
    } else {
        Modifier.clickable(
            interactionSource = interaction,
            indication = LocalIndication.current,
            role = Role.Button,
            onClick = onClick,
        )
    }
    Row(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.97f)
            .heightIn(min = 48.dp)
            .clip(HostMenuRowShape)
            .then(clickModifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, iconTint, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            color = Colors.ink,
            fontSize = TextStyles.body,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (statusDot != null && selected != true) {
            Spacer(Modifier.width(8.dp))
            Dot(statusDot, 7.dp)
        }
        if (selected == true) {
            Spacer(Modifier.width(10.dp))
            Glyph(R.drawable.ic_check, Colors.accent, size = 18.dp)
        }
    }
}

private val PreviewCardShape = RoundedCornerShape(Radius.card)

@Composable
private fun SessionUnloadedGridPage(
    sessionLabel: String,
    sideInset: androidx.compose.ui.unit.Dp,
    bottomInset: androidx.compose.ui.unit.Dp,
    onOpen: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxSize()
            .padding(start = sideInset, end = sideInset, top = 76.dp, bottom = bottomInset),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .height(176.dp)
                .glassPressScale(interaction, pressedScale = 0.97f)
                .glassCard(surfaceColor = Colors.cardGlass)
                .clickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onOpen,
                )
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                sessionLabel,
                color = Colors.ink,
                fontSize = TextStyles.subhead,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.session_open_to_load),
                color = Colors.accent,
                fontSize = TextStyles.label,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun TabPreviewCard(
    view: SessionView,
    window: WindowInfo,
    state: PocketState,
    active: Boolean,
    themeColors: TerminalThemeColors,
    iconOutline: Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val title = tabTitle(view, window, state)
    val program = tabProgram(window, state)
    val paneCount = window.blocks.size
    val activity = remember(window, state.blockStatus) {
        window.blocks.firstNotNullOfOrNull { state.blockStatus[it.id]?.takeIf { r -> r.isActive } }
            ?: window.blocks.firstNotNullOfOrNull { state.blockStatus[it.id] }
    }
    val paneLines = remember(window, state.programs, state.directories, state.blockStatus) {
        window.blocks.take(3).map { block ->
            paneTitle(block, state.programs[block.id], state.directories[block.id]?.displayPath) to
                state.blockStatus[block.id]
        }
    }
    val dark = Colors.isDark
    val interaction = remember { MutableInteractionSource() }
    val previewTint = terminalPreviewTint(themeColors.background, dark)
    val activeBorderColor = if (dark) Colors.ink.copy(alpha = 0.78f) else Colors.ink.copy(alpha = 0.52f)

    Column(
        Modifier
            .fillMaxWidth()
            .glassPressScale(interaction, pressedScale = 0.97f)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        // Translucent Kyant0 Liquid Glass preview surface tinted by the active terminal theme
        Column(
            Modifier
                .fillMaxWidth()
                .height(176.dp)
                .then(
                    if (active) {
                        Modifier
                            .outerGlassShadow(
                                shape = PreviewCardShape,
                                dark = dark,
                                radius = 12.dp,
                                offsetY = 3.dp,
                            )
                            .clip(PreviewCardShape)
                            .background(previewTint)
                            .border(1.75.dp, activeBorderColor, PreviewCardShape)
                    } else {
                        Modifier.glassCard(shape = PreviewCardShape, surfaceColor = previewTint)
                    },
                )
                .indication(interaction, LocalIndication.current)
                .padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Miniature terminal header row
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    if (program != null) "$ $program" else "$",
                    color = themeColors.foreground.copy(alpha = 0.85f),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (paneCount > 1) {
                    Text(
                        pluralStringResource(R.plurals.pane_count, paneCount, paneCount),
                        color = themeColors.foreground.copy(alpha = 0.65f),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                    )
                }
            }

            // Middle structured preview of panes & status inside this tab.
            // Scope semantic status colors to the terminal preview's own luminance so cross-polarity
            // combinations (e.g. Light app + Dracula terminal) stay WCAG AA+ legible.
            val previewDark = isDarkSurface(themeColors.background)
            RexSurfaceAppearance(dark = previewDark) {
                Column(
                    Modifier.weight(1f).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    paneLines.forEach { (prog, rec) ->
                        val word = rec?.let { statusWord(it) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Dot(rec?.let { statusTint(it) } ?: themeColors.cursor.copy(alpha = 0.65f), 5.dp)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (word != null) "$prog · $word" else prog,
                                color = themeColors.foreground.copy(alpha = 0.88f),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Bottom subtle prompt line
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val statusColor = activity?.let { statusTint(it) } ?: themeColors.cursor
                    val statusLabel = activity?.let { statusWord(it) }
                    if (statusLabel != null) {
                        Dot(statusColor, 6.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            statusLabel,
                            color = statusColor,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(
                            "> _",
                            color = themeColors.foreground.copy(alpha = 0.55f),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }

        // Card footer below thumbnail: icon + title
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, start = 2.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TabPaneIcons(window, state, size = 22.dp, outline = iconOutline)
            Spacer(Modifier.width(8.dp))
            TabTitleLabel(
                title = title,
                color = Colors.ink,
                fontSize = TextStyles.label,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun NewTabGridCard(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .fillMaxWidth()
            .height(176.dp)
            .glassPressScale(interaction, pressedScale = 0.97f)
            .glassCard(surfaceColor = Colors.cardGlass)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Glyph(R.drawable.ic_add, Colors.accent, size = 28.dp)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.menu_new_tab),
            color = Colors.accent,
            fontSize = TextStyles.label,
            fontWeight = FontWeight.Medium,
        )
    }
}
