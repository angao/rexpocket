package me.leaver.rexpocket.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import me.leaver.rexpocket.R
import me.leaver.rexpocket.core.BlockInfo
import me.leaver.rexpocket.core.PanePlacement
import me.leaver.rexpocket.core.Phase
import me.leaver.rexpocket.core.PocketState
import me.leaver.rexpocket.core.ProgramMark
import me.leaver.rexpocket.core.ProgramRecord
import me.leaver.rexpocket.core.SessionView
import me.leaver.rexpocket.core.UploadPhase
import me.leaver.rexpocket.core.WindowInfo
import me.leaver.rexpocket.core.programMark
import me.leaver.rexpocket.data.QuickCommand
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

/**
 * The line under the header. A connection that is down stays there with a way to retry; an action
 * that failed shows for a few seconds and goes, or goes when tapped, so it never outlives its cause.
 */
@Composable
internal fun TermBanner(state: PocketState, onRetry: () -> Unit, onDismiss: (Long) -> Unit) {
    val problem = rememberSettledProblem(state.phase, state.problem.takeIf { state.phase != Phase.Live })
    val notice = state.notice
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(notice?.id) {
        if (notice != null) {
            delay(NOTICE_MS.milliseconds)
            currentOnDismiss(notice.id)
        }
    }
    val (text, action) = when {
        problem != null -> problemText(problem, state.endpointLabel) to onRetry
        notice != null -> problemText(notice.problem, state.endpointLabel) to { onDismiss(notice.id) }
        else -> return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .heightIn(min = 48.dp)
            .liquidGlass(shape = RoundedCornerShape(Radius.chip))
            .clickable(role = Role.Button, onClick = action)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = Colors.danger, fontSize = TextStyles.label, modifier = Modifier.weight(1f))
        Text(
            stringResource(if (problem != null) R.string.action_retry_now else R.string.action_dismiss),
            color = if (problem != null) Colors.accent else Colors.muted,
            fontSize = TextStyles.label,
        )
    }
}

/**
 * The floating top bar of the reference: a round back button, the pane's tile, the tab with the
 * directory it is in, the session under it, and the menu. No bar behind it; the paper is the
 * background. The title block opens the tabs and panes of the session.
 */
