# RexPocket design system

Every colour, font size and corner radius on screen comes from
`app/src/main/java/me/leaver/rexpocket/ui/Theme.kt`.
A screen that needs a value the tokens do not have is a broken screen, not a special case.

Layout follows the platform: an 8 dp grid (4 dp for the gaps inside a component), a 16 dp page
margin, 48 dp touch targets for everything that can be tapped however small its plate is drawn,
56 dp one-line list rows and 64 dp two-line rows. Spacing inside a component is still written
where it is used.

## Material

One anchor hue (emerald green) on custom non-Material Apple iOS 26 Liquid Glass in both appearances, powered by Kyant0's `backdrop` engine (`io.github.kyant0:backdrop`, always enabled with no toggle): pale mist-sage light glass (`#E8EEEC` / `#F7FBFA`) and deep midnight-obsidian dark glass (`#080B12` / `#1B1E25`).

### Liquid Glass rules & stratification

Every surface belongs to one of three distinct optical layers — **never stack glass-on-glass** (e.g. a `liquidGlass` button inside an already-frosted dialog or modal sheet):

1. **Floating chrome (`Modifier.liquidGlass`)** — top bar, round icon buttons, pane switcher bar, bottom dock, keyboard toolbar capsules, and host switcher pills:
    - Real-time Kyant0 `drawBackdrop` with `vibrancy()`, optical Gaussian `blur(4.5.dp)`, and edge-band curved `lens(14.dp, 26.dp, depthEffect = true)` so refraction & subtle chromatic dispersion stay crisp along the rim while center text stays razor-sharp in both appearances.
    - **Full-capsule curvature**: horizontal floating bars (terminal top bar title, tab-grid top bar title, `PaneBar`, `KeyBar`, host switcher) always use `RoundedCornerShape(50)` so left/right ends match flanking circular `RoundButton`s (including the collapsed tablet `SidebarToggleButton`).
    - **Key-lit Fresnel rim & caustic glass depth (no chalky borders or dark embossed bands)**: chrome and cards use `LiquidRimStyle`, one key light from above-left (`(-0.5, -0.866)`, `falloff = 2`) with a thin specular top rim and faint bounce on the far edge, paired with `glassVolume` (a faint inner glow facing the key light and a soft caustic exit crescent on the far inner edge, zero dark shading bands) so surfaces read as transparent floating lenses rather than opaque plates. Kyant0's symmetric `HighlightStyle.Default` lights a capsule's long edges evenly and reads as an outline, so it is not used.
        - _Light_: crystal-clear translucent tint (`0x59FFFFFF`, 35%) + `LiquidRimStyle(Color.White, BlendMode.SrcOver, bounce = 0.5f)` (`width = 0.6.dp`, `alpha = 0.72f`) + **no `InnerShadow`** + whisper-thin `0.5.dp` contact meniscus (`0x100E1A16`) + wide neutral `Color.Black` `Shadow` (`radius = 16.dp`, `offsetY = 4.dp`, `alpha = 0.11f`). Never pass a pre-alpha shadow token into Kyant0 `Shadow` (which double-multiplies alpha into invisibility on light terminal paper). Popups without a live `LocalGlassBackdrop` automatically elevate to `Colors.glassFillSolid`.
        - _Dark_: cool dark-slate glass tint (`0x73282D35`, 45%) + additive `LiquidRimStyle(Color.White.copy(0.36f), BlendMode.Plus, bounce = 0.22f)` (`alpha = 0.68f`) + **no `InnerShadow`** + whisper-thin `0.5.dp` obsidian meniscus (`0x0DFFFFFF`) + deep velvety `Color.Black` `Shadow` (`radius = 18.dp`, `offsetY = 5.dp`, `alpha = 0.48f`). Floating chrome over `TerminalBackdrop` scopes its palette to the terminal paper's luminance (`RexSurfaceAppearance`) so cross-polarity combinations (e.g. Light app + Dracula terminal) stay crisp without altering sidebars or modal sheets.
    - **Touch response (`GlassTouch`)**: `liquidGlass(touch = …)` observes touches without consuming them. `Ripple` (groups of keys: dock capsules, arrow pad, `PaneBar`, home search/filter pill) sends one refractive AGSL wave through the backdrop from the touch point (`12.dp` band, `4.dp` amplitude, 560 ms). `Lift` (single actions: floating `RoundButton`, terminal title bar, host switcher, holder notice) adds the iOS 26 press physics instead of a shrink: the glass swells by up to `8.dp`, leans after the finger (rubber-band `tanh`), stretches along the drag, refracts deeper (`lens` +25% height / +50% amount) and brightens its rim and caustic glow, then springs back with a wobble (`dampingRatio = 0.45f, stiffness = 300f`).
    - **Native terminal bridge**: over live `TerminalView`, `TerminalBackdrop` replays `TerminalView`'s hardware-cached `RenderNode` directly into `drawBackdrop` without wrapping `AndroidView` in an offscreen Compose `GraphicsLayer`, keeping 120 Hz terminal output, native cursor styles, and 530 ms cursor blinking untouched.

