package app.selects.mobile.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.selects.mobile.R

/*
 * Selects glass system (docs/design/glass-system.md). Monochrome greys in light and dark plus the
 * logo's colours where they mean something: green = good / keep, red = bad / going. Buttons,
 * selection and links are ink on paper (white on black in dark). Logo yellow marks only what is
 * new or singled out: an update waiting, the journey traced on the trip map.
 * Screens use roles and these tokens only: no hand-picked sizes, colours, radii or paddings.
 */

// ---- Colour ------------------------------------------------------------------------------------

/**
 * The Selects logo's four colours, flat (docs/design/glass-system.md, "Colour jobs"): green = good /
 * keep, red = bad / going, yellow = a small mark on something new or singled out. Blue is only in
 * the logo. Never a gradient, gloss or coloured shadow.
 */
object Logo {
    val Yellow = Color(0xFFF5CF68)
    val Blue = Color(0xFF7AA7FF)
    val Green = Color(0xFF78DF93)
    val Red = Color(0xFFFF7C78)
    /** Ink on any logo-colour fill, in both themes. */
    val Ink = Color(0xFF17140A)
}

/**
 * Each logo colour deepened for TEXT on the light theme: same hue, >= 4.5:1 on white and on the
 * panels (#F6F6F7, #F0F0F2). The dark theme uses the logo colours themselves as text.
 */
internal object Deep {
    val Yellow = Color(0xFF856600)
    val Green = Color(0xFF1A7A3E)
    val Red = Color(0xFFC8322E)
}

/** The monochrome accent: near-white in dark, near-black in light, and what sits on it. */
internal object Mono {
    val Paper = Color(0xFFF4F4F5)
    val Ink = Color(0xFF131315)
    val Silver = Color(0xFFC9C9CF)
    val Graphite = Color(0xFF3F3F46)
}

/*
 * Material roles. primary is the monochrome accent; secondary = silver / graphite, tertiary = green
 * (good), error = red (bad).
 */
internal val DarkScheme =
    darkColorScheme(
        primary = Mono.Paper,
        onPrimary = Mono.Ink,
        primaryContainer = Color(0xFF2E2E33),
        onPrimaryContainer = Mono.Paper,
        secondary = Mono.Silver,
        onSecondary = Mono.Ink,
        secondaryContainer = Color(0xFF27272B),
        onSecondaryContainer = Mono.Paper,
        tertiary = Logo.Green,
        onTertiary = Logo.Ink,
        tertiaryContainer = Color(0xFF15301F),
        onTertiaryContainer = Color(0xFFCDF3D6),
        background = Color(0xFF0B0B0C),
        onBackground = Color(0xFFF4F4F5),
        surface = Color(0xFF0B0B0C),
        onSurface = Color(0xFFF4F4F5),
        surfaceVariant = Color(0xFF1F1F23),
        onSurfaceVariant = Color(0xFFA1A1AA),
        surfaceTint = Color(0xFF0B0B0C),
        surfaceBright = Color(0xFF27272B),
        surfaceDim = Color(0xFF0B0B0C),
        surfaceContainerLowest = Color(0xFF070708),
        surfaceContainerLow = Color(0xFF131315),
        surfaceContainer = Color(0xFF18181B),
        surfaceContainerHigh = Color(0xFF1F1F23),
        surfaceContainerHighest = Color(0xFF27272B),
        outline = Color(0xFF3F3F46),
        outlineVariant = Color(0xFF26262A),
        error = Logo.Red,
        onError = Logo.Ink,
        errorContainer = Color(0xFF3A1716),
        onErrorContainer = Color(0xFFFFDAD7),
        inverseSurface = Color(0xFFF4F4F5),
        inverseOnSurface = Color(0xFF0B0B0C),
        inversePrimary = Mono.Ink,
        scrim = Color(0xFF000000),
    )

internal val LightScheme =
    lightColorScheme(
        primary = Mono.Ink,
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFE1E1E5),
        onPrimaryContainer = Mono.Ink,
        secondary = Mono.Graphite,
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFE9E9EC),
        onSecondaryContainer = Mono.Ink,
        tertiary = Deep.Green,
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFD9F2E0),
        onTertiaryContainer = Color(0xFF0B3A1A),
        background = Color(0xFFFFFFFF),
        onBackground = Color(0xFF0B0B0C),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF0B0B0C),
        surfaceVariant = Color(0xFFE9E9EC),
        onSurfaceVariant = Color(0xFF5F5F66),
        surfaceTint = Color(0xFFFFFFFF),
        surfaceBright = Color(0xFFFFFFFF),
        surfaceDim = Color(0xFFE1E1E5),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF6F6F7),
        surfaceContainer = Color(0xFFF0F0F2),
        surfaceContainerHigh = Color(0xFFE9E9EC),
        surfaceContainerHighest = Color(0xFFE1E1E5),
        outline = Color(0xFFC4C4CA),
        outlineVariant = Color(0xFFE4E4E7),
        error = Deep.Red,
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFE2DE),
        onErrorContainer = Color(0xFF5C0F08),
        inverseSurface = Color(0xFF18181B),
        inverseOnSurface = Color(0xFFF4F4F5),
        inversePrimary = Mono.Paper,
        scrim = Color(0xFF000000),
    )