@Composable
internal fun SessionTopBar(
    state: PocketState,
    onBack: () -> Unit,
    sidebarCollapsed: Boolean,
    /** Non-null in two-pane mode: shows the sidebar expand button while collapsed, nothing while expanded. */
    onToggleSidebar: (() -> Unit)?,
    onNavigate: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = state.view
    val tab = view?.activeWindow()
    val status = view?.focusedBlock()?.let { state.blockStatus[it.id] }
    val tabTitle = if (view != null && tab != null) resolveTabTitle(view, tab, state) { "" } else null
    Row(
        modifier.fillMaxWidth().height(64.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onToggleSidebar == null) {
            RoundButton(
                R.drawable.ic_back,
                stringResource(R.string.action_back),
                onBack,
                floating = true,
                size = 50.dp,
                iconSize = 22.dp,
            )
        } else {
            val buttonSpring = spring<IntSize>(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            )
            val leadGap = animateDpAsState(
                targetValue = if (sidebarCollapsed) 0.dp else 4.dp,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "sidebarLeadGap",
            )
            AnimatedVisibility(
                visible = sidebarCollapsed,
                enter = expandHorizontally(animationSpec = buttonSpring, expandFrom = Alignment.Start) +
                    fadeIn(tween(180, delayMillis = 50)),
                exit = shrinkHorizontally(animationSpec = buttonSpring, shrinkTowards = Alignment.Start) +
                    fadeOut(tween(120)),
            ) {
                SidebarToggleButton(
                    collapsed = true,
                    onClick = onToggleSidebar,
                )
            }
            Box(Modifier.layout { _, _ -> layout(leadGap.value.roundToPx(), 0) {} })
        }
        val titleInteraction = remember { MutableInteractionSource() }
        Row(
            Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .height(50.dp)
                .liquidGlass(
                    shape = CapsuleShape,
                    touch = if (view != null) GlassTouch.Lift else GlassTouch.None,
                )
                .clickable(
                    interactionSource = titleInteraction,
                    indication = LocalIndication.current,
                    enabled = view != null,
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.menu_navigate),
                    onClick = onNavigate,
                )
                .padding(start = 10.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TabPaneIcons(tab, state, size = 28.dp, outline = Colors.glassFillSolid)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                // Keep the session row in place while the pane's title is loading.
                if (tabTitle != null) {
                    TabTitleLabel(
                        title = tabTitle,
                        color = Colors.ink,
                        fontWeight = FontWeight.SemiBold,
                    )
                } else {
                    SingleLineLabel(
                        if (view == null) state.endpointLabel.ifBlank { stringResource(R.string.app_name) } else "",
                        color = Colors.ink,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val displayPhase = rememberSettledPhase(state.phase)
                    val dotColor = when {
                        status != null && status.state != "idle" -> statusTint(status)
                        displayPhase != Phase.Live -> phaseTint(displayPhase)
                        else -> null
                    }
                    if (dotColor != null) {
                        Dot(dotColor, 6.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        view?.label ?: phaseText(displayPhase, state.endpointLabel),
                        color = Colors.muted,
                        fontSize = TextStyles.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Glyph(R.drawable.ic_expand, Colors.muted, size = 18.dp)
                }
            }
        }
        RoundButton(
            R.drawable.ic_more,
            stringResource(R.string.action_more),
            onMore,
            floating = true,
            size = 50.dp,
            iconSize = 22.dp,
        )
    }
}

/**
 * The pane another client holds, said over the terminal the way desktop Rex says it: the grid is
 * that client's, so this phone draws it scaled, and one tap takes it back at this phone's size.
 * There is no chip while this phone holds the pane - owning it is the ordinary case, and the
 * command palette still has Release for handing it back on purpose.
 *
 * A take in flight leaves [visible] false for a moment; the wait keeps a claim from flashing it.
 */
@Composable
internal fun OtherHolderNotice(visible: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (visible) {
            // Only an ownership that stays elsewhere is worth saying: the first claim is not.
            delay(700.milliseconds)
            shown = true
        } else {
            shown = false
        }
    }
    val action = stringResource(R.string.action_take_over)
    AnimatedVisibility(
        visible = visible && shown,
        enter = fadeIn(tween(200, easing = SheetEaseOut)) + scaleIn(
            initialScale = 0.95f,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
        ),
        exit = fadeOut(tween(160, easing = SheetEaseOut)) + scaleOut(
            targetScale = 0.96f,
            animationSpec = tween(160, easing = SheetEaseOut),
        ),
        modifier = modifier.padding(top = 10.dp),
    ) {
        val noticeInteraction = remember { MutableInteractionSource() }
        Row(
            Modifier
                .liquidGlass(RoundedCornerShape(Radius.card), touch = GlassTouch.Lift)
                .clickable(
                    interactionSource = noticeInteraction,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClickLabel = action,
                    onClick = onClick,
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(R.drawable.ic_host, Colors.accent, size = 18.dp)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    stringResource(R.string.holder_other_title),
                    color = Colors.ink,
                    fontSize = TextStyles.label,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Text(
                    stringResource(R.string.holder_other_action),
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Where the shown pane sits in its tab, for the moment after a switch: the tab's split layout drawn
 * small and to scale in the corner, the pane on screen filled.
 */
@Composable
internal fun PaneLayoutHint(
    placements: List<PanePlacement>,
    shown: String?,
    visible: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible && placements.size > 1,
        enter = fadeIn(tween(200, easing = SheetEaseOut)) + scaleIn(
            initialScale = 0.94f,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
        ),
        exit = fadeOut(tween(220, easing = SheetEaseOut)) + scaleOut(
            targetScale = 0.95f,
            animationSpec = tween(220, easing = SheetEaseOut),
        ),
        modifier = modifier,
    ) {
        val w = 72.dp
        val h = 48.dp
        Box(
            Modifier.padding(12.dp)
                .liquidGlass(RoundedCornerShape(Radius.card))
                .padding(8.dp)
                .size(width = w, height = h),
        ) {
            placements.forEach { pane ->
                val active = pane.blockId == shown
                Box(
                    Modifier
                        .offset(x = w * pane.x + 1.dp, y = h * pane.y + 1.dp)
                        .size(
                            width = (w * pane.width - 2.dp).coerceAtLeast(4.dp),
                            height = (h * pane.height - 2.dp).coerceAtLeast(4.dp),
                        )
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (active) Colors.accent else Colors.line)
                        .clickable(role = Role.Button) { onSelect(pane.blockId) },
                )
            }
        }
    }
}

/**
 * The panes of the shown tab in one floating pill under the pane: tapping switches panes, and a
 * long press opens rename/close actions.
 */
@Composable
private fun PaneBar(
    tab: WindowInfo,
    status: Map<String, ProgramRecord>,
    programs: Map<String, String>,
    onSelect: (BlockInfo) -> Unit,
    /** A long press asks what to do with the pane: rename it, or close it. */
    onActions: (BlockInfo) -> Unit,
    onSplit: (() -> Unit)?,
    onKeyboard: (() -> Unit)?,
    zoomedPane: Boolean = false,
    onToggleZoom: (() -> Unit)? = null,
) {
    val blocks = tab.blocks
    val focused = tab.focusedBlock()
    val scroll = rememberScrollState()
    val selected = stringResource(R.string.state_selected)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.weight(1f, fill = false).liquidGlass(CapsuleShape, touch = GlassTouch.Ripple)
                .horizontalScroll(scroll)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            blocks.forEach { block ->
                val interactions = remember(block.id) { MutableInteractionSource() }
                val on = block.id == focused?.id
                val record = status[block.id]
                val busy = record?.isActive == true
                Box(
                    Modifier.height(44.dp)
                        .combinedClickable(
                            interactionSource = interactions,
                            indication = null,
                            role = Role.Tab,
                            onLongClickLabel = stringResource(R.string.action_more),
                            onLongClick = { onActions(block) },
                        ) { if (!on) onSelect(block) }
                        .semantics { if (on) stateDescription = selected }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        Modifier
                            .glassPressScale(interactions, pressedScale = 0.94f)
                            .fillMaxHeight()
                            .clip(CapsuleShape)
                            .then(if (on) Modifier.background(Colors.keyOn) else Modifier)
                            .indication(interactions, LocalIndication.current)
                            .padding(horizontal = if (on) 10.dp else 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ProgramTile(programs[block.id], size = 24.dp, reportedApp = record?.app)
                        if (on) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                paneTitle(block, programs[block.id]),
                                color = Colors.accent,
                                fontSize = TextStyles.label,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 96.dp),
                            )
                        }
                        if (busy) {
                            Spacer(Modifier.width(4.dp))
                            Dot(statusTint(record), 6.dp)
                        }
                    }
                }
            }
        }
        if (onToggleZoom != null) {
            FloatingDockButton(
                icon = if (zoomedPane) R.drawable.ic_split_right else R.drawable.ic_unfold_more,
                spoken = stringResource(
                    if (zoomedPane) R.string.menu_show_split_panes else R.string.menu_focus_pane,
                ),
                onClick = onToggleZoom,
            )
        }
        if (onSplit != null) FloatingDockButton(R.drawable.ic_add, stringResource(R.string.menu_split_right), onSplit)
        if (onKeyboard != null) {
            FloatingDockButton(
                R.drawable.ic_keyboard,
                stringResource(R.string.key_keyboard),
                onKeyboard,
            )
        }
    }
}

