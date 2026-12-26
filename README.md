<p align="center">
  <b>English</b> · <a href="README.zh-CN.md">简体中文</a>
</p>

# RexPocket

An Android client (Android 15+, arm64-v8a) for [Rex](https://www.superlogical.com/rex), the terminal multiplexer. It shows every session on
your own Rex servers, down to the tab, and opens any pane as a full-screen terminal you type into
directly. It talks to your Rex and nothing else: on the local network, through one-tap QR pairing
over a built-in WireGuard tunnel, over your tailnet through a built-in Tailscale node, or through
the computer's own SSH daemon.

| Home | Terminal | Terminal at night |
| --- | --- | --- |
| ![Home](docs/screenshots/home-en.png) | ![Terminal](docs/screenshots/terminal-en.png) | ![Terminal at night](docs/screenshots/terminal-dark-en.png) |

## Tuned for OPPO Pad mini and tablets

RexPocket is specifically adapted and verified on **OPPO Pad mini** (and other compact tablets and
desktop windows) with no orientation locks:

- **Portrait compact tablet (`600-839 dp`):** the home and activity lists centre cleanly at a
  readable `680 dp` column over a seamless edge-to-edge Liquid Glass canvas, while modal sheets stay
  at `560 dp`.
- **Landscape two-pane workspace (`>= 840 dp`):** the host and activity sidebar stays beside the
  open terminal so you can switch hosts, sessions, or tabs without leaving the active pane. Drag the
  divider to resize the sidebar between `280 dp` and `560 dp` (the bottom controls tighten
  automatically below `316 dp`), or collapse the sidebar to give the terminal the full screen.
- **Reachable controls and persistent state:** the terminal dock centres at `720 dp` for thumb reach
  on touch and hides automatically when a hardware keyboard is attached. Rotating or resizing keeps
  your search query, folded sections, and Activity view state intact.

| Tablet: the list beside the pane | Tablet: a sheet at the platform's width |
| --- | --- |
| ![Tablet](docs/screenshots/tablet-panes.png) | ![A sheet on a tablet](docs/screenshots/tablet-sheet.png) |

| Settings | Themes | Tabs |
| --- | --- | --- |
| ![Settings](docs/screenshots/settings-en.png) | ![Themes](docs/screenshots/themes-en.png) | ![Tabs](docs/screenshots/tabs-en.png) |

Settings is a page per subject with a search field under the list; themes are three terminal palettes,
each shown with the colours it brings; the tabs of a session open as a grid of preview cards.

| Switching panes: where that pane sits in its tab |
| --- |
| ![Where the pane sits](docs/screenshots/pane-hint-en.png) |

Both splits look alike on a phone that shows one pane at a time. For a moment after a switch the tab's
layout is drawn in the corner, to scale, the pane on screen filled - taken from the layout tree Rex
sends with the window, so a pane that spans two rows is drawn that way.

## Features

- **Every host, session, and tab on one screen.** Each tab shows what runs in it (pi, Claude,
  Codex, other coding agents, an editor, or a shell) with a stacked card-deck icon for split tabs,
  the program's title (including attributing paged commands such as `git diff` to the enclosing tool
  rather than `less`), and an emerald accent indicator while a program is working or waiting. All
  saved hosts are monitored together by default, with per-host connect and disconnect (a manual
  disconnect survives restarts), and each host can take a custom icon.
- **Activity view and read tracking.** Tap the floating Eye button on the home dock to switch into
  a dedicated Activity view grouping tracked tasks by **Status** (Needs Attention, Working, Done,
  Idle), **Session**, or **Host**, complete with relative timestamps and status messages. Tapping an
  activity row jumps straight to the reporting split pane. Long-press the Eye button for a floating
  glass menu to toggle idle processes, change grouping, or mark everything read; tasks that finish
  while you are viewing their pane are marked read automatically.
- **Fast add menu and undoable tab close.** Tap the bottom-right `+` orb for a multi-page Liquid
  Glass menu to open a new tab in any session, start a new session on any host, or add a host. Swipe
  a tab left on Home or Activity to rename or close it: closing a tab hides it immediately with a
  floating 3-second **Undo** pill so accidental closes can be restored with live processes intact.
  Rename actions open an auto-focused form sheet, and local destructive confirmations bloom in-place
  beside their trigger button.