/**
 * The jobs beyond Material's roles. Fills are the logo colours with [Logo.Ink] on top in both
 * themes; the `*Text` colours are for text and icons on the canvas (logo colour in dark, deepened
 * in light).
 */
@Immutable
data class SelectsColors(
    /** Green fill: a "Keeping" badge, a keeper mark. */
    val keep: Color,
    val onKeep: Color,
    /** Red fill: a "Going" badge, the Going tile check. */
    val going: Color,
    val onGoing: Color,
    /** Green as text: a just-finished action, a healthy value. */
    val success: Color,
    /** Text that goes somewhere ("See all", "Show all") and info marks ("Your pick"): silver. */
    val link: Color,
    /** An info badge ("Camera's pick"): paper with ink, so it reads on any photo. */
    val info: Color,
    val onInfo: Color,
    /** The one spot of logo yellow: something new or singled out. Never text, never a button. */
    val spot: Color = Logo.Yellow,
    /** Scrim behind text drawn on photos (badges, captions over images). Same in both themes. */
    val photoScrim: Color = Color(0x8C000000),
    val onPhoto: Color = Color.White,
)

internal fun selectsColors(dark: Boolean) =
    SelectsColors(
        keep = Logo.Green,
        onKeep = Logo.Ink,
        going = Logo.Red,
        onGoing = Logo.Ink,
        success = if (dark) Logo.Green else Deep.Green,
        link = if (dark) Mono.Silver else Mono.Graphite,
        info = Mono.Paper,
        onInfo = Mono.Ink,
    )

// ---- Accent --------------------------------------------------------------------------------------

/**
 * The accent, monochrome: white in dark, black in light. [text] for text, icons, focus and rings;
 * [fill] with [onFill] for filled surfaces (Primary button, Switch on, selected chip, ticks);
 * [tint] (already at low alpha) under the selected tab.
 */
@Immutable
data class AccentStyle(
    val text: Color,
    val fill: Color,
    val onFill: Color,
    val tint: Color,
)

internal fun accentStyle(dark: Boolean): AccentStyle =
    AccentStyle(
        text = if (dark) Mono.Paper else Mono.Ink,
        fill = if (dark) Mono.Paper else Mono.Ink,
        onFill = if (dark) Mono.Ink else Color.White,
        tint = if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.07f),
    )

// ---- Glass ---------------------------------------------------------------------------------------

/** The one material for floating chrome (tab bar, top bar after scroll, action bar, sheets). */
@Immutable
data class GlassStyle(
    val blur: Dp,
    val tint: Color,
    val noise: Float,
    val hairline: Color,
    val highlight: Color,
    val shadow: Color,
    val shadowOffsetY: Dp = 8.dp,
    val shadowBlur: Dp = 24.dp,
    /** Used below API 31 and with Reduce transparency: a solid surfaceContainer at 96%. */
    val fallback: Color,
)

private val DarkGlass =
    GlassStyle(
        blur = 24.dp,
        tint = Color(0xFF101114).copy(alpha = 0.62f),
        noise = 0.04f,
        hairline = Color.White.copy(alpha = 0.10f),
        highlight = Color.White.copy(alpha = 0.06f),
        shadow = Color.Black.copy(alpha = 0.22f),
        fallback = Color(0xFF18181B).copy(alpha = 0.96f),
    )

private val LightGlass =
    GlassStyle(
        blur = 24.dp,
        tint = Color(0xFFFBFBFC).copy(alpha = 0.72f),
        noise = 0.03f,
        hairline = Color.Black.copy(alpha = 0.08f),
        highlight = Color.White.copy(alpha = 0.60f),
        shadow = Color.Black.copy(alpha = 0.10f),
        fallback = Color(0xFFF0F0F2).copy(alpha = 0.96f),
    )

// ---- Type ----------------------------------------------------------------------------------------

@OptIn(ExperimentalTextApi::class)
private fun funnel(weight: Int) =
    Font(
        R.font.funnel_display,
        FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
    )

@OptIn(ExperimentalTextApi::class)
private fun bricolage(weight: Int) =
    Font(
        R.font.bricolage_grotesque,
        FontWeight(weight),
        variationSettings =
            FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("opsz", 14f)),
    )