@Composable
private fun FloatingDockButton(icon: Int, spoken: String, onClick: () -> Unit) {
    RoundButton(
        icon,
        spoken,
        onClick,
        floating = true,
        size = 44.dp,
        iconSize = 20.dp,
    )
}

/**
 * One file's way to the desktop: what it is doing, how far it has got, and the one control that
 * makes sense there - stop it while it runs, retry a failure that inserted nothing, dismiss the
 * rest. An unconfirmed finish says so and offers no retry, because Rex may already have the file.
 */
@Composable
private fun UploadPill(status: UploadStatus, onCancel: () -> Unit, onDismiss: () -> Unit, onRetry: () -> Unit) {
    val done = status.phase == UploadPhase.Done
    val failed =
        status.phase == UploadPhase.Failed || status.phase == UploadPhase.Uncertain ||
            status.phase == UploadPhase.Unsupported
    val canceled = status.phase == UploadPhase.Canceled
    val tint = when {
        done -> Colors.ok
        failed -> Colors.danger
        else -> Colors.ink
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp)
            .liquidGlass(RoundedCornerShape(Radius.card)).padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                uploadText(status),
                color = tint,
                fontSize = TextStyles.subhead,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (status.phase == UploadPhase.Failed) {
                Text(
                    status.error.orEmpty(),
                    color = Colors.muted,
                    fontSize = TextStyles.label,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (status.phase == UploadPhase.Failed && status.retryable) {
            GlassTextButton(onClick = onRetry) {
                Text(stringResource(R.string.action_retry), color = Colors.accent, fontSize = TextStyles.label)
            }
        }
        when {
            failed || canceled -> GlassTextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_dismiss), color = Colors.muted, fontSize = TextStyles.label)
            }

            !done -> GlassTextButton(onClick = onCancel) {
                Text(stringResource(R.string.action_cancel), color = Colors.muted, fontSize = TextStyles.label)
            }
        }
    }
}

