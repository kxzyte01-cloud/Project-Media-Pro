# DESIGN.md — Project Media Pro

Visual design system specification for **Project Media Pro** (OLED Dark Studio, Jetpack Compose Material 3).  
Canonical source of truth: `core/designsystem/src/main/kotlin/com/projectmediapro/core/designsystem/theme/`.

---

## 1. Visual Theme & Atmosphere
- **Aesthetic:** Precision OLED dark studio for mobile video editing (`#05070B` true-dark canvas, `#0D1119` surfaces, `#1B2434` elevated controls) paired with crisp electric-sky (`#38BDF8`), indigo (`#818CF8`), and warm gold (`#FACC15`) functional accents.
- **Density:** High-density, single-thumb studio layout designed for 6-inch Android phones with zero wasted chrome and full `statusBarsPadding()` / `navigationBarsPadding()` / `imePadding()` safety.
- **Philosophy:** Chrome recedes behind the video preview. Color is reserved strictly for track identity, active selection, playhead orientation, and destructive feedback.

## 2. Color Palette & Roles

| Material 3 Role | Dark Token | Dark Hex | Light Token | Light Hex | Usage |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `primary` | `DarkPrimary` | `#38BDF8` | `LightPrimary` | `#2563EB` | Active selection, primary actions, video accent |
| `onPrimary` | `DarkOnPrimary` | `#041A29` | `LightOnPrimary` | `#FFFFFF` | Text/icons on primary buttons |
| `primaryContainer` | `DarkPrimaryContainer` | `#0C3B5E` | `LightPrimaryContainer` | `#DBEAFE` | Selected chips, active category pills |
| `onPrimaryContainer` | `DarkOnPrimaryContainer` | `#E0F2FE` | `LightOnPrimaryContainer` | `#1E3A8A` | Labels inside primary containers |
| `secondary` | `DarkSecondary` | `#818CF8` | `LightSecondary` | `#0369A1` | Effects, secondary tools |
| `tertiary` | `DarkTertiary` | `#FACC15` | `LightTertiary` | `#B45309` | Beat markers, text/timing highlights |
| `background` | `DarkBackground` | `#05070B` | `LightBackground` | `#F8FAFC` | Preview backdrop, root canvas |
| `surface` | `DarkSurface` | `#0D1119` | `LightSurface` | `#FFFFFF` | Bottom docks, sheets, top bars |
| `surfaceVariant` | `DarkSurfaceVariant` | `#161D2B` | `LightSurfaceVariant` | `#E2E8F0` | Cards, unfocused controls |
| *(elevated)* | `DarkSurfaceElevated` | `#1B2434` | `LightSurfaceElevated` | `#F1F5F9` | Raised pills, floating toolbars |
| `onSurface` | `DarkOnSurface` | `#F8FAFC` | `LightOnSurface` | `#0F172A` | Primary labels & headings (>= 4.5:1) |
| `onSurfaceVariant` | `DarkOnSurfaceVariant` | `#CBD5E1` | `LightOnSurfaceVariant` | `#334155` | Secondary labels & metadata (>= 4.5:1) |
| `outline` | `DarkOutline` | `#5A6B85` | `LightOutline` | `#64748B` | Active borders, control strokes (>= 3:1) |
| `outlineVariant` | `DarkOutlineVariant` | `#232C3D` | `LightOutlineVariant` | `#CBD5E1` | Hairline dividers |
| `error` | `DarkAccentRed` | `#FB7185` | `LightAccentRed` | `#DC2626` | Delete, destructive states, errors |
| `scrim` | `DarkScrim` | `#CC02040A` | `LightScrim` | `#990F172A` | Modal backdrop scrim |

### Timeline Lane Colors (`LaneColors.kt`)