2. **Grouped & preview cards (`Modifier.glassCard`)** — Home cards, `SessionGridSheet` tab previews & `+ New tab`, Settings/ActionSheet `Group` cards, search capsules, and terminal/font preview cards:
    - Outside modal sheets and dialogs, `glassCard` renders a translucent frosted card (`Colors.cardGlass`) with `outerGlassShadow` and a `0.5.dp` directional hairline rim (`glassSheetRimBrush`). Full-screen scrollable canvases keep one seamless edge-to-edge uniform `Colors.bg` surface (centered columns cap content padding rather than clipping a second canvas, avoiding vertical tablet seams). Inside `RexModalSheet` and `ConfirmDialog` (where `32.dp` cross-window blur is already active behind the window), `glassCard` switches to a clean flat frosted card (`Colors.sheetCard`) with a whisper `0.5.dp` hairline and `0.5.dp` row dividers.
    - Terminal and font preview cards pass a translucent `surfaceColor` (`terminalPreviewTint`: `62%` dark / `78%` light, `90%` cross-polarity) into `glassCard` instead of painting opaque rectangles, and scope semantic status colors inside the preview thumbnail to the terminal paper's own luminance (`RexSurfaceAppearance`). Active tab cards use a `1.25.dp` diagonal translucent accent rim and soft glow rather than a flat `2.dp` solid border.