@Composable
private fun uploadText(status: UploadStatus): String = when (status.phase) {
    UploadPhase.Preparing -> stringResource(R.string.upload_preparing, status.name)
    UploadPhase.Sending -> stringResource(R.string.upload_sending, status.name, (status.progress * 100).roundToInt())
    UploadPhase.Finishing -> stringResource(R.string.upload_finishing, status.name)
    UploadPhase.Done -> stringResource(R.string.upload_done, status.name)
    UploadPhase.Unsupported -> stringResource(R.string.upload_need_update)
    UploadPhase.Uncertain -> stringResource(R.string.upload_uncertain)
    UploadPhase.Failed -> stringResource(R.string.upload_failed, status.name)
    UploadPhase.Canceled -> stringResource(R.string.upload_canceled)
}

@Composable
private fun UploadPillHost(
    upload: StateFlow<UploadStatus?>,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    val status by upload.collectAsStateWithLifecycle()
    status?.let {
        ReachableWidth {
            UploadPill(
                status = it,
                onCancel = onCancel,
                onDismiss = onDismiss,
                onRetry = onRetry,
            )
        }
    }
}

/**
 * Floating bottom dock isolated from [TermScreen] composition so IME inset progress only drives
 * local GPU crossfades and split-pane keybar reveal without recomposing the terminal pane.
 */
