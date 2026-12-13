---
name: Selects for Android
description: A photo-first culling and clean-up app whose chrome floats over the photos as glass.
colors:
  accent: "#F5CF68"
  accent-text-dark: "#F5CF68"
  accent-text-light: "#856600"
  link-fill: "#7AA7FF"
  link-dark: "#7AA7FF"
  link-light: "#2F63D6"
  good-fill: "#78DF93"
  good-dark: "#78DF93"
  good-light: "#1A7A3E"
  bad-fill: "#FF7C78"
  bad-dark: "#FF7C78"
  bad-light: "#C8322E"
  ink-on-fill: "#17140A"
  accent-container-dark: "#3A3118"
  accent-container-light: "#FBEFCB"
  ink-dark: "#F4F4F5"
  ink-light: "#0B0B0C"
  ink-muted-dark: "#A1A1AA"
  ink-muted-light: "#5F5F66"
  canvas-dark: "#0B0B0C"
  canvas-light: "#FFFFFF"
  panel-low-dark: "#131315"
  panel-low-light: "#F6F6F7"
  panel-dark: "#18181B"
  panel-light: "#F0F0F2"
  panel-high-dark: "#1F1F23"
  panel-high-light: "#E9E9EC"
  panel-highest-dark: "#27272B"
  panel-highest-light: "#E1E1E5"
  outline-dark: "#3F3F46"
  outline-light: "#C4C4CA"
  photo-scrim: "#8C000000"
typography:
  heroTitle:
    fontFamily: "Funnel Display"
    fontSize: "48sp"
    fontWeight: 700
    lineHeight: "50sp"
    letterSpacing: "-1.2sp"
  displayLarge:
    fontFamily: "Funnel Display"
    fontSize: "40sp"
    fontWeight: 700
    lineHeight: "44sp"
    letterSpacing: "-0.8sp"
  headlineMedium:
    fontFamily: "Funnel Display"
    fontSize: "28sp"
    fontWeight: 700
    lineHeight: "32sp"
    letterSpacing: "-0.4sp"
  editorialCount:
    fontFamily: "Funnel Display"
    fontSize: "28sp"
    fontWeight: 700
    lineHeight: "32sp"
    letterSpacing: "-0.4sp"
    fontFeature: "tnum"
  titleLarge:
    fontFamily: "Funnel Display"
    fontSize: "20sp"
    fontWeight: 600
    lineHeight: "24sp"
    letterSpacing: "-0.2sp"
  titleMedium:
    fontFamily: "Bricolage Grotesque"
    fontSize: "16sp"
    fontWeight: 600
    lineHeight: "20sp"
    letterSpacing: "0sp"
  bodyLarge:
    fontFamily: "Bricolage Grotesque"
    fontSize: "16sp"
    fontWeight: 400
    lineHeight: "22sp"
    letterSpacing: "0sp"
  bodyMedium:
    fontFamily: "Bricolage Grotesque"
    fontSize: "14sp"
    fontWeight: 400
    lineHeight: "20sp"
    letterSpacing: "0sp"
  labelLarge:
    fontFamily: "Bricolage Grotesque"
    fontSize: "14sp"
    fontWeight: 600
    lineHeight: "18sp"
    letterSpacing: "0.1sp"
    fontFeature: "tnum"
  labelMedium:
    fontFamily: "Bricolage Grotesque"
    fontSize: "12sp"
    fontWeight: 500
    lineHeight: "16sp"
    letterSpacing: "0.2sp"
    fontFeature: "tnum"
rounded:
  tile: "2dp"
  thumb: "10dp"
  card: "16dp"
  sheet: "24dp"
  pill: "999dp"
spacing:
  xxs: "4dp"
  xs: "8dp"
  s: "12dp"
  m: "16dp"
  l: "24dp"
  xl: "32dp"
  xxl: "48dp"
  gutter: "20dp"
  grid: "2dp"
