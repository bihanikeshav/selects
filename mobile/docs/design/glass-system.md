# Selects Android: Glass system (v1, 2026-12-11)

The single source of truth for the Android UI. Every screen is built from these tokens and
components. No screen may hand-pick a font size, colour, radius, padding or elevation.

## Decisions (owner, 2026-12-11)

- Theme follows the system: light and dark are both first-class.
- Monochrome plus the Selects logo's four colours, FLAT (owner, round 3: "I don't like the
  gradient, make it simpler and basic"). No gradient, gloss, sheen, rim highlight or coloured
  shadow anywhere. See "Colour jobs" below. Contrast is enforced by AccentContrastTest.
- Fonts: Funnel Display (display/titles) + Bricolage Grotesque (text/labels). Strict scale below.
- Navigation: hybrid. Floating glass pill tab bar + glass top bars (Apple/X look). Android system
  Back and predictive back keep working; ripples, Material switches, sheets, snackbars stay native.

## Glass rules (from Apple HIG "Materials" / "Adopting Liquid Glass")

1. Glass lives only on the floating navigation/control layer: tab bar, top bar after scroll,
   bottom action bar, bottom sheets, the selection bar, floating primary button, viewer chrome.
2. Never glass on content: photos, cards, list rows, sections are solid surfaces.
3. Never stack glass on glass. A sheet over a glass tab bar hides or solidifies the tab bar.
4. Glass must stay legible on any photo: blur + tint + 1px hairline + soft shadow; text on glass
   uses onSurface with >= 4.5:1 against the tint alone (assume no blur).
5. Fallback: below API 31 (no RenderEffect) and when the user turns on "Reduce transparency"
   (Settings toggle, default off) glass renders as a solid surfaceContainer at 96% opacity. Bottom
   sheets live in their own window and are always fully opaque surfaceContainer (with the hairline).
6. One "liquid" moment only: the tab bar's selected-pill slides between tabs with a spring and a
   subtle stretch. No other liquid/wobble effects.

Implementation: `dev.chrisbanes.haze` (stable 1.x line; pick the newest stable on Maven Central,
verify the artifact names). The screen's scrolling content is a `hazeSource`; floating chrome uses
`hazeEffect` with the app's own `GlassStyle` (not the library's default materials), so light and
dark are tuned by us.

GlassStyle tokens:
- Dark: blur 24dp, tint #101114 at 62%, noise 0.04, hairline white 10%, top highlight white 6%.
- Light: blur 24dp, tint #FBFBFC at 72%, noise 0.03, hairline black 8%, top highlight white 60%.
- Shadow under floating glass: y 8dp, blur 24dp, black 22% dark / black 10% light.

## Colour jobs (the logo's four colours, flat)