@Composable
internal fun TerminalBottomDock(
    composeOpen: Boolean,
    composeTarget: String,
    composeDraft: TextFieldState,
    composeFocusRequester: FocusRequester,
    onComposeSend: () -> Unit,
    quickCommands: List<QuickCommand>,
    onQuickCommand: (QuickCommand) -> Unit,
    tab: WindowInfo?,
    phase: Phase,
    blockStatus: Map<String, ProgramRecord>,
    programs: Map<String, String>,
    dock: Boolean,
    keyBarWithKeyboard: Boolean,
    upload: StateFlow<UploadStatus?>,
    onAttach: () -> Unit,
    onCancelUpload: () -> Unit,
    onDismissUpload: () -> Unit,
    onRetryUpload: () -> Unit,
    onSelectPane: (BlockInfo) -> Unit,
    onPaneActions: (BlockInfo) -> Unit,
    onSplit: () -> Unit,
    onKeyboard: () -> Unit,
    onDockHeightChanged: (Int) -> Unit,
    onDockVisualHeightProvider: ((Density.() -> Float)?) -> Unit,
    keyBarContent: @Composable (imeUp: Boolean, onAttach: (() -> Unit)?) -> Unit,
    zoomedPane: Boolean = false,
    onToggleZoom: (() -> Unit)? = null,
) {
    val uploadRunning by upload.collectSelectedAsState { it?.running == true }
    val attachAction: (() -> Unit)? = if (uploadRunning) null else onAttach
    val density = LocalDensity.current
    val view = LocalView.current
    val imeInsets = WindowInsets.ime
    val imeSourceInsets = WindowInsets.imeAnimationSource
    val imeTargetInsets = WindowInsets.imeAnimationTarget
    val navigationBars = WindowInsets.navigationBars
    val imeVisible = WindowInsets.isImeVisible

    // Floating keyboards report isImeVisible=true with zero bottom insets and no animation travel.
    // Checking the live rootWindowInsets avoids a 1-frame flash at animation onEnd when imeSource
    // resets to 0 before composition re-reads WindowInsets.isImeVisible=false.
    fun isFloatingIme(d: Density): Boolean {
        if (!imeVisible) return false
        val nav = navigationBars.getBottom(d)
        return imeInsets.getBottom(d) <= nav &&
            imeSourceInsets.getBottom(d) <= nav &&
            imeTargetInsets.getBottom(d) <= nav &&
            view.isImeVisibleCompat()
    }

    fun currentImeProgress(d: Density): Float = imeTravelProgress(
        imePx = imeInsets.getBottom(d),
        imeSourcePx = imeSourceInsets.getBottom(d),
        imeTargetPx = imeTargetInsets.getBottom(d),
        navBarPx = navigationBars.getBottom(d),
        imeVisible = isFloatingIme(d),
    )

    val panesCount = tab?.blocks?.size ?: 0
    val keyBarPinned = dock && (composeOpen || keyBarWithKeyboard)
    val splitCollapsibleKeyBar = !composeOpen && panesCount > 1 && !keyBarPinned && dock
    val imeUpForIcon by remember(
        density,
        view,
        imeInsets,
        imeSourceInsets,
        imeTargetInsets,
        navigationBars,
        imeVisible,
    ) {
        derivedStateOf {
            imeTargetInsets.getBottom(density) > navigationBars.getBottom(density) || isFloatingIme(density)
        }
    }
    var topSectionHeightPx by remember { mutableIntStateOf(0) }
    var keyBarHeightPx by remember { mutableIntStateOf(0) }
    val paneRestBottomPadPx = with(density) { 10.dp.roundToPx() }

    if (splitCollapsibleKeyBar) {
        val visibleDockPx = if (imeUpForIcon) {
            topSectionHeightPx + keyBarHeightPx
        } else {
            topSectionHeightPx + paneRestBottomPadPx
        }
        SideEffect {
            if (topSectionHeightPx > 0) onDockHeightChanged(visibleDockPx)
            onDockVisualHeightProvider {
                val extra = (keyBarHeightPx - paneRestBottomPadPx).coerceAtLeast(0)
                (topSectionHeightPx + paneRestBottomPadPx).toFloat() + extra * currentImeProgress(this)
            }
        }
    } else {
        SideEffect {
            onDockVisualHeightProvider(null)
        }
    }

    Column(
        Modifier.then(
            if (splitCollapsibleKeyBar) {
                Modifier
            } else {
                Modifier.onSizeChanged { onDockHeightChanged(it.height) }
            },
        ),
    ) {
        val topGroupModifier = if (splitCollapsibleKeyBar) {
            Modifier
                .onSizeChanged { topSectionHeightPx = it.height }
                .graphicsLayer {
                    val p = currentImeProgress(this)
                    translationY = (keyBarHeightPx - paneRestBottomPadPx).coerceAtLeast(0) * (1f - p)
                }
        } else {
            Modifier
        }
        Column(topGroupModifier) {
            if (composeOpen) {
                ReachableWidth {
                    ComposeInputBar(
                        targetName = composeTarget,
                        draft = composeDraft,
                        onAttach = attachAction,
                        onSend = onComposeSend,
                        focusRequester = composeFocusRequester,
                        quickCommands = quickCommands,
                        onQuickCommand = onQuickCommand,
                    )
                }
            } else if (tab != null && panesCount > 1) {
                val paneBarModifier = if (keyBarPinned || splitCollapsibleKeyBar) {
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp)
                } else {
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 10.dp)
                }
                Box(paneBarModifier, contentAlignment = Alignment.Center) {
                    PaneBar(
                        tab = tab,
                        status = blockStatus,
                        programs = programs,
                        onSelect = onSelectPane,
                        onActions = onPaneActions,
                        onSplit = if (phase == Phase.Live) onSplit else null,
                        onKeyboard = if (dock && !keyBarPinned && !imeUpForIcon) onKeyboard else null,
                        zoomedPane = zoomedPane,
                        onToggleZoom = onToggleZoom,
                    )
                }
            }
            UploadPillHost(
                upload = upload,
                onCancel = onCancelUpload,
                onDismiss = onDismissUpload,
                onRetry = onRetryUpload,
            )
        }
        if (!composeOpen && panesCount <= 1) {
            // Single-pane resting controls and KeyBar share one 64 dp slot so toggling the keyboard
            // never collapses to 0 dp or stacks both to 128 dp. Both stay mounted so IME open/close
            // runs purely on the GPU with zero mid-animation inflation or relayout.
            val restingButtons: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (phase == Phase.Live) {
                        FloatingDockButton(
                            R.drawable.ic_add,
                            stringResource(R.string.menu_split_right),
                            onSplit,
                        )
                    }
                    if (dock) {
                        FloatingDockButton(
                            R.drawable.ic_keyboard,
                            stringResource(R.string.key_keyboard),
                            onKeyboard,
                        )
                    }
                }
            }
            when {
                keyBarPinned -> keyBarContent(imeUpForIcon, attachAction)

                !dock -> if (phase == Phase.Live) restingButtons()

                else -> Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier
                            .semantics { if (imeUpForIcon) hideFromAccessibility() }
                            .graphicsLayer {
                                val a = restingControlsAlpha(currentImeProgress(this))
                                alpha = a
                                val s = 0.92f + 0.08f * a
                                scaleX = s
                                scaleY = s
                                translationY = if (a <= 0.001f) OFF_SCREEN_PX else 0f
                            },
                    ) { restingButtons() }
                    Box(
                        Modifier
                            .semantics { if (!imeUpForIcon) hideFromAccessibility() }
                            .graphicsLayer {
                                val a = keyBarFadeAlpha(currentImeProgress(this))
                                alpha = a
                                val s = 0.96f + 0.04f * a
                                scaleX = s
                                scaleY = s
                                translationY = if (a <= 0.001f) OFF_SCREEN_PX else 0f
                            },
                    ) { keyBarContent(imeUpForIcon, attachAction) }
                }
            }
        } else if (keyBarPinned) {
            keyBarContent(imeUpForIcon, attachAction)
        } else if (splitCollapsibleKeyBar) {
            Box(
                Modifier
                    .semantics { if (!imeUpForIcon) hideFromAccessibility() }
                    .onSizeChanged { keyBarHeightPx = it.height }
                    .graphicsLayer {
                        val p = currentImeProgress(this)
                        val a = keyBarFadeAlpha(p)
                        alpha = a
                        translationY = if (a <= 0.001f) OFF_SCREEN_PX else keyBarHeightPx * (1f - p)
                    },
            ) {
                keyBarContent(imeUpForIcon, attachAction)
            }
        }
    }
}