3. **Modal sheets & alert dialogs (`RexModalSheet`, `ConfirmDialog`)**:
    - Raw edge-to-edge Compose `Dialog` windows (`usePlatformDefaultWidth = false`, `decorFitsSystemWindows = false`, transparent system bars with contrast enforcement disabled) over `32.dp` cross-window `FLAG_BLUR_BEHIND` — clean unified frosted glass fill (no nested canvas blur inside sheets, no Material `ModalBottomSheet` offsets, no black landscape status-bar strips, and no skeuomorphic gloss gradients).
    - **Concentric corners**: outer radius equals inner inset plus inner element radius:
        - `ConfirmDialog` (`Radius.dialog = 38.dp`): `14.dp` button inset + `24.dp` radius of `48.dp` capsule buttons; left-aligned title and scrollable body inset an extra `8.dp` (`22.dp` total); `0.5.dp` directional optical rim (`glassSheetRimBrush`); spring entrance from `0.93 -> 1.0` (`dampingRatio = 0.80f`). Defaults to a single full-width confirm capsule (tap outside or Back to dismiss), with optional equal-width 50/50 dismiss + confirm capsules reserved for explicit confirmations (e.g. SSH host key, external pairing, unsaved-draft discard); lightweight anchored confirmations bloom in-window via `GlassPopover`.
        - `RexModalSheet` (`Radius.sheet = 38.dp`): wraps `14.dp`-inset `ActionSheet` content and `16.dp` `Radius.card` groups; `0.5.dp` directional optical rim (`glassSheetRimBrush`); `0.5.dp` hairline row dividers; smooth horizontal glide + fade (`AnimatedContent`) across sub-pages; form sheets (`HostDialog`, `TailscaleDialog`, `QuickCommandsEditor`, `CustomKeyEditor`, `SshKeyImportContent`, `RenameDialog`) use `SheetActionHeader` (`×` / title / `✓`), `rememberUnsavedDraftGuard`, and `SheetCapsuleButton` for destructive or standalone capsule actions.
    - **Controls inside sheets & dialogs are borderless soft tonal fills** (never glass-on-glass):
        - Dialog buttons (`DialogActionButton`): `>= 48.dp` flat, shadow-free, borderless neutral translucent capsules (`Colors.dialogAction`, zero outer drop shadow, rim, or artificial edge sheen) with `Modifier.glassPressScale(0.97f)` + `GlassPressIndication`. Action semantics are expressed via centered label color and weight: `SemiBold` `Colors.accent` for Confirm, `SemiBold` `Colors.danger` for Destructive, and `Medium` `Colors.ink` for Dismiss (all WCAG AA+ in both light and dark modes).
        - Sheet header Back/Close/Cancel buttons (`SheetGlassCircleButton`) render as uniform `48.dp` circular Liquid Glass orbs (`Modifier.glassOrb`, tinted by `Colors.glassOrb`) sharing the same key-lit `LiquidRimStyle`, `glassVolume` caustic glow, soft outer shadow, and `GlassTouch.Lift` physics without stacking a second backdrop blur. Font step chips, cursor segmented tracks, `GlassSegmentedControl`, `PaneBar` active segments, `ComposeInputBar` quick chips & buttons, `GlassSwitch`, and `GlassSlider` tracks remain borderless soft tonal fills. `Field` renders as a frosted `glassCard` capsule on sheets and switches to a recessed tonal well inside `ConfirmDialog`.
    - **Unified tactile glass physics**: buttons, capsules, `PrimaryButton`, `KeyBar` keys, `PaneBar` segments, dialog capsules, tab preview cards, and sheet chips share `Modifier.glassPressScale` (`0.93–0.98f` damped spring, `dampingRatio = 0.65f, stiffness = 480f`); floating single-action glass and sheet header orbs use `GlassTouch.Lift` instead. Every press lights through `GlassPressIndication`, drawn beneath the content: a pure luminous specular bloom under the finger (100 ms in, 240 ms out, additive in dark mode and soft neutral glass shimmer in light mode) and one soft light wave with quadratic fade-out over 560 ms (zero dark/black troughs). `GlassSlider` keeps its tactile thumb expansion on drag.