| Lane / Marker | Dark Token | Dark Hex | Light Token | Light Hex |
| :--- | :--- | :--- | :--- | :--- |
| `VIDEO` | `VideoDark` | `#38BDF8` | `VideoLight` | `#0284C7` |
| `MUSIC` | `MusicDark` | `#2DD4BF` | `MusicLight` | `#0D9488` |
| `VOICEOVER` | `VoiceoverDark` | `#A78BFA` | `VoiceoverLight` | `#7C3AED` |
| `SFX` | `SfxDark` | `#4ADE80` | `SfxLight` | `#16A34A` |
| `OVERLAY` | `OverlayDark` | `#FBBF24` | `OverlayLight` | `#B45309` |
| `TEXT` | `TextDark` | `#7DD3FC` | `TextLight` | `#0369A1` |
| `CAPTIONS` | `CaptionsDark` | `#F472B6` | `CaptionsLight` | `#DB2777` |
| `NEWS` | `NewsDark` | `#F87171` | `NewsLight` | `#DC2626` |
| Beat Marker | `BeatMarkerDark` | `#FACC15` | `BeatMarkerLight` | `#A16207` |
| Playhead | `PlayheadDark` | `#F8FAFC` | `PlayheadLight` | `#0F172A` |
| Playhead Glow | `PlayheadGlowDark` | `#22D3EE` | `PlayheadGlowLight` | `#0284C7` |
| Silence Highlight | `SilenceHighlightDark` | `#EF4444` | `SilenceHighlightLight` | `#B91C1C` |

## 3. Typography Rules (`Type.kt`)
- **Primary Family:** `FontFamily.SansSerif` with global tabular numerals (`fontFeatureSettings = "tnum"`) so counters never jitter.
- **Scale:**
  - `displayLarge` 57/64 Normal (-0.25sp), `displayMedium` 45/52 Normal, `displaySmall` 36/44 Normal
  - `headlineLarge` 32/40 SemiBold, `headlineMedium` 28/36 SemiBold, `headlineSmall` 24/32 SemiBold
  - `titleLarge` 20/28 SemiBold, `titleMedium` 16/24 SemiBold (0.15sp), `titleSmall` 14/20 Medium (0.1sp)
  - `bodyLarge` 16/24 Normal (0.25sp), `bodyMedium` 14/20 Normal (0.25sp), `bodySmall` 12/16 Medium (0.4sp)
  - `labelLarge` 14/20 Medium (0.1sp), `labelMedium` 12/16 Medium (0.5sp), `labelSmall` 11/16 Medium (0.5sp)
- **Timecodes (Monospace + `"tnum"`):**
  - `MediaProTimecodeStyle`: `14.sp` / `18.sp` Medium, `0.sp` letter spacing
  - `MediaProTimecodeLargeStyle`: `18.sp` / `22.sp` SemiBold

## 4. Spacing, Shape & Elevation (`Spacing.kt`)
- **Spacing:** `BorderThin = 1.dp`, `BorderSelected = 2.dp`, `ExtraSmall = 4.dp`, `Small = 8.dp`, `MediumSmall = 12.dp`, `Medium = 16.dp`, `Large = 24.dp`, `ExtraLarge = 32.dp`.
- **Touch & Chrome:** `MinTouchTarget = 48.dp`, `ScreenHorizontal = 16.dp`, `TopBarHeight = 56.dp`, `TransportBarHeight = 56.dp`, `BottomDockHeight = 72.dp`.
- **Timeline:** `TimelineMinHeight = 168.dp`, `TimelineRulerHeight = 22.dp`, `TimelineLaneHeight = 44.dp`, `PlayheadWidth = 2.dp`, `TrimHandleWidth = 14.dp`.
- **Shapes (`MediaProShapes`):** `Small = 8.dp`, `Medium = 12.dp`, `Large = 18.dp`, `ExtraLarge = 26.dp`, `Pill = 50%`.
- **Elevation (`MediaProElevation`):** `Flat = 0.dp`, `Card = 2.dp`, `Sheet = 8.dp`, `Overlay = 16.dp`.

## 5. Component Patterns
- **Categorized Bottom Toolbar (`EditorToolbarAndOverlays.kt`):** Video selection shows a top category row (`Done` pill + `Cut`, `FX`, `Frame`, `Audio`, `Studio`; `Audio` omitted for still images) over a `64.dp` horizontally scrollable `LazyRow` with a trailing scroll cue when `listState.canScrollForward`.
- **Modal Sheets (`EditorDialogHost.kt`):** Use `ModalBottomSheet` with a low-alpha scrim on visual tuning sheets (Chroma Key, Effects, Position) so the preview stays visible while dragging sliders. Make dialog bodies vertically scrollable (`verticalScroll(rememberScrollState())`) so chips never clip when the keyboard is open.
- **Interactive Drawing Pads (`EditorBrushStrokeSheet.kt`):** Lock touch events with `awaitEachGesture` so strokes never trigger `ModalBottomSheet` dismiss drags.
- **Lists & State:** Key every `LazyColumn`/`LazyRow` `items(..., key = { ... })`. Collect `StateFlow` via `collectAsStateWithLifecycle()`. Never collect 60 Hz `playheadMs` at `EditorScreen` root.