- **A real terminal.** The pane is drawn by Ghostty's emulator from Rex's own stream: a snapshot of
  the whole terminal first, then its output as it comes. Colours, scrollback and full-screen
  programs are exactly as on the desk, including inline Kitty graphics (such as images rendered by
  `pi`), crisp geometric box-drawing and block elements, and SGR underline styles and colours. It
  also supports OSC 52 / 5522 clipboard integration, OSC 133 prompt navigation and output block
  selection, DEC 1004 focus reporting when enabled by the program, and adaptive local echo
  prediction for ASCII input on high-latency links (`>= 80 ms`, such as DERP) on the primary screen.
- **Made for touch and tablets.** Typing goes straight into the pane by default; toggle the expandable
  multiline **Compose input** bar from the key bar for CJK IME, voice input, or longer agent
  prompts. A floating dock holds three capsules: **Command palette** and **Compose input** on the
  left; a scrollable key row in the centre (`esc`, `Tab`, `ctrl`, `C-c`, Return, `/`, `-`, `|`,
  `~`, paste and a paperclip by default); and an arrow stick (tap to pin a D-pad, drag to the rim
  for repeating arrows) plus the keyboard toggle on the right. The key row can be customized and
  reordered in Settings → Keyboard → Customize key bar, including optional built-in keys such as
  `Shift` and `Alt` and custom text or shortcut keys. Hold `ctrl` for `C-c` `C-d` `C-z` `C-r` `C-l`
  `C-a` `C-e` `C-w` `C-j`. A split shows one pane at a time, with a bar to move between them, and
  for a moment after a switch a small map of where that pane sits in the tab. **Primary-screen panes
  slide instead of resizing** (the pane shifts up under the keyboard only as far as needed to keep
  its lowest row of content in view, so a prompt near the top stays put and the program is never
  redrawn for the keyboard coming or going), while an owned alternate-screen program (such as `vim`,
  `htop`, or a full-screen TUI) resizes above the soft keyboard when enough rows remain (at least
  10). **A keyboard on the desk takes the dock away**, since it has every key on it; paste and
  attach stay in the menu, and Settings → Keyboard can keep the bar shown if you prefer.
- **Command palette and quick commands.** Open the command palette from the terminal dock to run
  saved quick commands and snippets (managed in Settings → Keyboard → Quick commands), switch
  sessions or tabs, run terminal actions (such as jumping between prompts or scrolling to the top or
  bottom), and invoke server-provided actions (such as Lua or Leaf actions). Server-initiated
  prompts (`rex.ui`) appear as native sheets.
- **Links.** Long-press a link a program printed, or one it set as a hyperlink, to open, copy or
  share it.
- **Files and images.** Pick any file on the phone and send it to the pane you are looking at.
  Rex stores it on the computer and types its path itself, so a screenshot can go straight into an
  agent's prompt.
- **Themes.** Three terminal palettes (Auto, Slate Dark, and Dracula) in Settings → Themes, each
  listed with the background and cursor it brings. Auto follows the design mode, so the pane turns
  with the rest of the app.
- **Fonts and cursor.** In Settings → Terminal, use the bundled Roboto Mono Nerd Font, download
  JetBrains Mono Nerd Font, or import a local `.ttf`/`.otf` monospace font;
  LXGW WenKai Mono Lite is bundled for CJK fallback. Choose cursor style (block, bar or underline),
  blink, and **Force style** to ignore style changes requested by remote programs.
- **Session grid and in-terminal host switcher.** Tap the terminal header to open a full-screen grid
  of tab preview cards across the host's sessions (swipe horizontally between sessions). A card at
  the end adds a tab, a long press opens the tab's actions, and the bottom host pill opens a
  floating **Host switcher** to jump directly to another saved host or add a new one without leaving
  the terminal.
- **Background alerts.** Optional: the app stays connected while it is away and notifies you when a
  program waits for approval, an answer or a login, or fails. Tap the alert to open that pane.
- **Works beside the desk.** The phone holds only the pane it shows and sizes it to the phone; the
  desktop keeps its own tab. **Release** hands a pane back to the desk until you **Take over**.
