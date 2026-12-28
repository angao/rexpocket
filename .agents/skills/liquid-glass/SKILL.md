---
name: liquid-glass
description: >-
    Use when designing, implementing, modifying, or reviewing Android Jetpack Compose UI
    with Liquid Glass surfaces, light/dark optical palettes, frosted sheets/dialogs,
    tactile glass controls, or adaptive tablet layouts.
---

# Android Liquid Glass UI (Jetpack Compose)

> Project-specific tokens, screens, and layout rules live in [references/design.md](./references/design.md) — read it when changing app screens or palette details.

## 1. Core Principles

- **Non-Material glass first**: Do not mix Material ripples, `ModalBottomSheet`, or default Material `AlertDialog`/`Switch`/`Slider` into glass UI. Use translucent press highlights with damped spring scale feedback.
- **Token-driven**: Read all colors, typography steps, radii, and spacing from the project's theme tokens; never hardcode ad-hoc colors or font sizes in screens. Keep touch targets `>= 48.dp`.
- **Never stack glass-on-glass**: Controls inside an already-frosted sheet or dialog must use borderless soft tonal fills, never a second real-time glass backdrop layer.
- **Clean optical depth**: Omit chalky `InnerShadow`. For backdrop shadows, pass opaque RGB + separate `alpha` (never a pre-alpha color token, which double-multiplies into invisibility on light backgrounds).
- **Protect native/high-FPS views**: Never wrap native views (`AndroidView`, terminal, video) in an offscreen Compose `GraphicsLayer` for blur sampling; bridge their hardware `RenderNode` directly into the backdrop.

## 2. Three-Layer Stratification

Assign every surface to one layer:

1. **Floating chrome** (top bars, docks, capsules, round buttons): Real-time `vibrancy()` + tight `blur()` + edge-band curved `lens()` refraction with subtle chromatic aberration + directional 45° Fresnel highlight. Use full-capsule corners (`RoundedCornerShape(50)`) on horizontal bars. Popups without a live backdrop elevate to high-opacity frosted fill.
2. **Grouped & preview cards**: Paint one seamless edge-to-edge ambient canvas per screen into a shared card backdrop; center wide layouts with padding rather than clipping a second canvas (avoids tablet vertical seams). Inside modal sheets, omit card backdrop blur in favor of clean frosted surfaces. Raise opacity (~90%) for cross-polarity previews (e.g. light preview on a dark sheet).
3. **Modal sheets & dialogs**: Use edge-to-edge raw `Dialog` windows over cross-window `FLAG_BLUR_BEHIND` (fallback to high-opacity fill when blur is off). Keep concentric corners (`outerRadius = inset + innerRadius`) and sync system bar icon polarity with the current appearance.

## 3. Light & Dark Optical Balance

Every change must look crisp and pass contrast gates in **both** appearances:

| Surface                  | Light Mode                                                                                                                                                 | Dark Mode                                                                                                                                                   |
| :----------------------- | :--------------------------------------------------------------------------------------------------------------------------------------------------------- | :---------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Floating chrome**      | Tighter blur (`~4.5 dp`), ~35% white tint, bright 45° `SrcOver` top-left highlight, hairline dark contact rim (`~6%`), wide neutral shadow (`alpha ~0.11`) | Matched blur (`~4.5 dp`), ~45% cool dark-slate fill, subtle 45° white highlight, hairline light rim (`~5%`), dark shadow (`alpha ~0.48`)                    |
| **Cards**                | Luminous frosted mist-white (~80% over `#E8EEEC` canvas; ~84% inside sheets) with `0.5 dp` hairline                                                        | Translucent white (~8% over `#080B12` canvas / sheets, compositing to `#1B1E25`) with subtle `0.5 dp` hairline                                              |
| **Sheets & dialogs**     | ~72–84% mist-sage frosted fill over window blur; borderless, shadow-free neutral tonal (`~8%` dark-alpha) dialog capsules with subtle top/bottom inner sheen + semantic `accent`/`danger`/`ink` labels | ~62–74% midnight-obsidian fill over window blur; borderless, shadow-free neutral tonal (`~9%` white-alpha) dialog capsules with subtle top/bottom inner sheen + semantic `accent`/`danger`/`ink` labels |
| **Fallbacks (blur off)** | High-opacity (`>= 93%`) mist-white frosted fill + subtle top-to-bottom sheen + directional hairline rim                                                                                              | Same high-opacity fallback tuned to midnight-obsidian surface                                                                                                                                         |

**Contrast floor (both modes)**: Primary text `>= 12:1`; secondary text, accents, status colors, preview text, dialog semantic labels (`ink`/`accent`/`danger` on `dialogAction`), and `onAccent` on `accentFill`/`dangerFill` (including top catchlight) `>= 4.5:1`.

## 4. Adaptive & Verification

- **Responsive layouts**: Support compact single-column, medium centered max-width column, and expanded tablet two-pane layouts without orientation locks or backdrop seams.
- **Verification**:
    1. Run the project's theme/contrast unit tests for both `dark = false` and `dark = true`.
    2. Install the debug/dev build to a connected device and verify both modes (and tablet portrait/landscape if applicable):
        ```bash
        adb shell cmd uimode night no   && adb exec-out screencap -p > /tmp/glass_light.png
        adb shell cmd uimode night yes  && adb exec-out screencap -p > /tmp/glass_dark.png
        adb shell cmd uimode night auto
        ```
        _(Add `-s <serial>` when multiple adb devices/transports are attached.)_
    3. Inspect screenshots for: legible pill shadows/rims on white light-mode backgrounds, no chalky/double borders in dark mode, matching status-bar icon polarity, and seamless tablet backdrops.