## 6. Do's & Don'ts
- **Do:** Reference `MaterialTheme.colorScheme`, `MediaProLaneColors`, `MediaProSpacing`, and `MediaProShapes` tokens.
- **Do:** Use vector `Icons.Rounded.*` (zero emojis as structural UI icons); hide decorative icons next to text with `contentDescription = null`.
- **Do:** Use `"tnum"` tabular numerals on every timer, duration, percentage, and timecode.
- **Don't:** Introduce new hardcoded hex literals in feature/editor composables (known existing debt: raw icon tints in `EditorToolbarAndOverlays.kt`).
- **Don't:** Ship interactive controls smaller than `48.dp` touch bounds where adjacent targets sit within `8.dp`.
- **Don't:** Omit `Modifier.systemGestureExclusion()` on edge-adjacent horizontal timeline scrubbing surfaces.

## 7. Responsive & Safe-Area Rules
- Designed primarily for portrait phones (`360–430dp` width) while remaining usable in landscape and split-screen.
- Apply `statusBarsPadding()` to top bars, `navigationBarsPadding()` + `imePadding()` to bottom docks and sheets, and bottom scroll padding inside lists so final items clear sticky bars.

## 8. Accessibility & Motion
- Maintain `>= 4.5:1` contrast for body/label text and `>= 3:1` for dividers, borders, and icon controls in both dark and light themes.
- Provide concise `contentDescription` labels on all icon-only actions and `CustomAccessibilityAction` shortcuts on precision timeline controls.
- Keep micro-interactions crisp (`150–300ms`) and avoid layout-shifting press states.

## 9. Agent Prompt Guide
When creating or modifying any Jetpack Compose screen in Project Media Pro:
1. Reuse `ProjectMediaProTheme`, `MaterialTheme.colorScheme`, `MediaProLaneColors`, `MediaProSpacing`, `MediaProShapes`, and `MediaProTimecodeStyle`.
2. Hoist state (`uiState`, `onEvent`) and model UI state with immutable data classes / sealed interfaces.
3. Keep hit targets `>= 48.dp`, dialogs scrollable, `Lazy*` items keyed, and icon-only controls labeled.

## 10. Motion Tokens (`MotionTokens.kt` & `/docs/index.html`)
Canonical source of truth: `core/designsystem/src/main/kotlin/com/projectmediapro/core/designsystem/theme/MotionTokens.kt` (mirrored in CSS `:root` tokens on `/docs/index.html`).

- **Open/Close Asymmetry:** Exits run faster than entrances (`QuickMs = 150ms` vs `BaseMs = 240ms`, `ScreenExitMs = 190ms` vs `ScreenMs = 300ms`) and reduce travel/scale delta so dismissals feel crisp rather than floaty.
- **Easing:** Surface motion uses `MediaProMotionEasing.SmoothOut` (`CubicBezierEasing(0.22f, 1f, 0.36f, 1f)`). Spring overshoot (`springPopIn`, `dampingRatio = 0.72f`, `StiffnessMediumLow`) is reserved strictly for playful entrances (export success checkmark, badges) — never exits.
- **Icon Swaps & Validation:** Toggle icons (Play/Pause, Master Mute) use `MediaProTransitions.iconSwapSpec` (`0.85 -> 1.0` scale + opacity crossfade in `150ms`). Inline validation feedback uses `rememberValidationShakeOffsetPx` (`±4dp`, 3 damped cycles over `280ms`, auto-reverting to `0`).
- **Reduced Motion:** Web surfaces wrap all travel, scale, and blur transitions in `@media (prefers-reduced-motion: reduce)` while keeping instant state visibility.