| Token            | Light          | Dark           | Job                                                                                   |
| ---------------- | -------------- | -------------- | ------------------------------------------------------------------------------------- |
| `bg`             | `#E8EEEC`      | `#080B12`      | clean uniform page base (no noisy patterns or radial washes)                          |
| `surface`        | `#F7FBFA`      | `#1B1E25`      | solid base tone for cards and rows                                                    |
| `cardGlass`      | 80 % `#FBFFFE` | 8 % `#FFFFFF`  | translucent card surface compositing to `#F7FCFA` (light) / `#1B1E25` (dark)          |
| `sheetCard`      | 84 % `#FBFFFE` | 8 % `#FFFFFF`  | clean frosted card surface inside already-frosted sheets (no backdrop blur stacking)  |
| `glassFill`      | 35 % `#FFFFFF` | 45 % `#282D35` | optical tint over real-time Liquid Glass controls                                     |
| `glassFillSolid` | 93 % `#F2F7F5` | 93 % `#22272F` | high-opacity frosted pill fallback when blur is off or without a live window backdrop |
| `glassOrb`       | 65 % `#F7FBFA` | 40 % `#282D35` | circular Liquid Glass header orbs inside modal sheets                                 |
| `glassPopover`   | 40 % `#F7FBFA` | 45 % `#232832` | in-window Liquid Glass popover menus over a live sheet backdrop                       |
| `glassSheet`     | 72 % `#EFF4F2` | 62 % `#141821` | floating sheets over 32 dp cross-window blur (`glassSheetOpaque` fallback)            |
| `glassAlert`     | 84 % `#F5FAF8` | 74 % `#1D222B` | compact alert dialogs over 32 dp cross-window blur (`glassSheetOpaque` fallback)      |
| `dialogWell`     | 5 % `#0E1A16`  | 9 % `#FFFFFF`  | recessed tonal input well inside `ConfirmDialog`                                      |
| `dialogAction`   | 8 % `#0E1A16`  | 9 % `#FFFFFF`  | shadow-free neutral tonal capsule fill for action buttons inside `ConfirmDialog`      |
| `terminal`       | `#FFFFFF`      | `#0C1016`      | the pane's own paper (`Auto` preset)                                                  |
| `key`            | 7 % `#0E1A16`  | 8 % `#FFFFFF`  | translucent key plate and borderless tonal control fill                               |
| `keyOn`          | 11 % `#1B704F` | 20 % `#137939` | an armed, latched, or selected glass plate                                            |
| `line`           | 8 % `#0E1A16`  | 8 % `#FFFFFF`  | `0.5.dp` hairline between rows                                                        |
| `edge`           | 9 % `#0E1A16`  | 9 % `#FFFFFF`  | rim fallback; floating controls use directional AGSL `Highlight`                      |
| `shadow`         | 12 % `#0E1A16` | 70 % `#000000` | soft depth shadow under floating glass controls and dialogs                           |
| `ink`            | `#1B2420`      | `#F2F5FA`      | titles, body, glyphs                                                                  |
| `muted`          | `#56615D`      | `#A0A5AE`      | labels, secondary detail                                                              |
| `accent`         | `#1B704F`      | `#34D986`      | links, icons, the live dot, a held pane                                               |
| `accentFill`     | `#1F7755`      | `#32D284`      | solid primary-action fill carrying `onAccent` ink at WCAG AA+ contrast                |
| `onAccent`       | `#FFFFFF`      | `#0E291B`      | text on `accentFill`                                                                  |
| `ok`             | `#107338`      | `#34D960`      | online, running, a direct path                                                        |
| `okFill`         | `#107338`      | `#137939`      | solid positive-action fill carrying `onOkFill` ink at WCAG AA+ contrast               |
| `onOkFill`       | `#FFFFFF`      | `#FFFFFF`      | text on `okFill`                                                                      |
| `amber`          | `#8C5800`      | `#FFD60A`      | waiting, a relay, a warning                                                           |
| `danger`         | `#C41429`      | `#FF756E`      | failure, removal, a Stop key                                                          |
| `dangerFill`     | `#C41429`      | `#D12438`      | solid destructive-action fill carrying `onDangerFill` ink at WCAG AA+ contrast        |
| `onDangerFill`   | `#FFFFFF`      | `#FFFFFF`      | text on `dangerFill`                                                                  |
| `badge`          | `#2B2D31`      | `#2B2D33`      | the terminal tile (`0.5.dp` hairline + subtle top sheen)                              |
| `badgeInk`       | `#34D960`      | `#34D960`      | the prompt on the tile                                                                |
| `tile`           | `#F7FBFA`      | `#F7FBFA`      | the plate behind a program's mark (`0.5.dp` hairline + subtle top sheen)              |
| `tileInk`        | `#1B2420`      | `#1B2420`      | a program's mark                                                                      |

Every ink and semantic token keeps WCAG AA+ contrast against `bg`, `surface`, and composited `cardGlass`/`glassFill` in both appearances (verified by `ThemeTest`).

