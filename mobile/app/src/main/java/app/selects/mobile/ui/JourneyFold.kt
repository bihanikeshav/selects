package app.selects.mobile.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.selects.mobile.library.Album
import app.selects.mobile.db.Photo
import app.selects.mobile.ui.design.pressScale
import app.selects.mobile.ui.design.rememberReducedMotion
import app.selects.mobile.ui.design.rememberTick
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.launch

/**
 * The arithmetic of a journey folding up. One clock runs from 0 (one card) to 1 (its cities below
 * each other); every photo follows it a little after the one before.
 */
internal object FoldMath {
    const val OPEN_MS = 760
    const val FOLD_MS = 560

    /** Photos of the first rows fly to and from the card. Further down they would have to race. */
    const val NEAR = 4
    private const val LEAD = 1.35f
    /** Share of a long fold in which the page still stands, and share of the rest spent on each ramp. */
    private const val STAND = 0.1f
    private const val RAMP = 0.25f

    /** 0 for a journey of up to [NEAR] cities, 1 from twice as many. */
    private fun long(n: Int) = ((n - NEAR) / NEAR.toFloat()).coerceIn(0f, 1f)

    /** From 0 to 1 at an even speed, with a soft start and end. */
    private fun even(x: Float): Float {
        val v = 1 / (1 - RAMP)
        return when {
            x < RAMP -> v * x * x / 2 / RAMP
            x > 1 - RAMP -> 1 - v * (1 - x) * (1 - x) / 2 / RAMP
            else -> v * (x - RAMP / 2)
        }
    }

    /**
     * The clock of a fold, 1 to 0, when [u] of its time has passed. It runs evenly for a few cities.
     * A long journey takes no longer, so there the clock is set so that the page moves evenly: it
     * uses all the time there is and never rushes.
     */
    fun folding(u: Float, n: Int): Float {
        val page =
            if (u < STAND) 1 - u / STAND * (1 - 1 / LEAD)
            else {
                // The clock at which [height] is this far: smooth() turned round.
                val h = 1 - even((u - STAND) / (1 - STAND))
                (0.5f - sin(asin((1 - 2 * h).coerceIn(-1f, 1f)) / 3)) / LEAD
            }
        return lerp(1 - u, page, long(n)).coerceIn(0f, 1f)
    }

    /** How many rows below the card photo [row] sets out from: never more than [NEAR] rows from its place. */
    fun start(row: Int) = (row - NEAR + 1).coerceAtLeast(0)

    /** Where photo [i] of [n] is on its own way, 0..1, when the clock says [t]. */
    fun own(t: Float, i: Int, n: Int): Float {
        // All set out within this share of the time; later on a long page, which opens under them.
        val all = lerp(0.3f, 0.45f, ((n - 6) / 6f).coerceIn(0f, 1f))
        val gap = if (n > 1) minOf(0.07f, all / (n - 1)) else 0f
        return ((t - gap * i) / (1 - gap * (n - 1))).coerceIn(0f, 1f)
    }

    /** Fast out of the card, a little past its place, and back into it. */
    fun burst(x: Float): Float {
        val u = x - 1
        return 1 + 2.4f * u * u * u + 1.4f * u * u
    }

    /** 0 at both ends, 1 halfway: how far a photo leans and swings out. */
    fun swing(x: Float) = sin(PI * x).toFloat()