| Job | Fill (both themes, ink #17140A on it) | Text dark | Text light | Where |
|---|---|---|---|---|
| Accent (monochrome) | n/a | #F4F4F5 | #131315 | Primary buttons, Switch on, selected chip, ticks and rings, focus, active tab icon/label + its pill (12% white / 7% black), Tertiary text |
| Yellow = new or singled out | #F5CF68 | n/a | n/a | Small marks only: an update waiting, the selected journey's line on the trip map. Never text, never a button |
| Link and info (monochrome) | n/a | #C9C9CF | #3F3F46 | Link text that navigates or reveals ("See all", "Show all", "Start", "Go through"), info badges (paper with ink), "Your pick" |
| Green = good | #78DF93 | #78DF93 (12.0:1) | #1A7A3E (5.39:1) | "Keeping" badges, kept mark, done confirmations |
| Red = bad | #FF7C78 | #FF7C78 (7.9:1) | #C8322E (5.31:1) | "Going" badges and the Going tile check, failures, destructive text |

Ratios are against the canvas; light text colours also pass 4.5:1 on #F6F6F7 and #F0F0F2. Ink on
the fills: green 11.2, red 7.4. One colour per control, never two
competing. One badge recipe: solid fill + ink.

## Colour (Material roles; screens use roles only, never hex)

Dark: background #0B0B0C, surface #0B0B0C, surfaceContainerLow #131315, surfaceContainer #18181B,
surfaceContainerHigh #1F1F23, surfaceContainerHighest #27272B, onSurface #F4F4F5,
onSurfaceVariant #A1A1AA, outline #3F3F46, outlineVariant #26262A, primary #F5CF68 / onPrimary
#17140A, primaryContainer #3A3118, secondary #7AA7FF, tertiary #78DF93, error #FF7C78 (all with
ink on top).
Light: background #FFFFFF, surface #FFFFFF, surfaceContainerLow #F6F6F7, surfaceContainer #F0F0F2,
surfaceContainerHigh #E9E9EC, surfaceContainerHighest #E1E1E5, onSurface #0B0B0C,
onSurfaceVariant #5F5F66, outline #C4C4CA, outlineVariant #E4E4E7, primary #856600 / onPrimary
#FFFFFF, primaryContainer #FBEFCB, secondary #2F63D6, tertiary #1A7A3E, error #C8322E.
Material `primary` is the accent as TEXT (Material's own indicators, focus, cursors); our filled
surfaces use `Selects.accent.fill` (#F5CF68) in both themes. Extras in `Selects.colors`: keep
(green fill), going (red fill), info (paper fill), link (silver text), spot (yellow mark), success (green text).

## Type scale (the only sizes allowed; all lines locked)

Every style sets `lineHeight` AND `LineHeightStyle(Alignment.Center, Trim.None)` and
`platformStyle(includeFontPadding = false)` so text never shifts its box. Numbers use
`fontFeatureSettings = "tnum"` wherever counts/sizes change (no width jitter).

| Role (Material slot) | Family | Weight | Size/Line | Tracking | Use |
|---|---|---|---|---|---|
| displayLarge | Funnel | 700 | 40/44 | -0.8 | Trip/screen hero title only (1 per screen) |
| headlineMedium | Funnel | 700 | 28/32 | -0.4 | Large top-bar title (collapses to titleLarge) |
| titleLarge | Funnel | 600 | 20/24 | -0.2 | Section headers |
| titleMedium | Bricolage | 600 | 16/20 | 0 | Row titles, card titles, button labels (large) |
| bodyLarge | Bricolage | 400 | 16/22 | 0 | Body text |
| bodyMedium | Bricolage | 400 | 14/20 | 0 | Secondary text, descriptions |
| labelLarge | Bricolage | 600 | 14/18 | 0.1 | Buttons, chips, tabs |
| labelMedium | Bricolage | 500 | 12/16 | 0.2 | Metadata, captions, badges |

Rules: max 3 type roles per component. Secondary text = onSurfaceVariant, never smaller
than labelMedium. Captions under photos: max 2 lines, ellipsis, FIXED height reserved for 2 lines
so a 1-line caption doesn't make its tile shorter than its neighbour.

## Spacing (4dp base; only these)

`Space.xxs 4, xs 8, s 12, m 16, l 24, xl 32, xxl 48`.
- Screen horizontal margin: 20dp (Space.Gutter) everywhere, no exceptions.
- Section rhythm: 32dp above a section header, 12dp header-to-content.
- Inside a group: 8dp between related items, 12dp between tiles in a carousel, 2dp grid gaps.
- Rows: min height 56dp (single line), 72dp (two line); leading thumb 48dp; touch targets >= 48dp.

## Shape (one radius system)

- Photo tiles in dense grids: 2dp. Photo cards/carousel tiles: 16dp. Panels/sheets: 24dp top.
- Interactive controls (buttons, chips, tab bar, segmented, search field): full pill.
- Thumbnails in rows: 10dp. Nothing else.

## Layout stability rules (the owner's main complaint)

- Fixed aspect ratios for every photo slot (grid 1:1, carousel 4:5, hero 4:5 or 16:10); never
  wrap-content images.
- Carousels: fixed item width per carousel (e.g. 164dp), fixed caption block height.
- Counts, sizes, progress use tabular numerals and a reserved width.
- Buttons: fixed heights (Large 52dp, Medium 44dp, Small 36dp), labels single line, never wrap.
- Loading states are skeletons with the final geometry; content swaps in without moving.
- Section headers: one component (`SectionHeader(title, count?, action?)`), 1 line, count in
  labelLarge onSurfaceVariant, action as a text button aligned to the baseline.
- No ad-hoc `Spacer(Modifier.height(x.dp))` with values off the scale.

## Components (ui/design/*.kt) every screen uses

GlassTopBar (large title collapsing to small on scroll; glass appears only after content scrolls
under it), GlassTabBar (floating pill, 4 destinations, sliding selected pill), GlassActionBar
(bottom floating bar for primary actions / selection mode), GlassSheet (ModalBottomSheet with glass
container), SelectsButton (Primary filled accent, Secondary tonal grey, Tertiary text; L/M/S),
Chip (filter chip, pill), SegmentedControl (pill, 2-4 options, sliding thumb), SectionHeader,
ListRow (leading thumb/icon, title, subtitle, trailing), PhotoTile (aspect, radius, optional badge
slot top-start, selection ring), Carousel (fixed width items, snap), Badge (small pill:
Keeping / Going / reason), EmptyState (icon, title, body, one action), Skeletons.

Icons: outlined Material Symbols (`Icons.Outlined`, one family, 24 / 20 in dense spots). Tab icons
outlined when unselected, filled only when selected. No icon discs on list rows.

## Review rules from round 1 (binding for every screen)

1. ONE floating glass element at the bottom, ever. A screen with a primary action (GlassActionBar)
   hides the tab bar (tab bar hides on pushed/detail screens that own an action; it reappears on
   the tab roots). Never action bar stacked on tab bar.
2. Tab bar is compact: 64dp tall pill, 22dp icons, labelMedium labels; selected indicator is a
   accent tint pill (12% dark / 7% light), accent on the selected icon+label.
3. Accent is never used for numbers, heroes or decoration. Big numbers use onSurface. Green only means
   good / keep (Keeping badges, done confirmations).
4. Per-item actions on photo tiles are a 32dp glass circle icon button on the tile (top-end),
   never a full-width button under every tile. Captions: 2 lines reserved, labelMedium.
5. Subtitles must fit in one line at 1.0 font scale on a 411dp phone: rewrite copy shorter rather
   than ellipsize. Ellipsis is a last resort for user content (names), never for our own copy.
6. Large title sits 16dp below the status bar inset (no extra empty band); top bar row is 56dp.
7. No decorative icons next to stats (no piggy banks, no check marks on static lines).
8. Max one horizontally scrolling carousel visible per viewport where possible; secondary sets
   (coverage, bursts) use compact rows or 2-column grids instead of another carousel.
9. Dividers: none between list rows; group with spacing. Lists of settings use grouped inset
   sections (surfaceContainerLow, 16dp radius) like iOS/X settings.

## Motion

Standard easing `CubicBezier(0.2, 0, 0, 1)`, 250ms; emphasized decel for enter 400ms.
Shared-element photo transitions grid -> viewer. Tab pill spring (dampingRatio 0.75, stiffness 400).
Press feedback: scale 0.97 on cards/buttons. Respect system "Remove animations" through one gate
(`motion(spec)` in `ui/design/Glass.kt`).

## Finish review (2026-12-11, binding)

10. Sheets are 100% opaque surfaceContainer; nothing behind a sheet shows through.
11. Page intros fit one line at 411dp / 1.0x; if one must wrap it is balanced (no orphan).
12. Navigating rows share one trailing shape: a fixed-width tabular value column + chevron; the
    row is the tap target (no Review pill). Each kind has its own icon; no icon discs on rows.
13. Actions are never drawn as a segmented control: they go in the GlassActionBar. The Viewer uses
    the floating action bar pill too (Keep = Primary, Reject = Secondary), never a slab.
14. Loading uses skeletons in final geometry; one tile style per set (Search places: one 1:1 cover,
    name, count).
15. Trip hero: a short steep scrim over the bottom quarter only; light mode uses a dark text scrim
    with a white title so the photo keeps its colour (no white fog). Hero title 48/50, -1.2.
16. One header pattern for every pushed screen: back row, large title 4dp under it, collapsing
    into the centred small title by a scroll-driven translate + scale; glass fades in as content
    passes under. Exception: full-screen media (Viewer, Taste, Review, Burst) start collapsed.
17. Motion: action bar / tab bar swap on a spring (damping 0.8); hero parallax 0.5x and pull grow;
    Going tiles spring to alpha 0.6 + saturation 0.2 with a haptic tick; the clear total counts
    down; Keep / Add to Best tick the haptics.
18. Editorial counts (Funnel, headline size, tabular, muted) where the number matters: Best of the
    trip, Close calls, Clutter, a pile's photos.
19. People: four faces to a row at 72dp, names one line. Clean up clutter: two-column photo-led
    cards; Free up space stays a compact list.
20. Back: every exitable mode has a BackHandler; predictive back is enabled in the manifest.