/** Funnel Display: display and titles. */
val Display = FontFamily(funnel(500), funnel(600), funnel(700))

/** Bricolage Grotesque: text and labels. */
val Text = FontFamily(bricolage(400), bricolage(500), bricolage(600), bricolage(700))

/** Every line is locked: fixed line height, centred, no font padding, so text never moves its box. */
private val Locked = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

private fun locked(family: FontFamily, weight: Int, size: TextUnit, line: TextUnit, tracking: TextUnit, numeric: Boolean = false) =
    TextStyle(
        fontFamily = family,
        fontWeight = FontWeight(weight),
        fontSize = size,
        lineHeight = line,
        letterSpacing = tracking,
        lineHeightStyle = Locked,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        fontFeatureSettings = if (numeric) "tnum" else null,
    )

/** The eight roles plus the hero title. Nothing else is allowed on screen. */
@Immutable
class SelectsType internal constructor() {
    /** 48/50 Funnel 700, tracking -1.2: a trip's name over its hero photo. Nowhere else. */
    val heroTitle = locked(Display, 700, 48.sp, 50.sp, (-1.2).sp)
    /** 40/44 Funnel 700: the one hero title per screen. */
    val displayLarge = locked(Display, 700, 40.sp, 44.sp, (-0.8).sp)
    /** 28/32 Funnel 700: large top-bar title. */
    val headlineMedium = locked(Display, 700, 28.sp, 32.sp, (-0.4).sp)
    /** 20/24 Funnel 600: section headers. */
    val titleLarge = locked(Display, 600, 20.sp, 24.sp, (-0.2).sp)
    /** 16/20 Bricolage 600: row and card titles, large button labels. */
    val titleMedium = locked(Text, 600, 16.sp, 20.sp, 0.sp)
    /** 16/22 Bricolage 400: body text. */
    val bodyLarge = locked(Text, 400, 16.sp, 22.sp, 0.sp)
    /** 14/20 Bricolage 400: secondary text, descriptions. */
    val bodyMedium = locked(Text, 400, 14.sp, 20.sp, 0.sp)
    /** 14/18 Bricolage 600: buttons, chips, tabs. Tabular digits. */
    val labelLarge = locked(Text, 600, 14.sp, 18.sp, 0.1.sp, numeric = true)
    /** 12/16 Bricolage 500: metadata, captions, badges. Tabular digits. */
    val labelMedium = locked(Text, 500, 12.sp, 16.sp, 0.2.sp, numeric = true)

    /** The same role with tabular digits, for counts, sizes and progress that change in place. */
    fun numeric(style: TextStyle): TextStyle = style.copy(fontFeatureSettings = "tnum")

    /** Counts and sizes next to section titles and in rows. */
    val numericLabel = labelLarge
    /** A value that changes in place at title size (e.g. "1.2 GB"). */
    val numericTitle = numeric(titleLarge)
    /** A value that changes in place at display size. */
    val numericDisplay = numeric(displayLarge)
    /**
     * The editorial count beside a section title where the number is the point ("Best of the trip
     * 5"): Funnel at headline size, tabular, set in onSurfaceVariant by [SectionHeader].
     */
    val editorialCount = numeric(headlineMedium)
}

private val type = SelectsType()

/*
 * Material's slots, collapsed onto the eight roles. Unmigrated screens that still ask for
 * displaySmall, headlineSmall, titleSmall, bodySmall or labelSmall get the nearest locked role, so
 * the whole app already sits on one scale.
 */
private val typography =
    Typography(
        displayLarge = type.displayLarge,
        displayMedium = type.displayLarge,
        displaySmall = type.displayLarge,
        headlineLarge = type.headlineMedium,
        headlineMedium = type.headlineMedium,
        headlineSmall = type.titleLarge,
        titleLarge = type.titleLarge,
        titleMedium = type.titleMedium,
        titleSmall = type.titleMedium,
        bodyLarge = type.bodyLarge,
        bodyMedium = type.bodyMedium,
        bodySmall = type.bodyMedium,
        labelLarge = type.labelLarge,
        labelMedium = type.labelMedium,
        labelSmall = type.labelMedium,
    )

// ---- Spacing, shape, motion --------------------------------------------------------------------

/** 4dp base. Only these. */
object Space {
    val xxs = 4.dp
    val xs = 8.dp
    val s = 12.dp
    val m = 16.dp
    val l = 24.dp
    val xl = 32.dp
    val xxl = 48.dp

    /** Screen horizontal margin, everywhere. */
    val Gutter = 20.dp
    /** Above a section header. */
    val Section = xl
    /** Section header to its content. */
    val HeaderGap = s
    /** Related items in a group. */
    val Related = xs
    /** Tiles in a carousel. */
    val Carousel = s
    /** Dense photo grid gaps. */
    val Grid = 2.dp
}