`RexTheme` provides `GlassPressIndication` and `LocalContentColor` directly without wrapping the app in `MaterialTheme`.

## Type

Five sizes, five jobs, nothing else, on the platform's type steps: display 28 (an empty screen),
title 20 (a host, a sheet title), body 16 (a row's title), subhead 14 (a session's group label, a
key, a pane chip), label 13 (details; leading 18). Monospace is for paths, figures, a pane's number
and a chord key such as `C-c` - never for a label, a control or a heading.

## Icons

Every mark is a Material Symbols Rounded vector in `res/drawable` (`ic_*.xml`, Apache 2.0): one
grid, one weight, one corner, so a back arrow, a chevron and a keyboard read as one family. An icon
is 24 dp in a 48 dp target, 20 dp on a key. The only drawn mark is the terminal tile's prompt,
which has no symbol. Each icon control speaks its action; a toggle also speaks its state.

The launcher icon is a frameless obsidian Liquid Glass terminal mark: an adaptive icon of three
vector layers in `res/drawable` (a near-black atmospheric background with a subtle diagonal glass
sheen, a floating `>` prompt and glowing `_` cursor pill with no inner box, plus a one-tint
monochrome layer for themed icons). All foreground geometry stays inside the 66 dp safe circle so
circles and squircles never clip it. Release (`src/main/res`) uses neutral obsidian black (`#070708`) with a
restrained silver-graphite glint and a bright emerald cursor (`#5CFF8D`–`#B8FFCC`); Dev (`src/dev/res`) overrides
the same layers with deep carbon black (`#090705`), a warm amber glint and cursor (`#F59E0B`), plus
a centered smoked `DEV` capsule (mirrored in its monochrome layer) so side-by-side installs stay
unmistakable at a glance.

## The window

The layout follows the window, not the device: a phone, a tablet, a foldable and a window on a desk
take the same two classes from the platform, at 600 dp and 840 dp of width and 480 dp of height.
Nothing is locked to an orientation, and a window resized across either line is laid out again where
it lands.

- **One column.** The list, and the pane over it when one is open. Where the window is wider than
  680 dp the Home list is held to `680 dp` (`HOME_COLUMN_MAX`, `560 dp` for sheets) and centred, so a host's row and its tabs do not stretch across
  the window. An open pane keeps the whole width, its dock held to 720 dp in the middle - one
  hand's reach - rather than spread over the bottom edge.
- **Two panes.** At 840 dp of width and taller than a phone held sideways, the list stays beside the
  open pane - two fifths of the window, between 320 and 420 dp - so a session or a tab is switched
  without leaving the terminal it was showing. The tab on the right carries a `keyOn` plate and is
  announced as selected. With nothing open, the pane side says so and waits for a pick. The pane
  beside the list has no back arrow - the list is the way back - and Back closes the pane, leaving
  the list and its connection as they were. A phone on its side is wide enough by the width class
  but has no height for two panes, so it keeps the one column.
- A sheet and a dialog keep consistent max widths (`RexModalSheet` capped at `560 dp`, anchored confirmations `264–296 dp`, centered dialogs `280–332 dp`), so they align across phones and tablets.
- What the person was looking at outlives the window being laid out again: the search and its query,
  the folds of the list, and the activity filter are kept as saveable state.

## The home

There is no second screen between a host, its sessions and their tabs.

Two keylines carry the whole list: 16 dp in from the card's edge for marks (the host's monitor, a
session's name, a tab's tile) and 64 dp for every title. Trailing controls are 48 dp slots flush
with the right edge, so a host's menu, a session's plus and fold, and a tab's chevron share one
centre line.

- A host is a 64 dp section line: a 24 dp monitor, its name at title size with the connection's
  dot, and a line that says what it is doing and how many sessions it has. The line folds the
  section, or reconnects a manually disconnected host; the vertical `more` opens its menu.
