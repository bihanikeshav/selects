package app.selects.mobile.ui

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.selects.mobile.story.Flipbook
import app.selects.mobile.story.InstaFormat
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SelectsIconButton
import app.selects.mobile.ui.design.SummaryActionBar
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every picture is in memory: the more there are, the smaller they are. */
private fun previewWidth(pages: Int) = if (pages <= 60) 405 else 270

/** Someone's face held still while their photos flip by: it plays here at once, and can be saved as a video. */
@Composable
fun FlipbookScreen(
    /** Their name, or null for the owner. */
    name: String?,
    contentPadding: PaddingValues,
    back: () -> Unit,
    load: suspend () -> Flipbook.Book,
    /** Photos the owner took out of this book before, and a way to remember them. */
    out: Set<Long> = emptySet(),
    keepOut: (Set<Long>) -> Unit = {},
    /** For previews: pictures already drawn. */
    ready: List<Bitmap>? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var book by remember { mutableStateOf<Flipbook.Book?>(null) }
    // As many as it has by itself, until the owner says.
    var asked by rememberSaveable { mutableStateOf<Int?>(null) }
    var dragged by remember { mutableStateOf<Int?>(null) }
    var speed by rememberSaveable { mutableIntStateOf(Flipbook.SPEED) }
    var gone by remember { mutableStateOf(out) }
    // A photo taken out is not replaced, or the others would change too. A new number is picked from what is left.
    var chosenWithout by remember { mutableStateOf(out) }
    val left = remember(book, chosenWithout) { book?.without(chosenWithout) }
    val pages = remember(left, asked, gone) { left?.let { b -> b.pages(asked ?: maxOf(b.usual, minOf(b.most, Flipbook.FEWEST))).filter { it.photo.id !in gone } } }
    var paused by remember { mutableStateOf(false) }
    val drawn = remember { mutableStateMapOf<Long, ImageBitmap>() }
    val given = remember { ready.orEmpty().map { it.asImageBitmap() } }
    val shown by remember(pages) { derivedStateOf { if (ready != null) given else pages.orEmpty().mapNotNull { drawn[it.photo.id] } } }
    var at by remember { mutableIntStateOf(0) }
    var percent by remember { mutableStateOf<Int?>(null) }
    var saved by remember { mutableStateOf<Uri?>(null) }
    LaunchedEffect(Unit) { book = load() }
    LaunchedEffect(pages) {
        val all = pages ?: return@LaunchedEffect
        if (ready != null || all.size < Flipbook.FEWEST) return@LaunchedEffect
        val width = previewWidth(all.size)
        val ids = all.mapTo(HashSet()) { it.photo.id }
        drawn.entries.filter { it.key !in ids || it.value.width != width }.map { it.key }.forEach(drawn::remove)
        all.filter { it.photo.id !in drawn }.forEach { page ->
            withContext(Dispatchers.IO) { Flipbook.render(context, page, width)?.let { full -> full.copy(Bitmap.Config.RGB_565, false).also { full.recycle() } } }?.let { drawn[page.photo.id] = it.asImageBitmap() }
        }
    }
    // It starts as soon as a few are drawn, and goes round.
    LaunchedEffect(speed, pages, paused) {
        while (!paused) {
            val last = at >= shown.lastIndex
            delay(if (last && shown.size > 1) Flipbook.LAST_MS else Flipbook.pageMs(speed))
            if (shown.isNotEmpty()) at = if (at >= shown.lastIndex) 0 else at + 1
        }
    }
    val enough = (pages?.size ?: 0) >= Flipbook.FEWEST
    GlassScaffold(
        contentPadding,
        topBar = { GlassTopBar(if (name == null) "Your flipbook" else "Flipbook of $name", topInset = contentPadding.calculateTopPadding(), scrolledUnder = false, showTitle = true, navigation = back) },
        actionBar =
            if (!enough) null
            else {
                {
                    val all = pages.orEmpty()
                    val working = percent
                    SummaryActionBar(
                        if (working != null) "Making it, %d%%".format(working) else if (saved != null) "Saved to your gallery" else "%,d photos".format(all.size),
                        "%.0f seconds".format(Flipbook.lengthMs(all.size, speed) / 1000.0),
                        if (saved != null) "Share" else "Save video",
                        enabled = working == null,
                    ) {
                        val uri = saved
                        if (uri != null) {
                            val send =
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "video/mp4"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    clipData = ClipData.newRawUri(null, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            runCatching { context.startActivity(Intent.createChooser(send, "Share")) }
                        } else {
                            percent = 0
                            scope.launch {
                                saved = Flipbook.make(context, all, speed, if (name == null) "My flipbook" else "$name flipbook") { percent = it }
                                percent = null
                                if (saved == null) Toast.makeText(context, "Could not make the video. Try again.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).padding(horizontal = Space.Gutter), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val picture = shown.getOrNull(at.coerceIn(0, shown.lastIndex.coerceAtLeast(0)))
                when {
                    pages != null && !enough -> EmptyState(Icons.Outlined.Face, "Not enough photos yet", "Needs %d clear photos of one face.".format(Flipbook.FEWEST))
                    picture == null -> CircularProgressIndicator(color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else ->
                        Box(contentAlignment = Alignment.BottomCenter) {
                        Image(
                            picture,
                            contentDescription = "${name ?: "You"}, photo %d of %d".format(at + 1, shown.size),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.aspectRatio(InstaFormat.REEL.aspect).clip(Corners.Card).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable(onClickLabel = if (paused) "Play" else "Pause") { paused = !paused },
                        )
                        if (paused)
                            SelectsTheme(darkTheme = true) {
                                Row(Modifier.padding(Space.s).background(Color.Black.copy(alpha = 0.6f), Corners.Pill), verticalAlignment = Alignment.CenterVertically) {
                                    val here = at.coerceIn(0, shown.lastIndex.coerceAtLeast(0))
                                    SelectsIconButton(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Photo before", { at = if (here == 0) shown.lastIndex else here - 1 }, tint = Color.White)
                                    SelectsButton(
                                        "Remove",
                                        {
                                            pages.orEmpty().filter { ready != null || it.photo.id in drawn }.getOrNull(here)?.let {
                                                gone = gone + it.photo.id
                                                keepOut(gone)
                                                saved = null
                                                at = here.coerceAtMost((shown.size - 2).coerceAtLeast(0))
                                            }
                                        },
                                        kind = ButtonKind.Tertiary,
                                        size = ButtonSize.M,
                                        enabled = percent == null && pages.orEmpty().size > Flipbook.FEWEST,
                                    )
                                    SelectsIconButton(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Next photo", { at = if (here >= shown.lastIndex) 0 else here + 1 }, tint = Color.White)
                                }
                            }
                        }
                }
            }
            val most = left?.most ?: 0
            if (pages != null && (enough || gone.isNotEmpty()))
                Row(Modifier.fillMaxWidth().padding(top = Space.xs), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (paused) "Tap the picture to play." else "Tap the picture to pause or remove a photo.",
                        style = Selects.type.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (gone.isNotEmpty())
                        SelectsButton(
                            "Put back %,d".format(gone.size),
                            {
                                gone = emptySet()
                                chosenWithout = emptySet()
                                keepOut(gone)
                                saved = null
                            },
                            kind = ButtonKind.Tertiary,
                            size = ButtonSize.S,
                            enabled = percent == null,
                        )
                }
            if (enough) {
                // The saved video is of the old choice.
                if (most > Flipbook.FEWEST) {
                    val count = dragged ?: pages.orEmpty().size
                    Choice("Photos", "%,d of %,d".format(count, most), count.toFloat(), Flipbook.FEWEST.toFloat()..most.toFloat(), 0, percent == null, { dragged = it.roundToInt() }) {
                        dragged?.let {
                            if (it != pages?.size || chosenWithout != gone) saved = null
                            asked = it
                            chosenWithout = gone
                        }
                        dragged = null
                    }
                }
                Choice("Speed", if (speed == 1) "1 photo a second" else "$speed photos a second", Flipbook.SPEEDS.indexOf(speed).toFloat(), 0f..Flipbook.SPEEDS.lastIndex.toFloat(), Flipbook.SPEEDS.size - 2, percent == null, {
                    val now = Flipbook.SPEEDS[it.roundToInt()]
                    if (now != speed) saved = null
                    speed = now
                }) {}
            }
        }
    }
}

/** A name, the value it has now, and a slider under them. */
@Composable
private fun Choice(name: String, value: String, at: Float, range: ClosedFloatingPointRange<Float>, steps: Int, enabled: Boolean, change: (Float) -> Unit, done: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = Space.s)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(name, style = Selects.type.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(value, style = Selects.type.numeric(Selects.type.bodyMedium), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            at,
            change,
            Modifier.semantics {
                contentDescription = name
                stateDescription = value
            },
            enabled = enabled,
            onValueChangeFinished = done,
            valueRange = range,
            steps = steps,
        )
    }
}