private const val OFF_SCREEN_PX = 100_000f

/**
 * A tab's name, as the desktop's sidebar writes it. A tab someone named keeps its name; one left at
 * Rex's generated "Window" label takes its focused pane's custom label, program title (such as
 * `π - rexpocket`), or non-shell program name, falling back to the working directory for plain
 * shells.
 */
@Composable
internal fun tabTitle(view: SessionView, window: WindowInfo, state: PocketState): TabTitle {
    val resources = LocalResources.current
    return resolveTabTitle(view, window, state) { index -> resources.getString(R.string.tab_number, index) }
}

/** Default title shown when a tab's custom label is cleared (ignoring [WindowInfo.label]). */
@Composable
internal fun defaultTabTitle(view: SessionView, window: WindowInfo, state: PocketState): TabTitle {
    val resources = LocalResources.current
    return resolveTabTitle(
        view = view,
        window = window,
        state = state,
        ignoreWindowLabel = true,
    ) { index -> resources.getString(R.string.tab_number, index) }
}

internal fun resolveTabTitle(
    view: SessionView,
    window: WindowInfo,
    state: PocketState,
    ignoreWindowLabel: Boolean = false,
    numberFallback: (Int) -> String,
): TabTitle {
    namedTabTitle(window, state, ignoreWindowLabel)?.let { return TabTitle(it) }
    val program = tabProgram(window, state)?.takeIf { it.isNotBlank() }
    val path = window.focusedBlock()?.id?.let { state.directories[it]?.displayPath }
    if (program != null && path != null) return TabTitle(text = program, detail = path, fromDirectory = true)
    if (path != null) return TabTitle(text = path, fromDirectory = true)
    if (program != null) return TabTitle(text = program)
    return TabTitle(numberFallback(view.windows.indexOf(window) + 1))
}

internal data class TabTitle(val text: String, val detail: String? = null, val fromDirectory: Boolean = false) {
    /** Full single-string representation for placeholders, search, and rename prompts. */
    val fullText: String get() = if (detail != null) "$text $detail" else text
}

/** Custom tab label for editing, or blank when still at Rex's generated default (`Window <hex>`). */
internal fun customTabLabel(label: String): String = if (GENERATED_WINDOW_LABEL.matches(label)) "" else label

/** Custom pane label for editing, or blank when still at Rex's default (`shell`). */
internal fun customPaneLabel(label: String): String = if (label == "shell") "" else label