components:
  button-primary:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.ink-on-fill}"
    typography: "{typography.labelLarge}"
    rounded: "{rounded.pill}"
    height: "44dp"
    padding: "0 20dp"
  button-primary-large:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.ink-on-fill}"
    typography: "{typography.titleMedium}"
    rounded: "{rounded.pill}"
    height: "52dp"
    padding: "0 24dp"
  button-secondary:
    backgroundColor: "{colors.panel-highest-light}"
    textColor: "{colors.ink-light}"
    typography: "{typography.labelLarge}"
    rounded: "{rounded.pill}"
    height: "44dp"
    padding: "0 20dp"
  button-tertiary:
    textColor: "{colors.accent-text-light}"
    typography: "{typography.labelLarge}"
    rounded: "{rounded.pill}"
    height: "36dp"
    padding: "0 12dp"
  button-link:
    textColor: "{colors.link-light}"
    typography: "{typography.labelLarge}"
    rounded: "{rounded.pill}"
    height: "36dp"
    padding: "0 12dp"
  chip:
    backgroundColor: "{colors.panel-high-light}"
    textColor: "{colors.ink-light}"
    typography: "{typography.labelLarge}"
    rounded: "{rounded.pill}"
    height: "36dp"
    padding: "0 16dp"
  chip-selected:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.ink-on-fill}"
  search-field:
    backgroundColor: "{colors.panel-high-light}"
    textColor: "{colors.ink-light}"
    typography: "{typography.bodyLarge}"
    rounded: "{rounded.pill}"
    height: "44dp"
  section-header:
    textColor: "{colors.ink-light}"
    typography: "{typography.titleLarge}"
    height: "48dp"
    padding: "0 20dp"
  list-row:
    textColor: "{colors.ink-light}"
    typography: "{typography.titleMedium}"
    height: "56dp"
    padding: "8dp 20dp"
  inset-group:
    backgroundColor: "{colors.panel-low-light}"
    rounded: "{rounded.card}"
  tab-bar:
    rounded: "{rounded.pill}"
    height: "64dp"
  action-bar:
    rounded: "{rounded.pill}"
    height: "64dp"
    padding: "6dp"
  top-bar:
    typography: "{typography.titleLarge}"
    height: "56dp"
  tile-check:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.ink-on-fill}"
    rounded: "{rounded.pill}"
    size: "32dp"
  tile-check-going:
    backgroundColor: "{colors.bad-fill}"
    textColor: "{colors.ink-on-fill}"
  tile-caption:
    textColor: "{colors.ink-muted-light}"
    typography: "{typography.labelMedium}"
    height: "32dp"
  badge:
    backgroundColor: "{colors.photo-scrim}"
    textColor: "{colors.canvas-light}"
    typography: "{typography.labelMedium}"
    rounded: "{rounded.pill}"
    height: "20dp"
    padding: "2dp 8dp"
---

# Design System: Selects for Android

The shipped system lives in code: tokens in `app/src/main/java/app/selects/mobile/ui/Theme.kt`
(`Space`, `Corners`, `Motion`, `Selects.type`, `Selects.colors`, `Selects.glass`) and every
component in `ui/design/*.kt`. This file describes what ships. The decision record and review rules
behind it are in `docs/design/glass-system.md`.

## Overview

**Creative North Star: "The Lightbox"**

The photos are the page. Everything the owner reads or taps either sits quietly on a plain canvas
(titles, rows, captions in greys) or floats above the photos as one thin layer of frosted glass
(the tab bar, the top bar once content scrolls under it, the action bar, sheets, the viewer's
chrome). Controls are monochrome: white on black in dark, black on white in light. Colour appears
only where it means something: green says "good, keeping"; red says "bad, going to the trash"; a
small spot of logo yellow marks what is new or singled out.

The app follows the phone's light or dark setting, and both themes are first-class: the same roles,
the same contrast, tuned separately. Layout never moves under the owner's thumb. Photo slots have
fixed aspects, captions reserve two lines, counts use tabular digits, buttons have fixed heights,
and skeletons hold the final geometry until content swaps in.