- **QR pairing, tailnet, or SSH.** Scan a Rex server's pairing QR code (or open a `rex://pair`
  link) to connect over a dedicated WireGuard + PSK tunnel with no port forwarding or Tailscale
  account required. For tailnet hosts, the app runs its own built-in `tsnet` Tailscale node by
  default without taking Android's VPN slot (or switches to **External app** mode in Settings →
  Tailscale if you already use the official Tailscale app). For SSH hosts, add `ssh://host` with a
  username and the app's single SSH key (managed in Settings → Remote hosts → SSH Key: generate an
  Ed25519 key, import one, or leave it unset for Tailscale SSH); the host key is shown and pinned on
  first connection, and a changed key blocks connection until you confirm it.
- **Knows when it is old.** Once a day, and whenever Settings › About is tapped, the app asks its
  GitHub releases whether a newer build exists and says so; nothing is downloaded until you ask, and
  Android asks once for permission to install it. The update channel says what counts as newer:
  **Stable** takes finished releases only, **Preview** takes the newest published, alphas and betas
  included. A build that has never chosen follows what it came from.
- **Liquid Glass in light and dark.** Custom emerald-accented Liquid Glass surfaces follow the
  system appearance by default, or switch to Light or Dark in Settings → Interface. The interface is
  available in English and Simplified Chinese.

## Set up the computer

Rex has to be reachable from the phone: over the local network, over a tailnet, or through SSH.

**On the local network.** Start Rex with a plaintext port:

```sh
rex server start --extra-listen :7297 --allow-anonymous
```

Anyone who can reach that port has full access to that Rex, so open it only on a network you
trust.

**Over a tailnet.** Turn on Rex's built-in Tailscale on the computer; it serves Rex over HTTPS
at its MagicDNS name. Nothing has to be opened on the router.

**Over SSH.** Install Rex on the computer, as `rex server install` does, so a non-interactive
login can run `rex` (the app also looks in `~/.local/bin`). Nothing has to be opened: the app
reaches the server through the machine's own SSH daemon. How the transport works is described in
[docs/design/ssh-hosts.md](docs/design/ssh-hosts.md).

## Use the app

1. **Add a host.** Tap the bottom-right `+` button and choose **Add host** (or open Settings ›
   Remote hosts) to either scan a Rex pairing QR code or add an address manually with an optional
   alias and icon:
   - `192.0.2.10` (plaintext on port 7297)
   - `192.0.2.10:7300` (another port)
   - `my-mac.tail1234.ts.net` or a `100.x` address (through Tailscale, on 443 with TLS)
   - `ssh://192.0.2.10` or `ssh://my-mac.tail1234.ts.net` (through that machine's SSH daemon;
     type the username and configure the app's SSH key in Settings › Remote hosts › SSH Key, or rely
     on Tailscale SSH, and confirm the host key on first connection)

   The line under the field shows how the app will connect.
2. **For a tailnet host, join the tailnet.** Settings › Tailscale, give the device a node name and
   save. The app opens the sign-in page once; after that the built-in node starts with the app. If
   you already run the official Tailscale app, switch to **External app** instead.
3. **Open or create tabs and sessions.** Tap a tab on Home or Activity to open it. Use the
   bottom-right `+` menu to create a new tab in any session or a new session on any host, or tap the
   `+` beside a session header. Swipe a tab left to rename or close it (with a 3-second **Undo**
   pill).