/** One radius system. */
object Corners {
    /** Photo tiles in dense grids. */
    val Tile = RoundedCornerShape(2.dp)
    /** Photo cards and carousel tiles (also collages and content panels). */
    val Card = RoundedCornerShape(16.dp)
    /** Kept for screens not yet migrated: same as [Card]. */
    val Panel = Card
    /** Thumbnails in rows. */
    val Thumb = RoundedCornerShape(10.dp)
    /** Bottom sheets and panels that rise from the bottom. */
    val Sheet = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    /** Buttons, chips, tab bar, segmented controls, search field. */
    val Pill = CircleShape
    /**
     * A floating bar that holds two rows (the viewer's filmstrip over its actions): 32dp, concentric
     * with the 52dp pill buttons inside its 6dp padding.
     */
    val Tray = RoundedCornerShape(32.dp)
}

object Motion {
    /** Standard easing, 250ms. */
    val Standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    const val StandardMs = 250
    /** Emphasized decelerate for entering, 400ms. */
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    const val EnterMs = 400
    /** Press feedback on cards and buttons. */
    const val PressScale = 0.97f
    /** Floating bars swapping in and out (action bar, tab bar): a spring that barely overshoots. */
    const val SwapDamping = 0.8f
    const val SwapStiffness = 500f
    /** A tile marked Going: quick spring to dimmed and desaturated. */
    const val GoingAlpha = 0.6f
    const val GoingSaturation = 0.2f
    /** The large title's scale when it has collapsed into the top bar (titleLarge / headlineMedium). */
    const val CollapsedTitleScale = 20f / 28f
}

// ---- Appearance (Settings) and the theme ---------------------------------------------------------

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** What the owner chose in Settings. Loaded once at start, changed from Settings. */
object Appearance {
    var mode by mutableStateOf(ThemeMode.SYSTEM)
    var reduceTransparency by mutableStateOf(false)

    fun load(context: android.content.Context) {
        mode = runCatching { ThemeMode.valueOf(app.selects.mobile.AppSettings.themeMode(context)) }.getOrDefault(ThemeMode.SYSTEM)
        reduceTransparency = app.selects.mobile.AppSettings.reduceTransparency(context)
    }
}

@Immutable
class SelectsTokens(
    val colors: SelectsColors,
    val glass: GlassStyle,
    val type: SelectsType,
    val dark: Boolean,
    val accent: AccentStyle,
    /** Glass renders as a solid surface (setting on, or no RenderEffect below API 31). */
    val reduceTransparency: Boolean,
) {
    /** Real blur is drawn only on API 31+ and when transparency is not reduced. */
    val blurAvailable: Boolean
        get() = !reduceTransparency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
}

private val LocalSelects =
    staticCompositionLocalOf { SelectsTokens(selectsColors(true), DarkGlass, type, true, accentStyle(true), false) }

/** The app's own tokens: `Selects.colors.keep`, `Selects.glass`, `Selects.type.numericTitle`... */
object Selects {
    val colors: SelectsColors
        @Composable get() = LocalSelects.current.colors
    val glass: GlassStyle
        @Composable get() = LocalSelects.current.glass
    val type: SelectsType
        @Composable get() = LocalSelects.current.type
    val dark: Boolean
        @Composable get() = LocalSelects.current.dark
    /** The accent (monochrome): [AccentStyle.text] for text, [AccentStyle.fill] for filled surfaces. */
    val accent: AccentStyle
        @Composable get() = LocalSelects.current.accent
    val reduceTransparency: Boolean
        @Composable get() = LocalSelects.current.reduceTransparency
    val blurAvailable: Boolean
        @Composable get() = LocalSelects.current.blurAvailable
}

@Composable
fun SelectsTheme(
    darkTheme: Boolean =
        when (Appearance.mode) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        },
    reduceTransparency: Boolean = Appearance.reduceTransparency,
    content: @Composable () -> Unit,
) {
    val scheme = if (darkTheme) DarkScheme else LightScheme
    val tokens = SelectsTokens(selectsColors(darkTheme), if (darkTheme) DarkGlass else LightGlass, type, darkTheme, accentStyle(darkTheme), reduceTransparency)
    CompositionLocalProvider(LocalSelects provides tokens) {
        MaterialTheme(
            colorScheme = scheme,
            typography = typography,
            shapes =
                Shapes(
                    extraSmall = RoundedCornerShape(10.dp),
                    small = RoundedCornerShape(10.dp),
                    medium = Corners.Card,
                    large = Corners.Card,
                    extraLarge = RoundedCornerShape(24.dp),
                ),
            content = content,
        )
    }
}