The system rejects: a warm or tinted neutral palette, colour-coded categories, decorative icons next
to stats, glass on content, stacked floating bars, and our own copy that needs an ellipsis.

**Key Characteristics:**
- Monochrome controls on monochrome greys; green good, red bad, a rare spot of yellow.
- Two typefaces: Funnel Display for titles, Bricolage Grotesque for everything read.
- Glass only on the floating layer, and one floating element at the bottom, ever.
- A 20dp gutter everywhere; 32dp above a section, 12dp under its header.
- Fixed geometry: nothing changes size when it loads, ticks, or counts.

## Colors

A cool, near-neutral grey ramp per theme, one accent, one alarm. Screens use Material roles
(`MaterialTheme.colorScheme.*`) and `Selects.colors.*`, never hex.

### Colour jobs
Green and red fills are the logo colour itself with ink #17140A on it, in both themes. As text on the
canvas, dark uses the logo colour; light uses a deepened colour of the same hue (>= 4.5:1 on
#FFFFFF, #F6F6F7 and #F0F0F2; AccentContrastTest checks every pairing).
- **Accent, monochrome** (#F4F4F5 dark / #131315 light; `Selects.accent.fill` / `.text`, Material
  `primary`): Primary buttons, the Switch's on track, a selected chip, ticks and selection rings,
  focus, the active tab and its pill (12% white / 7% black), Tertiary text buttons.
- **Link, silver** (#C9C9CF dark / #3F3F46 light; `Selects.colors.link`, `secondary`): text links
  that navigate or reveal ("See all", "Go through"), "Your pick". Info badges are paper with ink.
- **Yellow, a spot** (#F5CF68; `Selects.colors.spot`): a small mark on something new or singled out
  (an update waiting, the selected journey's line on the trip map). Never text, never a button.
- **Green, good** (#78DF93; text #78DF93 / #1A7A3E; `Selects.colors.keep` / `.success`,
  `tertiary`): "Keeping" badges, the kept mark, a done confirmation.
- **Red, bad** (#FF7C78; text #FF7C78 / #C8322E; `Selects.colors.going`, `error`): "Going"
  badges, the Going tile check, failures, destructive text.
- **Badges** have one recipe: a solid fill with ink (Keep green, Going red, Info paper), or the
  photo scrim with white, or grey with ink.

### Neutral
- **Ink** (#0B0B0C light, #F4F4F5 dark; `onSurface`): titles, row titles, big numbers.
- **Muted Ink** (#5F5F66 / #A1A1AA; `onSurfaceVariant`): subtitles, captions, counts, meta.
- **Canvas** (#FFFFFF / #0B0B0C; `background`, `surface`): every screen.
- **Panel Low** (#F6F6F7 / #131315; `surfaceContainerLow`): inset groups (settings-style panels).
- **Panel** (#F0F0F2 / #18181B; `surfaceContainer`): bottom sheets (fully opaque), and the solid
  glass fallback (at 96%).
- **Panel High** (#E9E9EC / #1F1F23; `surfaceContainerHigh`): chips, search field, segmented track,
  skeletons, photo placeholders, the empty state's icon disc.
- **Panel Highest** (#E1E1E5 / #27272B; `surfaceContainerHighest`): secondary buttons, neutral
  badges, the selected tab pill.
- **Outline** (#C4C4CA / #3F3F46) and **Outline Variant** (#E4E4E7 / #26262A): hairlines and
  progress tracks only.

### Photo scrim
- **Photo Scrim** (black at 55%; `Selects.colors.photoScrim`) with white `onPhoto`: anything
  drawn on a photo (badges, captions over images, the off state of a tile check).

### Named Rules
**The Colour Jobs Rule.** Controls, selection and links are monochrome. Green = good / keep. Red = bad / going. One colour per control: a control
never mixes two. None of them on numbers, heroes, icons beside stats, or decoration.

**The Flat Rule.** Every colour surface is one flat colour: no gradient, sheen, rim highlight or
coloured shadow.

**The Going Rule.** Red means "this goes to the trash" (or failed) and nothing else. A photo shows
it once: the filled red tile check with an ink X, no extra "Going" pill.

**The Roles Rule.** No screen writes a hex colour. The only literals outside `Theme.kt` are the
viewer's black lightbox canvas, the Instagram export's blurred backdrop, and the light segmented
thumb's 10% shadow.

## Typography

**Display Font:** Funnel Display (variable; 600 and 700 used). Tight, confident titles.
**Text Font:** Bricolage Grotesque (variable, optical size 14). Warm, legible text and labels.

Eight roles plus two tokens for special moments, nothing else (`Selects.type.*`; Material's other
slots are collapsed onto the eight).
Every role locks its line: fixed `lineHeight`, `LineHeightStyle(Center, Trim.None)`, no font
padding, so text never shifts its box. Labels use tabular digits.

### Hierarchy
- **heroTitle** (Funnel 700, 48/50, -1.2): a trip's name over its hero photo. Nowhere else.
- **editorialCount** (Funnel 700, 28/32, -0.4, tnum, onSurfaceVariant): the big count beside a section
  title where the number is the point (Best of the trip 5, Close calls 4, Clutter 14, a pile's
  Photos / Sets). Set by `SectionHeader(editorial = true)`, never freehand.
- **displayLarge** (Funnel 700, 40/44, -0.8): one hero title per screen at most (a trip's name).
- **headlineMedium** (Funnel 700, 28/32, -0.4): the large title at the top of a list; collapses to
  titleLarge in the top bar on scroll.
- **titleLarge** (Funnel 600, 20/24, -0.2): section headers, top-bar titles, sheet titles.
- **titleMedium** (Bricolage 600, 16/20): row titles, card titles, Large button labels.
- **bodyLarge** (Bricolage 400, 16/22): body text, search input.
- **bodyMedium** (Bricolage 400, 14/20): secondary text, page intros, descriptions.
- **labelLarge** (Bricolage 600, 14/18, tnum): buttons, chips, tabs, section counts, row values.
- **labelMedium** (Bricolage 500, 12/16, tnum): captions, badges, metadata, tab labels.

### Named Rules
**The Three Roles Rule.** A component uses at most three type roles. Secondary text is
onSurfaceVariant and never smaller than labelMedium.

**The No Ellipsis For Our Words Rule.** Our own subtitles fit one line at 1.0 font scale on a
411dp phone; captions fit two lines under a third-width tile ("2 s later", "4% detail"). Rewrite
copy shorter. Ellipsis is only for user content (names, folders).

**The One Line Intro Rule.** A page intro (`PageIntro` / `intro(...)`) is one line at 1.0 font scale
on a 411dp phone: about 50 characters ("Same file, byte for byte. One copy always stays."). When it
wraps anyway (a larger font, a long name in it) `PageIntro` balances the lines (`LineBreak.Heading`,
no hyphens), so no word is ever left alone on the last line.

## Layout

- **Gutter:** 20dp (`Space.Gutter`) on every screen, no exceptions. Inside a gutter-inset grid,
  full-span items use `Modifier.bleed()` so components keep their own gutter.
- **Scale:** 4, 8, 12, 16, 24, 32, 48dp (`Space.xxs` to `Space.xxl`). No other spacing values.
- **Section rhythm:** 32dp above a section header (`Space.Section`), 12dp from header to content
  (`Space.HeaderGap`). The first header under a title or hero may use 24dp or 12dp (`top = ...`).
- **Groups:** 8dp between related items, 12dp between carousel tiles, 2dp grid gaps (`Space.Grid`).
- **Rows:** min 56dp single line, 72dp two line; 48dp leading thumb or icon; 48dp touch targets.
- **Top of a screen:** one pattern. The large title sits in the 56dp top-bar row, beside Back on a
  pushed page (`GlassScaffold(largeTitle = true)`), and shrinks in place on scroll (see Motion). A
  title too long for the row is set smaller, never cut. Under it comes what the page holds
  (`PageHead`): the figure at display size and one short, plain statement (what is counted, what is kept). Rows in Clean up show how many, never sizes. Then one line of
  controls (`ToolRow`: order on the left, the action for everything on the right), then the content.
  No section header repeats the page's title or its count.
- **The media exception:** full-screen media screens (Viewer, Taste, Review, Burst) start
  collapsed: no large title, the small title centred in the bar from the first frame. This is the
  only exception to the large-title pattern.
- **Bottom of a screen:** content clears the floating bar plus 24dp.
- **Photo slots:** fixed aspects only: grid 1:1, carousel 4:5, hero 4:5 or 16:10.
- **Carousels:** fixed item width (`CarouselWidth.Large` 164dp, `Medium` 140dp), at most one per
  viewport; secondary sets use rows or two-column grids.

## Elevation & Depth

Content is flat: no shadows on cards, rows or photos; depth comes from tonal panels
(surfaceContainerLow to Highest). Only the floating layer lifts, and it lifts as glass.

**Glass material** (`Modifier.glass`, `Selects.glass`, via haze): 24dp blur, tint #FBFBFC at 72%
(light) or #101114 at 62% (dark), noise 0.03 / 0.04, a 1px hairline (black 8% / white 10%) with a
top highlight (white 60% / 6%).

**Shadow Vocabulary:**
- **Floating** (y 8dp, blur 24dp, black 10% light / 22% dark): tab bar, action bar, floating
  buttons.
- **Segmented thumb** (y 1dp, blur 4dp, black 10%, light theme only): the sliding thumb.

### Named Rules
**The Floating Layer Rule.** Glass only on the tab bar, the top bar after content scrolls under it,
the action bar, sheets, the selection bar and the viewer chrome. Never on content.

**The One Bottom Element Rule.** A screen with a `GlassActionBar` hides the tab bar
(`GlassScaffold` does it). Never an action bar stacked on the tab bar, never glass on glass.

**The Solid Fallback Rule.** Below API 31, or with Settings > Reduce transparency, glass renders as
solid surfaceContainer at 96%. Sheets are fully opaque surfaceContainer with the glass hairline:
they live in their own window where nothing can be blurred, and nothing behind may show through.

## Shapes

- **Tile** (2dp): photos in dense grids.
- **Thumb** (10dp): thumbnails in rows, the viewer strip.
- **Card** (16dp): photo cards, carousel tiles, collages, inset groups, skeletons.
- **Sheet** (24dp top corners): bottom sheets.
- **Pill** (full): every control (buttons, chips, segmented, search field, tab bar, action bar,
  tile checks, badges, avatars).

Nothing else: no `RoundedCornerShape(...)` outside `Corners`.

## Components

All in `ui/design/`. Use these; do not build private copies in a screen.

**Chrome** (`Chrome.kt`, `TabBar.kt`)
- **GlassScaffold:** every screen. Content is the blur source; bars float. Pass `largeTitle`,
  `contentUnderTopBar` (heroes) or `actionBar` (hides the tab bar).
- **GlassTopBar:** 56dp row, one pattern for every screen. When the content starts with a
  `LargeTitle` inside a `GlassScaffold`, the bar owns that title (`TitleCollapse`): the list item
  only holds its place, and the bar draws the one visible title and transforms it with the scroll
  (rides up, pins on the row's centre line, scales 28 to 20sp, slides from the gutter to centre),
  while the glass fades in over 16dp as content passes under the row. Media screens with no large
  title use `scrolledUnder` / `showTitle` as before. Buttons are `TopBarAction` (48dp, glass disc
  over photos).
- **PushedPage:** a pushed page that is one list: top bar with Back, `LargeTitle`, content, optional
  action bar. Start with this before hand-assembling a scaffold.
- **PageHead / `head(figure, text)`:** what a page holds, in numericDisplay, with a bodyMedium
  sentence. A page with nothing to count uses `intro`.
- **ToolRow / MenuChip:** the line of controls under the head; a MenuChip holds one choice of a few.
- **LargeTitle / PageIntro / `intro(text)`:** the headlineMedium title and its one or two lines of
  bodyMedium explanation.
- **GlassTabBar / GlassTabHost:** 64dp floating pill, 4 destinations, 22dp icons, labelMedium
  labels, a tonal selected pill that slides with a spring (the one liquid moment).
- **GlassActionBar / SummaryActionBar / CountingActionBar / ActionSummary:** the bottom floating bar
  (64dp, 6dp inner padding, Large buttons). `SummaryActionBar` = what will happen (tabular title +
  one detail line) plus one Large button; use it for every "clear / convert / restore" page.
  `CountingActionBar` carries a size that counts down as cleared photos leave. Actions are always
  this bar, never a segmented control (Taste's Both / Neither / Skip: two Secondary, Skip
  Tertiary). The Viewer's Keep (Primary) / Reject (Secondary) sit in it too, with the filmstrip in
  its own slim glass pill above.
- **GlassSheet / SheetText / SheetButtons:** Material bottom sheet, opaque surfaceContainer with the
  glass hairline, titleLarge title, body on the gutter, two equal Large answers (grey way out,
  accent confirm).

**Controls** (`Buttons.kt`, `Controls.kt`)
- **SelectsButton:** Primary (solid accent, one per screen), Secondary (grey), Tertiary
  (ink text: acts here), Link (silver text: goes somewhere), Quiet (ink text). Sizes L
  52dp / M 44dp / S 36dp, labels one line. A Tertiary button that ends or starts a line uses
  `flush = Flush.End / Flush.Start` so its text, not its padding, sits on the gutter.
- **SelectsIconButton:** 48dp round icon button; 52dp beside Large buttons in an action bar.
- **Chip / ChipRow:** 36dp filter pills, selected = solid accent; the row scrolls on the gutter.
- **SegmentedControl:** 36dp pill, 2-4 options, sliding thumb.
- **SearchField:** 44dp pill field with a reserved clear slot.
- **Badge:** small labelMedium pill: `OnPhoto` (scrim), `Keep` (green), `Going` (red), `Info`
  (paper), `Neutral` (grey); coloured ones are solid fill + ink.

**Lists** (`Lists.kt`)
- **SectionHeader(title, count?, meta?, action?):** one line, 48dp, count in labelLarge muted, text
  action ending on the gutter.
- **ListRow:** leading `RowThumb` (48dp photo) or `RowIcon` (a plain 24dp outlined icon in
  onSurfaceVariant on the gutter, no disc), title, one-line subtitle, then one trailing shape for
  every navigating row: `value` (a fixed 72dp tabular column, end-aligned; "" keeps the column
  empty) and the chevron. The row is the tap target; no buttons inside a navigating row.
  `trailing` is only for a control (switch, checkbox). Each kind gets its own icon (RAW copies and
  Old RAW files differ).
- **InsetGroup / InsetControl:** grouped settings-style panel (surfaceContainerLow, 16dp), rows
  inside with no dividers; `InsetControl` for a titled non-row control (a segmented choice).
- **`Modifier.bleed()`:** a full-span grid item reaching the screen edges.

**Photos** (`Photos.kt`)
- **PhotoTile:** a photo in a fixed-aspect slot with badge slot (top-start), overlay, selection
  ring, dimmed state, press scale on cards, and `going`: a tile marked to go springs to alpha 0.6
  and saturation 0.2, and springs back when unmarked.
- **CoverCard / `cardRows(...)`:** photo-led cards two to a row: a square cover (a 2x2 mosaic),
  a one-line title, one line of detail. Clean up's clutter kinds use these; compact lists (Free up
  space) stay rows.
- **TileCheck:** the per-photo on/off, 32dp at top-end in a 48dp target. Off: white ring on scrim.
  On: accent disc with a tick (`CheckTone.Choose`) or red disc with an ink X (`CheckTone.Going`). Each toggle ticks the haptics.
- **TileAction:** a one-shot per-photo action ("Add to Best"), 32dp frosted circle.
- **SelectionMark:** the 24dp accent tick on a selected item (not tappable).
- **TileCaption:** labelMedium muted caption under a tile, 8dp below, always two lines tall.
- **`tileRows(...)`:** photos in rows of N inside a LazyColumn (2dp dense, 8dp when captioned).
- **Carousel:** fixed-width items, 12dp gaps, snaps to item start.

**States** (`States.kt`)
- **EmptyState:** icon disc, title, one line of body, one Secondary action, left on the gutter.
- **SkeletonBlock / SkeletonLine / SkeletonCarousel:** final geometry, a quiet pulse (still when
  animations are off).

**Motion** (`Motion`, and `motion(spec)` / `swapSpring()` / `rememberReducedMotion()` in
`Glass.kt`, the single gate: everything snaps when the phone's "Remove animations" is on):
- Standard easing (0.2, 0, 0, 1) at 250ms; emphasized decelerate 400ms to enter; press 0.97.
- Large title collapse: a scroll-driven translate + scale into the bar (not a fade).
- Trip hero: the photo moves at 0.5x the scroll (parallax) and grows slightly on a pull at the top.
- Action bar and tab bar swap on one spring (damping 0.8), slide + fade.
- Grid to viewer: the photo is a shared element (`Modifier.sharedPhoto`, SharedTransitionLayout in
  the navigation host).
- The signature moment: marking a tile Going springs it to dimmed + desaturated with a haptic
  tick; the action bar's size counts down (tabular) as cleared photos leave. Keep and Add to Best
  tick the haptics too.

**Icons:** outlined Material Symbols (`Icons.Outlined.*`, `Icons.AutoMirrored.Outlined.*`), one
family. Tab icons are outlined when unselected and filled only on the active tab. Filled glyphs are
kept only where fill is the meaning (a play badge on a video, the star on a pick).

**Back:** every mode that can be exited has a `BackHandler` (selection, a filter, an open reveal,
picking, a typed query), so system and predictive back leave the mode before the screen. Predictive
back is on (`android:enableOnBackInvokedCallback="true"`); sheets close on back natively.

## Do's and Don'ts

### Do:
- **Do** build every screen from `GlassScaffold` and the components above; add a missing piece to
  `ui/design` with a doc comment rather than a private helper in a screen.
- **Do** use roles and tokens: `MaterialTheme.colorScheme.*`, `Selects.colors.*`, `Selects.type.*`,
  `Space.*`, `Corners.*`, `Motion.*`.
- **Do** keep the 20dp gutter, 32dp above sections and 12dp under their headers.
- **Do** give every photo slot a fixed aspect, every caption two reserved lines, every count
  tabular digits and every button a fixed height.
- **Do** show a tile's state once: a `TileCheck` (accent tick or red X, the Going tile also dimmed
  and desaturated), plus "Keeping" only on a keeper.
- **Do** keep technical detail (hosts, exceptions) in Advanced; elsewhere say what happened in
  plain words ("Couldn't download models. Check your connection.").
- **Do** check both themes and 1.3x font scale in the screenshot tests.

### Don't:
- **Don't** write a hex colour, `.sp` size, `FontWeight`, `RoundedCornerShape` or off-scale dp
  spacing in a screen.
- **Don't** put glass on content, stack an action bar on the tab bar, or show glass on glass.
- **Don't** use any of the four colours for numbers, heroes or decoration, colour-code categories,
  or draw a gradient, gloss or coloured shadow.
- **Don't** put a full-width button under every tile; use a `TileAction` or `TileCheck`.
- **Don't** add decorative icons beside stats, or dividers between list rows.
- **Don't** let our own copy ellipsize; rewrite it shorter.
- **Don't** let a photo load as a dark block in light mode: placeholders are the slot's own surface
  (only the viewer's lightbox is black).
- **Don't** nudge a single text button with `offset`/`translationX` to line its text up; use
  `flush`. (A row of several text buttons is shifted once, as a row, by `-Space.s`.)