    fun smooth(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

    /**
     * A photo at [x] of its way from [from] to [to]. However far it came, it goes past its place by
     * less than [most], so a long journey's last photos stay off the trip below.
     */
    fun travel(from: Rect, to: Rect, x: Float, most: Float): Rect {
        val b = burst(x)
        val r = lerp(from, to, b)
        if (b <= 1f) return r
        val past = r.top - to.top
        return r.translate(0f, past / (1 + abs(past) / most) - past)
    }

    /** The page makes room a little ahead of the photos, so none flies over the next trip. */
    fun height(folded: Float, opened: Float, t: Float) = lerp(folded, opened, smooth(t * LEAD))

    /** The places in the card, of [count] photos in a frame [w] by [h] with [gap] between them. */
    fun slots(count: Int, w: Float, h: Float, gap: Float): List<Rect> =
        when (count) {
            0 -> emptyList()
            1 -> listOf(Rect(0f, 0f, w, h))
            else -> {
                val left = (w - gap) * if (count == 2) 1.4f / 2.4f else 1.9f / 2.9f
                val x = left + gap
                listOf(Rect(0f, 0f, left, h)) +
                    if (count == 2) listOf(Rect(x, 0f, w, h)) else listOf(Rect(x, 0f, w, (h - gap) / 2), Rect(x, (h + gap) / 2, w, h))
            }
        }
}

/** A photo on its way between the card and its row: [slot] is its place in the card, or -1 behind the first. */
private class Flier(val photo: Photo?, val slot: Int, val row: Int)

/**
 * A journey, folded into one card or open with its cities branching off its title. Opening throws
 * the card's photos out into their rows, one after the other; folding pulls them back in, and the
 * card gives a little as the last one lands. [at] holds the clock still, for screenshots.
 */
@Composable
internal fun JourneyFold(
    album: Album,
    cities: List<Pair<Album, Glance>>,
    covers: List<Photo>,
    open: Boolean,
    flip: () -> Unit,
    openAlbum: (Album) -> Unit,
    at: Float? = null,
) {
    val clock = remember { Animatable(if (open) 1f else 0f) }
    val give = remember { Animatable(1f) }
    // How far down the screen goes below the top of this journey, and how much of that a fold is for.
    val below = remember { floatArrayOf(Float.MAX_VALUE) }
    var seen by remember { mutableFloatStateOf(Float.MAX_VALUE) }
    val reduced = rememberReducedMotion()
    val tick = rememberTick()
    LaunchedEffect(open) {
        val end = if (open) 1f else 0f
        // Flipped again while the card was still giving: let it come back to its size.
        launch { if (reduced) give.snapTo(1f) else give.animateTo(1f) }
        if (clock.value == end) return@LaunchedEffect
        // What is under the edge of the screen goes at once: the time is for what can be seen.
        // Set only while the journey stands still, so turning round halfway never jumps.
        if (clock.value == 1f) seen = below[0] else if (clock.value == 0f) seen = Float.MAX_VALUE
        if (reduced) clock.snapTo(end)
        else {
            if (open) tick(true)
            clock.animateTo(end, if (open) tween(FoldMath.OPEN_MS, easing = LinearEasing) else tween(FoldMath.FOLD_MS, easing = { u -> 1 - FoldMath.folding(u, cities.size) }))
            if (!open) {
                tick(false)
                give.animateTo(1f, spring(dampingRatio = 0.32f, stiffness = 420f), initialVelocity = -1.1f)
            }
        }
    }
    val time = { at ?: clock.value }
    val shut by remember(at) { derivedStateOf { time() == 0f } }
    val spread by remember(at) { derivedStateOf { time() == 1f } }
    val shown = covers.take(3)
    val fliers =
        remember(cities, shown) {
            val own = cities.mapIndexed { i, (city, glance) -> (glance.picks.firstOrNull() ?: city.covers.firstOrNull()).let { p -> Flier(p, if (i < FoldMath.NEAR) shown.indexOfFirst { it.id == p?.id } else -1, i) } }
            // A picture of the card that no near row shows stays where it is and fades.
            shown.indices.filter { s -> own.none { it.slot == s } }.map { Flier(shown[it], it, -1) } + own
        }
    // Folded up and still, only what the card shows exists.
    val present = if (shut) fliers.filter { it.slot >= 0 } else fliers
    val source = remember { MutableInteractionSource() }
    val press = pressScale(source)
    val scheme = MaterialTheme.colorScheme
    val colors = Selects.colors
    val n = cities.size
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Layout(
        modifier =
            Modifier.fillMaxWidth().onGloballyPositioned { below[0] = it.findRootCoordinates().size.height - it.positionInRoot().y }.graphicsLayer {
                val s = give.value * if (shut) press else 1f
                scaleX = s
                scaleY = s
            },
        content = {
            // 0: the card's ground.
            Box(
                Modifier.graphicsLayer { alpha = 1 - FoldMath.smooth(time() * 3) }
                    .clip(Corners.Card)
                    .background(scheme.surfaceContainerHigh)
            )
            // 1: what is written on the card. It takes the tap that opens it, so a screen reader says the name with it.
            Box(
                Modifier.graphicsLayer { alpha = 1 - FoldMath.smooth(time() * 4) }
                    .clip(Corners.Card)
                    .background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to colors.photoScrim))
                    .then(
                        if (shut)
                            Modifier.clickable(interactionSource = source, indication = null, onClickLabel = "Show the cities", role = Role.Button, onClick = flip).semantics { stateDescription = "Folded up" }
                        else Modifier
                    )
            ) {
                if (!spread)
                    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(Space.m), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(album.title, style = Selects.type.titleLarge, color = colors.onPhoto, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(album.subtitle, style = Selects.type.numeric(Selects.type.bodyMedium), color = colors.onPhoto, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, tint = colors.onPhoto, modifier = Modifier.padding(start = Space.s).size(24.dp))
                    }
            }
            // The photos.
            present.forEach { f ->
                Box(
                    Modifier.graphicsLayer {
                            val t = time()
                            val x = if (f.row < 0) 0f else FoldMath.own(t, f.row, n)
                            val swing = FoldMath.swing(x)
                            val p = FoldMath.burst(x).coerceIn(0f, 1f)
                            rotationZ = swing * if (f.row % 2 == 0) 7f else -5f
                            scaleX = 1 + 0.07f * swing
                            scaleY = scaleX
                            translationX = swing * (if (f.row % 2 == 0) 44.dp else 22.dp).toPx() * if (rtl) -1 else 1
                            shadowElevation = swing * 14.dp.toPx()
                            alpha = if (f.row < 0) 1 - FoldMath.smooth(t * 3) else if (f.slot < 0) FoldMath.smooth(x * 5) else 1f
                            // In the card only its outer corners are round; in a row all four.
                            val card = 16.dp.toPx()
                            val thumb = 10.dp.toPx()
                            fun corner(outer: Boolean) = lerp(if (outer) card else 0f, thumb, p)
                            val last = shown.size - 1
                            shape =
                                RoundedCornerShape(
                                    topStart = corner(f.slot <= 0),
                                    topEnd = corner(if (last == 0) f.slot <= 0 else f.slot == 1),
                                    bottomEnd = corner(if (last == 0) f.slot <= 0 else f.slot == last),
                                    bottomStart = corner(f.slot <= 0),
                                )
                            clip = true
                        }
                        .background(scheme.surfaceContainerHigh)
                ) {
                    f.photo?.let { Thumb(it, Modifier.fillMaxSize(), size = if (f.slot >= 0) 720 else 384, sharp = shut) }
                }
            }
            // The title and the rows.
            if (!shut) {
                Box(
                    Modifier.graphicsLayer {
                        val a = FoldMath.smooth((time() - 0.3f) / 0.5f)
                        alpha = a
                        translationY = (1 - a) * 28.dp.toPx()
                    }
                ) {
                    JourneyHeader(album, flip)
                }
                cities.forEachIndexed { i, (city, glance) ->
                    Box(
                        Modifier.graphicsLayer { alpha = FoldMath.smooth((FoldMath.own(time(), i, n) - 0.45f) / 0.55f) }
                    ) {
                        CityRow(city, glance, picture = false) { openAlbum(city) }
                    }
                }
                Box(Modifier.graphicsLayer { alpha = FoldMath.smooth((time() - 0.75f) / 0.25f) }) { WholeTripRow { openAlbum(album) } }
            }
        },
    ) { all, limits ->
        val w = limits.maxWidth
        val t = time()
        val side = Space.Gutter.toPx()
        val top = Space.xxs.toPx()
        val cardW = w - 2 * side
        val cardH = cardW / TripAspect
        val folded = top + cardH + Space.m.toPx()
        val cardBox = Constraints.fixed(cardW.roundToInt(), cardH.roundToInt())
        val ground = all[0].measure(cardBox)
        val words = all[1].measure(cardBox)
        val free = Constraints(minWidth = w, maxWidth = w)
        val rest = all.drop(2 + present.size).map { it.measure(free) }
        val head = rest.firstOrNull()?.height ?: 0
        val rowH = BranchHeight.toPx()
        val opened = rest.sumOf { it.height }.toFloat()
        val slots = FoldMath.slots(shown.size, cardW, cardH, Space.Grid.toPx()).map { it.translate(side, top) }
        val first = slots.firstOrNull() ?: Rect(side, top, side + cardW, top + cardH)
        val places =
            present.map { f ->
                val from = slots.getOrNull(f.slot) ?: first.translate(0f, FoldMath.start(f.row) * rowH)
                if (f.row < 0) from
                else {
                    val x = side + BranchIndent.toPx()
                    val y = head + f.row * rowH + (rowH - 60.dp.toPx()) / 2
                    FoldMath.travel(from, Rect(x, y, x + 84.dp.toPx(), y + 60.dp.toPx()), FoldMath.own(t, f.row, n), 20.dp.toPx())
                }
            }
        val photos = present.indices.map { i -> all[2 + i].measure(Constraints.fixed(places[i].width.roundToInt().coerceAtLeast(1), places[i].height.roundToInt().coerceAtLeast(1))) }
        val height = if (rest.isEmpty()) folded else FoldMath.height(folded, if (t == 1f) opened else opened.coerceAtMost(maxOf(folded, seen)), t)
        layout(w, height.roundToInt()) {
            if (t < 1f) ground.place(side.roundToInt(), top.roundToInt())
            var y = 0
            rest.forEach {
                it.place(0, y)
                y += it.height
            }
            // The card's own photos on top, the others come out from behind them.
            photos.forEachIndexed { i, p ->
                val f = present[i]
                p.placeRelative(places[i].left.roundToInt(), places[i].top.roundToInt(), zIndex = if (f.slot >= 0) 20f - f.slot else 10f - f.row / 100f)
            }
            if (t < 1f) words.place(side.roundToInt(), top.roundToInt(), zIndex = 30f)
        }
    }
}