- A session is a quiet group label under the host: its name in
  `muted` subhead, an emerald accent dot while something in it works, its tab count or _Cached_, then a
  `add_circle` that makes a tab and the fold, a chevron that turns from down to right. A session
  whose tabs are not loaded opens (and loads) instead of folding.
- Its tabs are one card of 64 dp rows: the 36 dp program tile of its focused pane - badged with a
  ringed accent dot while a pane in it works - the tab's name, its pane count and what a working pane
  is doing, and a chevron; hairlines from the title's keyline. Tapping a tab attaches the session
  and shows that tab.
- A tab someone named keeps its name. Generated labels use a program's title (`π - rexpocket`)
  or its name. Shell tabs show the working directory alongside the shell name when available.
  Long paths keep their last directory visible, and the list uses the tab's position when a
  title and directory are both unavailable.
- The page starts at the top with the list; there is no large title. Opening a tab keeps the
  connection when you come back, so the live tabs are still there.
- Bottom floating controls, 50 dp high on the page margin (lifted 28 dp above the navigation bar):
  a bottom-left settings circle, a bottom-right search+filter pill, and an active-only eye circle.
  The eye keeps only the sessions and tabs with activity right now - a pane whose program is working
  or waiting, from Rex's program status; while it is on, the eye is filled and sits on a `keyOn`
  plate. Search opens the 50 dp search bar at the top (aligned with the list's `sideInset`), and Back
  closes it first.
- All saved hosts are monitored by default; each keeps its own control connection and session state.
  A manually disconnected host shows cached sessions until reconnected. Selecting a terminal does not
  disconnect other hosts; only the displayed terminal has a data stream and may own its pane. The first run has one card: no hosts, the `rex server` line, and **Add host**.

## The session screen

Three floating layers, no bars:

The whole screen is the terminal's paper; nothing sits on a band of a second grey.

1. **The top bar.** 64 dp: a 50 dp floating Liquid Glass back button (or collapsed sidebar toggle on tablets), then one 50 dp full-capsule title block - the 32 dp program tile of the shown pane, the tab's title or working directory, and the session below it with its state dot and chevron - flanked by a matching 50 dp floating `more` button.
   The title block opens the session's tabs and panes (`SessionGridSheet`), with the session switcher at its bottom. Its menu is four cards of rows with icons and no caption over any of them - the pane's actions, the tab's, Settings, the session's - as Rex for iOS's is: a card already says what it groups, and a caption over four of them makes the sheet a screenful. A row whose action has a key on the bar is left out while the bar is there; a hardware keyboard takes the bar away, and then Command palette, Paste and Attach are in the menu.
2. **The pane.** Full width, 3 dp horizontal inset for its text. On a split the pane bar floats under it: one 44 dp capsule pill with a segment per pane carrying its 24 dp program tile and name (active segment on a `keyOn` plate in `accent`), paired with 44 dp floating split/keyboard buttons (`>= 48.dp` touch targets). Tap a segment or swipe the pane left and right.
3. **The dock.** Three floating Liquid Glass capsules above the IME and navigation bar: the left holds Command Palette and Compose Input (`ComposeInputBar`); the center scrolls through customizable terminal keys and symbols (`Esc`, `Tab`, `ctrl`, `C-c` — red while the program works or waits — `Return`, common symbols, paste, and file attach); the right keeps the arrow stick and keyboard toggle fixed. Modifiers arm for one key, lock on a quick second tap, and `ctrl` opens the control-chord grid on long press. While a file is uploading, a status pill appears above the dock with Cancel, Retry, or Dismiss.
4. **The keyboard.** It takes no room from the terminal. Opening it slides the pane up only as
   far as needed to keep its lowest row of content above the keyboard - never more than the
   keyboard's own height, and nothing at all while it is closed - and lifts the dock, the pane
   strip and the upload pill over the pane. Content is the lowest of the cursor row, visible Kitty
   images and the last row with visible cells, so a fresh shell near the top stays put instead of
   sliding off screen while a full-screen program (`pi`, `htop`) that hides the terminal's cursor
   and draws down to the bottom still shifts by the full keyboard height.
   The grid the program was given does not change, so nothing redraws or reflows for a keyboard
   coming and going, and no resize is sent. A keyboard on the desk - a tablet's cover, one
   over Bluetooth or USB - takes the dock away, since it has every key the bar offers, and the pane
   keeps the focus itself so its keys reach the program without a tap; Paste and Attach stay in the
   menu, because a chord reaches the program and never the phone's clipboard. The dock comes back
   when the settings ask for it.
5. **A link.** A long press on a link in the pane opens a sheet titled with it: Open, Copy, Share.
   Only an http or https link can be opened or shared.

## Rules the screens follow

- One action colour. Emerald accent means "this does something": a session's dot, active toggles,
  Release / Take over, primary buttons. Red is only removal and failure.
- The home is the navigation, down to the tab. There is no separate session picker, and the
  terminal's back button returns to the home with the connection kept.
- The eye means activity, not folding: it switches to the Activity View (grouped by status, session,
  or host), and long-pressing opens its options popover. An accent dot on the eye signals unread or
  active tasks.
- The terminal keeps the screen. Its chrome is round and floating, and the dock is three floating
  capsules held above the IME and navigation bar.
- The control is a state, in the menu: Release while this phone holds the pane, Take over once the
  desk does; the tile's dot says the same thing without a word. A release belongs to the pane and
  survives tab and session switches.
- The phone has its own place in a session, remembered **per tab** (`windowId -> blockId`) as well as
  per session. Rex's active tab and focus are the desk's: the phone never moves them, does not follow
  them, and switching panes in one tab never resets another tab's remembered pane across view
  refreshes or tab switches. It holds only the pane it shows.
- Marks come from one set, the platform's: no font glyph stands in for an icon, and no two icons
  are drawn by hand to different weights.
- Shells and panes without a reported program use the terminal tile in the current appearance.
  A program the app knows - pi, Claude, Codex, Gemini, Cursor, opencode, Copilot, Vim, Emacs,
  Docker, Node, Python, Git, ssh, top - is its mark on the light `tile` plate, drawn on a 24-unit
  grid at one stroke weight, with at most one colour of its own. Anything else is its initial.
  The marks are the app's drawings, never a product's logo. The name comes from what the program
  reports, else from the foreground process's start name (`pi`, not `node`).
- Everything tappable is at least 48 dp, and says what it does to a screen reader.
- Direct typing goes to the pane when tapping it to raise the keyboard; the dock also offers an
  optional `ComposeInputBar` for drafting and submitting multi-character text.
- A status colour is the state's: green online/running, amber waiting/relaying, red failed. It never
  repeats what the line already says.
- The appearance follows the phone by default. Settings → General → Design also offers Light
  and Dark. The terminal, the dock, the sheets and the system bars switch together.
- One primary action per screen, in `accent`; a list row is one card; a sheet is grouped Kyant0 glass
  cards of 56 dp rows on a 38 dp concentric floating sheet with a drag handle and 0.5 dp hairline
  dividers starting where the labels do. A group's rows all have icons or none do. The current item
  carries a check.
- Motion follows Liquid Glass tactile physics: `GlassPressIndication` light ripple + `glassPressScale`
  spring press feedback, `GlassTouch` lift and refractive waves on floating glass, damped overshoot
  dialog entrance (`0.93 -> 1.0`), swipe-to-dismiss sheets, and chevron rotation.

## Not applicable (web-only gates)

`overflow-x`, `vh`/`dvh`, `prefers-reduced-motion` media queries, `:focus-visible` CSS, font files,
image slots and the node/sloplint sweep are web concerns. The Android equivalents are: no horizontal
overflow (Compose clips), no bespoke motion to reduce, focus and press feedback from Compose's
indication, and the system font stack.