4. **In the terminal:**
   - Tap the pane to type. Drag to scroll back, pinch to change the font size, long-press to select
     (tap **Block** to select an OSC 133 command's output), or long-press a link to open it. On a
     hardware keyboard, `Ctrl+Shift+Up/Down` jumps between OSC 133 prompts.
   - Scroll the centre pill to reach more keys, or customize and reorder them in Settings → Keyboard
     → Customize key bar. Tap the arrow stick to pin a D-pad, or drag it to the rim for repeating
     arrows. Tap the bolt icon for the command palette, or the compose icon for the expandable
     multiline input bar. Tap a modifier for the next key, twice quickly to lock it, and once again
     to release it. Hold Return for Shift+Enter. Hold `ctrl` and slide to a chord. Locked Shift
     applies to all repeated arrows; one-shot Shift applies only to the first.
   - Tap the header title pill to open the session's tab grid, swipe horizontally between sessions,
     and tap the bottom host pill to switch hosts or add a new one.
   - Swipe left or right, or use the bar under the pane, to move between the panes of a split.
   - The `more` menu holds split, rename, close, Settings, Quick commands, and session actions. The
     `+` beside the pane bar splits the current pane to its right; a long press on a pane pill
     renames or closes that pane.
5. **On the home screen,** the host filter switches between **All hosts**, **Online hosts**, or
   manually **Selected hosts** (hiding a host does not disconnect it). Tap the Eye button to open
   the Activity view (long-press it for idle visibility, grouping, and **Mark All as Read**), and
   use search to filter hosts, sessions, tabs, and activity messages. Use a host's menu to
   disconnect or reconnect it; a manual disconnect is remembered across restarts.
6. **Background alerts:** Settings › General › Background alerts, and allow notifications. A quiet
   notification shows while the app watches; its **Stop** turns alerts off. The app does not start
   on its own after a reboot, and Android's battery saving can delay an alert.

## Reporting a problem

The app keeps the last few hours of its own log on the phone, so a problem can be reported after it
happened.

1. **Settings › Developer.** The line says `Off` while the app only keeps its last few hours, and
   `Recording` while a recording runs.
2. If the problem already happened, tap **Share report** and attach the file to an issue. If it only
   shows up while you use the app, tap **Start recording**, reproduce it, then come back and tap
   **Stop and share**.
3. **Review report** shows the end of the report as it will be sent, so you can read it first.
4. **Open an issue** copies the same report and opens the issue page: paste it, say what you were
   doing, and attach the file if you shared one.

The report holds the app version, the phone, your hosts, what the connection did, and the app's own
log - the last few hours, and a recording too if you made one. Addresses and host names become
`<hidden>`; tab titles, what a pane printed and what you typed are never in it. It is plain text, so
you can read it before you send it.

## How it works

- **Control.** One WebSocket to `/api/control` (`rex.control.v1`). The app subscribes to Rex's
  events, so a session's tabs, each program's status, its title and the shell's directory arrive
  as they change; once all views and statuses are loaded it suspends waiting for events (retrying
  every 30 s only while a view or status is still missing). Calls run side by side; typed input has
  its own queue, so keys reach the program in the order they were pressed.
- **The pane.** A second WebSocket to `/api/data` (`rex.data.terminal.v1`) carries a `GHOSTSNP`
  snapshot of the terminal, then its output. A dropped stream resumes from the last byte; an idle
  pane costs no traffic. On links with round-trip time `>= 80 ms`, a non-mutating overlay predicts
  ASCII input on the primary screen while remote echo is enabled and reconciles on each incoming
  frame.
- **Ownership.** The phone owns only the pane on its screen, with `session.own_block`, so Rex
  applies the phone's size to it. Moving between tabs and panes is local to the phone: Rex's
  active tab stays the desktop's. When the desktop takes the shown pane, the phone yields it
  instead of fighting for it; a released pane stays the desk's until you tap **Take over**.
- **Pairing.** Scanning a Rex pairing QR code or opening a `rex://pair` link performs a one-time
  handshake and stores a persistent WireGuard + PSK tunnel (`PairedTunnelBox`) backed by a local
  loopback SOCKS5 proxy, so paired hosts work without exposing Rex ports or signing into Tailscale.
- **SSH.** Each HTTP or WebSocket connection is an SSH exec channel running
  `rex __internal dial-stdio`, which joins its input and output to Rex's own Unix socket on that
  machine. The app pins the host key it saw, compares it on every connection, and a changed key
  stops retrying until you confirm the new one. The host is dialed directly, or through the
  built-in Tailscale node when its address is on the tailnet and built-in mode is active.
- **Tailscale.** By default, the node is the official `tailscale.com/tsnet` library running in userspace,
  with a SOCKS5 proxy on loopback in front of it; only the app's own connections use it. The node's UDP is bound to the phone's Wi-Fi or mobile
  network, around a proxy VPN such as Clash when the VPN allows apps to bypass it, so a direct
  path can form. Switching to **External app** mode lets the official Tailscale app carry that
  traffic instead.

### A faster tailnet path

From mobile data to a computer behind a home router, Tailscale often falls back to a DERP relay
abroad, and every round trip costs a few hundred milliseconds. Either make the computer reachable
(UPnP or NAT-PMP on the router, or a port forward for its Tailscale UDP port), or run your own
DERP server or peer relay close to you and add it to the tailnet. The app follows without a
change.

## Build

Requires JDK 17, the Android SDK (platform 37.2) with an NDK, and python3 with curl.

```sh
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
```

Every push to `master` and every pull request runs
[.github/workflows/ci.yml](.github/workflows/ci.yml): the unit tests, lint, a debug build, the
16 KB alignment check, and the Go tests in `tailnet/`.

The APK lands in `app/build/outputs/apk/debug/`; `:app:assembleDev` builds a side-by-side
development APK (`me.leaver.rexpocket.dev`, with self-update disabled) for testing alongside the
signed release build; `:app:assembleRelease` builds one signed with the
release key (see Releasing below). Builds target Android 15+ (`minSdk 35`, `targetSdk 36`) and
`arm64-v8a` only. The terminal is the official libghostty-vt, built from the
Ghostty revision pinned in [native/ghostty/source.json](native/ghostty/source.json) by
[tools/build-ghostty.py](tools/build-ghostty.py), which Gradle runs; the first build downloads Zig
and the Ghostty source, checked against their pinned checksums. To move to a newer Ghostty, change
the revision and checksum there. `app/libs/tailnet.aar` (the Go module in `tailnet/`, around
`tailscale.com` at the version its `go.mod` pins) is checked in; to build it again, run
[tools/build-tailnet.sh](tools/build-tailnet.sh). Both `:core:test` and `:app:testDebugUnitTest`
are self-contained and require no external Rex or SSH server.

### Releasing

The app updates itself from its GitHub releases, and Android only installs an update signed by the
same key as the installed app. So **every release is signed with one key, whatever computer builds
it**; a release signed with another key cannot be installed over the last, only after uninstalling,
which erases the app's hosts and tailnet login.

1. Tell Gradle where the release key is, in the untracked `local.properties` (or as Gradle properties or
   environment variables). A relative path is from the project root:
   ```properties
   REXPOCKET_KEYSTORE=release.keystore
   REXPOCKET_KEYSTORE_PASSWORD=...
   REXPOCKET_KEY_ALIAS=...
   REXPOCKET_KEY_PASSWORD=...
   ```
2. Raise `versionCode` and `versionName` in `app/build.gradle.kts`, and commit it as
   `build: release <version>`.
3. Push the tag: `git tag v<version> && git push origin v<version>`. The `Release` workflow builds
   and signs the APK on GitHub and publishes the GitHub release with `RexPocket-<version>.apk`
   attached; the release notes are the body of the release commit. A version with a pre-release part
   (`-alpha1`, `-beta2`, `-rc1`) is marked a pre-release, which is what keeps an installed finished
   build away from it. Do not replace the APK of a published release - a new fix is a new version,
   and the workflow stops when the tag already has a release; a manual run with `replace` set is the
   only way past that.
4. The workflow takes the key from the repository secrets, set once in Settings → Secrets and
   variables → Actions: `REXPOCKET_KEYSTORE_BASE64` (the keystore file, base64-encoded),
   `REXPOCKET_KEYSTORE_PASSWORD`, `REXPOCKET_KEY_ALIAS` and `REXPOCKET_KEY_PASSWORD`, plus a
   `REXPOCKET_CERT_SHA256` variable holding the certificate's SHA-256. It refuses a tag that
   disagrees with `versionName`, and refuses to publish an APK whose certificate differs from that
   digest, so a release cannot go out with a key that will not install over the last one. Building a
   release on your own computer still works as in step 1.

## Acknowledgements

- [Rex](https://rex.app), by [Superlogical](https://superlogical.com) - the multiplexer, its API and
  its session model.
- [Ghostty](https://ghostty.org), by Mitchell Hashimoto and contributors, MIT - the terminal
  emulator: the app builds its official libghostty-vt library, license in `app/src/main/assets/licenses/Ghostty-MIT.txt`.
- [Tailscale](https://github.com/tailscale/tailscale), by Tailscale Inc. and contributors, BSD-3-Clause -
  the tsnet library the app's Tailscale node is.
- [JSch](https://github.com/mwiede/jsch), by JCraft, Inc. and contributors, Revised BSD - the SSH
  client. [eddsa](https://github.com/str4d/ed25519-java), by Str4d and contributors, CC0 - the
  Ed25519 implementation Android's own security providers do not give JSch.
- [Material Symbols](https://github.com/google/material-design-icons) (Rounded), by Google, Apache
  License 2.0 - the interface icons. Bundled program marks identify supported coding agents,
  alongside drawn icons for common tools and shells and an initial-letter fallback for other
  programs.
