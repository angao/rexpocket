package me.leaver.rexpocket.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.data.HostIcon

/**
 * Full-screen Liquid Glass multitasking tab switcher inspired by Rex iOS:
 * an adaptive multi-column grid of terminal-themed tab preview cards, with a bottom host/session
 * pill and session page dots for jumping directly between sessions.
 */
@Composable
internal fun SessionGridSheet(
    state: PocketState,
    view: SessionView,
    hostLabel: String,
    hostIcon: HostIcon = HostIcon.Desktop,
    onDismiss: () -> Unit,
    onSelectTab: (String) -> Unit,
    onTabActions: (String) -> Unit,
    onNewTab: () -> Unit,
    onOpenSession: (String) -> Unit,
    onOpenSessionsList: () -> Unit,
    onOpenActions: () -> Unit,
) {
    val activeTab = view.activeWindow()
    val activeTitle = activeTab?.let { tabTitle(view, it, state) }
    val activePath = state.workingDirectory?.displayPath
    val themeColors = Colors.activeTerminalPreset.colors(Colors.appIsDark)

    HostedModalWindow(
        onDismissRequest = onDismiss,
        blurRadius = 28.dp,
        systemBarsDark = Colors.appIsDark,
    ) { blurActive ->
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
            val hasSessionDots = state.sessions.size > 1
            // Single backdrop capture over the sheet base for floating controls.
            Box(Modifier.fillMaxSize().glassBackdropSource(gridBackdrop).background(sheetBase)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding(),
                ) {
                    val gridItems = remember(view.windows) { view.windows + listOf<WindowInfo?>(null) }
                    val haptics = LocalHapticFeedback.current
                    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                    val swipeThresholdPx = with(LocalDensity.current) { 72.dp.toPx() }
                    val maxDragVisualPx = with(LocalDensity.current) { 96.dp.toPx() }
                    val currentSessions by rememberUpdatedState(state.sessions)
                    val currentSessionId by rememberUpdatedState(state.activeSessionId)
                    val currentOpenSession by rememberUpdatedState(onOpenSession)
                    val canSwipeSessions = state.sessions.size > 1
                    val dragScope = rememberCoroutineScope()
                    val dragOffset = remember { Animatable(0f) }
                    var settleJob by remember { mutableStateOf<Job?>(null) }
                    LaunchedEffect(canSwipeSessions, isRtl, maxDragVisualPx) {
                        settleJob?.cancel()
                        dragOffset.snapTo(0f)
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridColumns),
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (canSwipeSessions) {
                                    Modifier.pointerInput(swipeThresholdPx, maxDragVisualPx, isRtl) {
                                        var dragTotal = 0f
                                        fun resetDrag() {
                                            dragTotal = 0f
                                            settleJob?.cancel()
                                            settleJob = dragScope.launch {
                                                dragOffset.animateTo(
                                                    0f,
                                                    spring(
                                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                                        stiffness = Spring.StiffnessMedium,
                                                    ),
                                                )
                                            }
                                        }
                                        detectHorizontalDragGestures(
                                            onDragStart = {
                                                settleJob?.cancel()
                                                dragTotal = dragOffset.value / 0.45f
                                            },
                                            onDragCancel = { resetDrag() },
                                            onDragEnd = {
                                                val list = currentSessions
                                                if (list.size > 1 && kotlin.math.abs(dragTotal) >= swipeThresholdPx) {
                                                    val idx = list.indexOfFirst { it.id == currentSessionId }
                                                    if (idx >= 0) {
                                                        val effectiveDrag = if (isRtl) -dragTotal else dragTotal
                                                        val next = if (effectiveDrag < 0f) idx + 1 else idx - 1
                                                        if (next in list.indices) {
                                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            currentOpenSession(list[next].id)
                                                        }
                                                    }
                                                }
                                                resetDrag()
                                            },
                                            onHorizontalDrag = { change, dragAmount ->
                                                if (currentSessions.size <= 1) return@detectHorizontalDragGestures
                                                change.consume()
                                                dragTotal += dragAmount
                                                val target = (dragTotal * 0.45f).coerceIn(-maxDragVisualPx, maxDragVisualPx)
                                                dragScope.launch(start = CoroutineStart.UNDISPATCHED) { dragOffset.snapTo(target) }
                                            },
                                        )
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .graphicsLayer { translationX = dragOffset.value },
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
                                    view = view,
                                    window = item,
                                    state = state,
                                    active = item.id == activeTab?.id,
                                    themeColors = themeColors,
                                    iconOutline = opaqueGridBase,
                                    onClick = { onSelectTab(item.id) },
                                    onLongClick = { onTabActions(item.id) },
                                )
                            } else {
                                NewTabGridCard(onClick = onNewTab)
                            }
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
                            .liquidGlass(shape = CapsuleShape, elevation = 14.dp)
                            .padding(start = 10.dp, end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TabPaneIcons(
                            activeTab,
                            state,
                            size = 32.dp,
                            outline = Colors.glassFillSolid,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SingleLineLabel(
                                    activeTitle?.text.orEmpty(),
                                    color = Colors.ink,
                                    fontWeight = FontWeight.SemiBold,
                                    keepPathEnd = activeTitle?.fromDirectory == true,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (activePath != null && activeTitle?.fromDirectory != true && activeTitle?.text?.contains(
                                        activePath
                                    ) != true
                                ) {
                                    Spacer(Modifier.width(6.dp))
                                    SingleLineLabel(
                                        activePath,
                                        color = Colors.muted,
                                        fontSize = TextStyles.subhead,
                                        keepPathEnd = true,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                }
                            }
                            Text(
                                view.label,
                                color = Colors.muted,
                                fontSize = TextStyles.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    RoundButton(
                        R.drawable.ic_more,
                        stringResource(R.string.action_more),
                        onOpenActions,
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
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            top = 14.dp,
                            bottom = if (hasSessionDots) 12.dp else 24.dp,
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val switcherInteraction = remember { MutableInteractionSource() }
                    Row(
                        Modifier
                            .heightIn(min = 48.dp)
                            .floating(CapsuleShape, touch = GlassTouch.Lift)
                            .clickable(
                                interactionSource = switcherInteraction,
                                indication = LocalIndication.current,
                                role = Role.Button,
                                onClick = onOpenSessionsList,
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
                        )
                        Spacer(Modifier.width(6.dp))
                        Glyph(R.drawable.ic_swap, Colors.muted, size = 16.dp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        view.label,
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (hasSessionDots) {
                        Row(
                            Modifier.selectableGroup(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            state.sessions.forEach { session ->
                                val current = session.id == state.activeSessionId
                                Box(
                                    Modifier
                                        .size(width = 24.dp, height = 48.dp)
                                        .clip(CircleShape)
                                        .selectable(
                                            selected = current,
                                            role = Role.Tab,
                                            onClick = { if (!current) onOpenSession(session.id) },
                                        )
                                        .semantics { contentDescription = session.label },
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
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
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
    val focusedBlock = window.focusedBlock()
    val directory = focusedBlock?.id?.let { state.directories[it]?.displayPath }
    val program = tabProgram(window, state)
    val paneCount = window.blocks.size
    val activity = remember(window, state.blockStatus) {
        window.blocks.firstNotNullOfOrNull { state.blockStatus[it.id]?.takeIf { r -> r.isActive } }
            ?: window.blocks.firstNotNullOfOrNull { state.blockStatus[it.id] }
    }
    val paneLines = remember(window, state.programs, state.blockStatus) {
        window.blocks.take(3).map { block ->
            paneTitle(block, state.programs[block.id]) to state.blockStatus[block.id]
        }
    }
    val busy = activity?.isActive == true
    val dark = Colors.isDark
    val interaction = remember { MutableInteractionSource() }
    val cardShape = RoundedCornerShape(Radius.card)
    val previewTint = terminalPreviewTint(themeColors.background, dark)
    val accent = Colors.accent
    val activeRim = remember(dark, accent) {
        Brush.linearGradient(
            0.0f to accent.copy(alpha = 0.92f),
            0.5f to accent.copy(alpha = 0.42f),
            1.0f to accent.copy(alpha = 0.78f),
        )
    }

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
                        Modifier.shadow(
                            elevation = 10.dp,
                            shape = cardShape,
                            clip = false,
                            ambientColor = Colors.accent.copy(alpha = 0.35f),
                            spotColor = Colors.accent.copy(alpha = 0.35f),
                        )
                    } else {
                        Modifier
                    },
                )
                .glassCard(shape = cardShape, surfaceColor = previewTint)
                .then(
                    if (active) {
                        Modifier
                            .background(Colors.accent.copy(alpha = if (dark) 0.07f else 0.05f))
                            .border(1.25.dp, activeRim, cardShape)
                    } else {
                        Modifier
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
                    if (directory != null) {
                        Text(
                            directory,
                            color = themeColors.foreground.copy(alpha = 0.72f),
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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

        // Card footer below thumbnail: icon + title + status dot
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, start = 2.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TabPaneIcons(window, state, size = 22.dp, outline = iconOutline)
            Spacer(Modifier.width(8.dp))
            SingleLineLabel(
                title.text,
                color = Colors.ink,
                fontSize = TextStyles.label,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                keepPathEnd = title.fromDirectory,
                modifier = Modifier.weight(1f),
            )
            if (busy) {
                Spacer(Modifier.width(4.dp))
                Dot(statusTint(activity), 6.dp)
            }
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