/** A custom tab/pane label, program title, or non-shell program name that identifies the tab on its own. */
private fun namedTabTitle(window: WindowInfo, state: PocketState, ignoreWindowLabel: Boolean = false): String? {
    if (!ignoreWindowLabel && !GENERATED_WINDOW_LABEL.matches(window.label)) return window.label
    val focused = window.focusedBlock() ?: return null
    focused.label.takeIf { it.isNotBlank() && it != "shell" }?.let { return it }
    return state.titles[focused.id] ?: state.programs[focused.id]?.takeUnless { programMark(it) == ProgramMark.Shell }
}

/** What a tab's tile shows: the program in its focused pane. */
internal fun tabProgram(window: WindowInfo, state: PocketState): String? =
    window.focusedBlock()?.id?.let { state.programs[it] }

/** Default pane title when left at `"shell"` (foreground program, plus directory for shells). */
internal fun defaultPaneTitle(program: String? = null, directory: String? = null, fallback: String = "shell"): String {
    val app = program?.takeIf { it.isNotBlank() }
    val dir = directory?.takeIf { it.isNotBlank() }
    return when {
        app != null && dir != null && programMark(app) == ProgramMark.Shell -> "$app $dir"
        app != null -> app
        dir != null -> dir
        else -> fallback
    }
}

/** A pane left at the default "shell" label shows its foreground program (plus directory for shells). */
internal fun paneTitle(block: BlockInfo, program: String? = null, directory: String? = null): String {
    if (block.label != "shell") return block.label
    return defaultPaneTitle(program, directory, fallback = block.label)
}

/** What the program in the pane is doing, in the app's words; null when Rex has not said. */
@Composable
internal fun statusWord(status: ProgramRecord): String? = statusWordRes(status)?.let { stringResource(it) }

/** [statusWord] as a resource, for the alerts, which are written outside a screen. */
internal fun statusWordRes(status: ProgramRecord): Int? = when (status.state) {
    "working" -> R.string.state_running

    "blocked" -> when (status.kind) {
        "permission" -> R.string.state_waiting_approval
        "question" -> R.string.state_waiting_answer
        "auth" -> R.string.state_waiting_login
        else -> R.string.state_waiting_you
    }

    "done" -> R.string.state_done

    "error" -> R.string.state_failed

    "idle" -> R.string.state_idle

    else -> null
}

/** Running is green, waiting on a person is amber, failure is red, the rest is quiet grey. */
@Composable
@ReadOnlyComposable
internal fun statusTint(status: ProgramRecord): Color = when {
    status.state == "working" -> Colors.ok
    status.state == "blocked" -> Colors.amber
    status.state == "error" -> Colors.danger
    else -> Colors.muted
}

/** The connection's own state, for when no program has reported one. */
@Composable
@ReadOnlyComposable
internal fun phaseTint(phase: Phase): Color = when (phase) {
    Phase.Live -> Colors.ok
    Phase.Failed -> Colors.danger
    Phase.Connecting, Phase.Reconnecting -> Colors.amber
    else -> Colors.muted
}

/** Renders [TabTitle] on one line, styling a trailing shell working directory in muted ink. */
@Composable
internal fun TabTitleLabel(
    title: TabTitle,
    color: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextStyles.body,
    fontWeight: FontWeight? = null,
) {
    if (title.detail == null) {
        SingleLineLabel(
            label = title.text,
            color = color,
            modifier = modifier,
            fontSize = fontSize,
            fontWeight = fontWeight,
            keepPathEnd = title.fromDirectory,
        )
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title.text,
                color = color,
                fontSize = fontSize,
                fontWeight = fontWeight,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(6.dp))
            SingleLineLabel(
                label = title.detail,
                color = Colors.muted,
                fontSize = fontSize,
                fontWeight = FontWeight.Normal,
                keepPathEnd = title.fromDirectory,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

/** Single-line label that middle-ellipsizes paths so their last directory stays visible. */
@Composable
internal fun SingleLineLabel(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextStyles.body,
    fontWeight: FontWeight? = null,
    keepPathEnd: Boolean = false,
) {
    Text(
        text = label,
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        maxLines = 1,
        overflow = if (keepPathEnd && label.trimEnd('/').lastIndexOf('/') > 0) {
            TextOverflow.MiddleEllipsis
        } else {
            TextOverflow.Ellipsis
        },
    )
}

/** How long a failed action stays on the terminal screen. */
private const val NOTICE_MS = 4_000L

private val GENERATED_WINDOW_LABEL = Regex("Window [0-9a-f]{6,}")
