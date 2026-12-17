package app.selects.mobile.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.look.LookNote
import app.selects.mobile.db.Photo
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.BadgeTone
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.TabBarMargin
import app.selects.mobile.ui.design.rememberTick
import app.selects.mobile.ui.design.LocalGlassHaze
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.TopBarAction
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.glass
import app.selects.mobile.ui.design.rememberGlassState
import app.selects.mobile.ui.design.rememberReducedMotion
import dev.chrisbanes.haze.hazeSource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

/** The viewer's canvas: photos sit on black in both themes, like a lightbox. */
private val Canvas = Color.Black

/** The strip's thumbnails, square, in a 52dp row at the top of the action tray. */
private val StripThumb = 40.dp
private val StripHeight = 52.dp

/**
 * A proper gallery: swipe between photos, pinch or double-tap to zoom, a strip of thumbnails
 * underneath to jump around, tap to hide everything. The photo is full-bleed on black; the chrome
 * is glass over it (always the dark glass, since it sits on a black canvas). Going back, the photo
 * shrinks into its thumbnail so it is clear which one was open.
 */
@Composable
fun Viewer(photos: List<Photo>, start: Int, back: () -> Unit, notes: suspend (Photo) -> List<LookNote> = { emptyList() }, who: PhotoWho? = null, decide: (Photo, String) -> Unit) {
    if (photos.isEmpty()) {
        LaunchedEffect(Unit) { back() }
        return
    }
    val pager = rememberPagerState(initialPage = start.coerceIn(0, photos.lastIndex)) { photos.size }
    var chrome by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var showText by remember { mutableStateOf<String?>(null) }
    // Names on the photo: they stay on from one photo to the next.
    var naming by remember { mutableStateOf(false) }
    val people = remember { mutableStateMapOf<Long, List<InPhoto>>() }
    var asking by remember { mutableStateOf<WhoAsked?>(null) }
    var showNotes by remember { mutableStateOf<List<LookNote>?>(null) }
    val strip = rememberLazyListState(initialFirstVisibleItemIndex = (start - 3).coerceAtLeast(0))
    val scope = rememberCoroutineScope()
    val photo = photos[pager.currentPage.coerceIn(0, photos.lastIndex)]
    // What was just tapped shows at once; the library catches up behind it.
    val tapped = remember { mutableStateMapOf<Long, String>() }
    fun decisionOf(p: Photo) = tapped[p.id] ?: p.decision
    fun mark(p: Photo, decision: String) {
        tapped[p.id] = decision
        decide(p, decision)
    }
    val whoNow by rememberUpdatedState(who)
    fun canName(p: Photo) = who != null && p.source == "gallery" && !app.selects.mobile.gallery.MediaAccess.video(android.net.Uri.parse(p.uri))
    LaunchedEffect(naming, photo.id) { if (naming && canName(photo)) whoNow?.let { people[photo.id] = it.load(photo) } }
    fun say(p: Photo, what: suspend () -> Unit) {
        asking = null
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            // Saved even when the page is left at once.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { what() }
            whoNow?.let { people[p.id] = it.load(p) }
        }
    }
    fun stopNaming() {
        naming = false
        people.clear()
        who?.finished?.invoke()
    }
    BackHandler(naming) { stopNaming() }
    DisposableEffect(Unit) { onDispose { if (naming) whoNow?.finished?.invoke() } }
    LaunchedEffect(pager.currentPage) {
        zoomed = false
        strip.animateScrollToItem((pager.currentPage - 3).coerceAtLeast(0))
    }
    // Once a photo has settled, decode its neighbours in the background so the next swipe is sharp.
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val px = with(LocalDensity.current) { maxOf(config.screenWidthDp, config.screenHeightDp).dp.toPx() }
    LaunchedEffect(pager.settledPage) {
        kotlinx.coroutines.delay(250)
        listOf(pager.settledPage + 1, pager.settledPage - 1).mapNotNull { photos.getOrNull(it) }.forEach { p ->
            val a = p.aspect
            val w = config.screenWidthDp * (px / maxOf(config.screenWidthDp, config.screenHeightDp))
            val fit = when { a <= 0 -> px; a >= 1 -> minOf(w, px * a.toFloat()).coerceAtLeast(w); else -> minOf(px, w / a.toFloat()) }
            Images.full(context, p, ((fit / 256f).toInt() + 1) * 256)
        }
    }
    // Text read from this photo: take what matters, then the photo can go.
    val text by produceState<String?>(null, photo.id) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { app.selects.mobile.db.TextStore(context).use { it.text(photo.id) } }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    }
    val about by produceState(emptyList<LookNote>(), photo.id) {
        // Not the last photo's while this one is read.
        value = emptyList()
        value = notes(photo)
    }
    val haze = rememberGlassState()
    val reduced = rememberReducedMotion()
    val tick = rememberTick()
    val known = remember(who?.people) { who?.people.orEmpty().mapTo(HashSet()) { it.person.id } }
    Box(Modifier.fillMaxSize().background(Canvas)) {
        Box(Modifier.fillMaxSize().hazeSource(haze)) {
            HorizontalPager(pager, beyondViewportPageCount = 1, userScrollEnabled = !zoomed, key = { photos[it].id }) { page ->
                ZoomablePhoto(
                    photos[page],
                    // Only the photo you stop on is decoded; while swiping, pages show the grid's
                    // thumbnail, which is already in memory.
                    active = page == pager.settledPage,
                    shared = page == pager.settledPage,
                    onZoom = { if (page == pager.currentPage) zoomed = it },
                    onTap = { chrome = !chrome },
                    modifier = Modifier.fillMaxSize(),
                ) { scale, offset ->
                    val p = photos[page]
                    if (naming && who != null) FaceNames(p, people[p.id].orEmpty(), known, scale, offset) { asking = WhoAsked(p, it) }
                }
            }
        }
        SelectsTheme(darkTheme = true) {
            CompositionLocalProvider(LocalGlassHaze provides haze) {
                val enterMs = if (reduced) 0 else Motion.StandardMs
                AnimatedVisibility(
                    chrome,
                    enter = fadeIn(tween(enterMs, easing = Motion.Standard)) + slideInVertically(tween(enterMs, easing = Motion.Standard)) { -it / 4 },
                    exit = fadeOut(tween(enterMs, easing = Motion.Standard)) + slideOutVertically(tween(enterMs, easing = Motion.Standard)) { -it / 4 },
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    TopChrome(
                        when_(photo),
                        "%,d of %,d".format(pager.currentPage + 1, photos.size),
                        back,
                        text?.let { t -> { showText = t } },
                        about.takeIf { it.isNotEmpty() }?.let { a -> { showNotes = a } },
                        if (canName(photo)) ({ if (naming) stopNaming() else naming = true }) else null,
                        naming,
                    )
                }
                AnimatedVisibility(
                    chrome,
                    enter = fadeIn(tween(enterMs, easing = Motion.Standard)) + slideInVertically(tween(enterMs, easing = Motion.Standard)) { it / 4 },
                    exit = fadeOut(tween(enterMs, easing = Motion.Standard)) + slideOutVertically(tween(enterMs, easing = Motion.Standard)) { it / 4 },
                    modifier = Modifier.align(Alignment.BottomCenter),
                ) {
                    // One floating element, like every other screen: the filmstrip and the
                    // actions share one glass tray. Both are grey until one is chosen: the filled
                    // one is the choice, and the line above says what it means.
                    val decision = decisionOf(photo)
                    if (naming && canName(photo))
                        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = TabBarMargin)) {
                            NamesBar(people[photo.id], remove = { id -> say(photo) { who?.remove?.invoke(photo, id) } }, add = { asking = WhoAsked(photo, null) }, done = ::stopNaming)
                        }
                    else Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = TabBarMargin), horizontalAlignment = Alignment.CenterHorizontally) {
                        when (decision) {
                            "reject" -> Badge("Rejected. Listed in Clean up.", Modifier.padding(bottom = Space.xs), BadgeTone.Going)
                            "keep" -> Badge("Kept. Clean up will not suggest it.", Modifier.padding(bottom = Space.xs), BadgeTone.Keep)
                        }
                        GlassActionBar(
                            top =
                                if (photos.size > 1) ({
                                    LazyRow(
                                        state = strip,
                                        contentPadding = PaddingValues(horizontal = Space.s),
                                        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth().height(StripHeight),
                                    ) {
                                        itemsIndexed(photos, key = { _, p -> p.id }) { i, p ->
                                            val current = i == pager.currentPage
                                            Thumb(
                                                p,
                                                Modifier.size(StripThumb)
                                                    .alpha(if (decisionOf(p) == "reject") 0.35f else 1f)
                                                    .clip(Corners.Thumb)
                                                    .then(if (current) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, Corners.Thumb) else Modifier)
                                                    .clickable(onClickLabel = "Show photo ${i + 1}") { scope.launch { pager.scrollToPage(i) } },
                                                size = 192,
                                            )
                                        }
                                    }
                                })
                                else null,
                        ) {
                            val kept = decision == "keep"
                            val rejected = decision == "reject"
                            SelectsButton(
                                if (rejected) "Rejected" else "Reject",
                                {
                                    tick(!rejected)
                                    mark(photo, if (rejected) "unreviewed" else "reject")
                                },
                                Modifier.weight(1f),
                                kind = if (rejected) ButtonKind.Going else ButtonKind.Secondary,
                                size = ButtonSize.L,
                                icon = Icons.Outlined.Close,
                            )
                            SelectsButton(
                                if (kept) "Kept" else "Keep",
                                {
                                    tick(!kept)
                                    mark(photo, if (kept) "unreviewed" else "keep")
                                },
                                Modifier.weight(1f),
                                kind = if (kept) ButtonKind.Primary else ButtonKind.Secondary,
                                size = ButtonSize.L,
                                icon = Icons.Outlined.Check,
                            )
                        }
                    }
                }
            }
        }
    }
    showText?.let { t -> TextSheet(t) { showText = null } }
    asking?.let { a -> who?.let { PhotoWhoSheet(a.photo, a.face, people[a.photo.id].orEmpty(), it, { asking = null }) { what -> say(a.photo, what) } } }
    showNotes?.let { n -> GlassSheet(onDismiss = { showNotes = null }, title = "Photo check") { NoteRows(n) } }
}

/** The face being named; null: someone without a visible face is added. */
private class WhoAsked(val photo: Photo, val face: app.selects.mobile.faces.Face?)

/**
 * The media-screen top bar: starts collapsed (no large title), Back at the start, the small title
 * centred (when the photo was taken, and where it sits in the set under it), and the photo's text
 * at the end if it has any.
 */
@Composable
private fun TopChrome(title: String, position: String, back: () -> Unit, openText: (() -> Unit)?, openNotes: (() -> Unit)?, openWho: (() -> Unit)?, naming: Boolean) {
    Box(Modifier.fillMaxWidth().glass(RectangleShape, shadow = false, bottomEdgeOnly = true).statusBarsPadding().height(TopBarHeight)) {
        Row(Modifier.align(Alignment.CenterStart).padding(start = Space.xs)) { TopBarAction(Icons.AutoMirrored.Outlined.ArrowBack, "Back", back) }
        Column(Modifier.align(Alignment.Center).padding(horizontal = (8 + 52 * listOfNotNull(openText, openNotes, openWho).size.coerceAtLeast(1)).dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = Selects.type.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(position, style = Selects.type.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        // The slot stays when there is no text, so the title never moves between photos.
        Row(Modifier.align(Alignment.CenterEnd).padding(end = Space.xs)) {
            if (openWho != null) TopBarAction(Icons.Outlined.Group, if (naming) "Hide names" else "People in this photo", openWho)
            if (openText != null) TopBarAction(Icons.Outlined.Notes, "Text in this photo", openText)
            if (openNotes != null) TopBarAction(Icons.Outlined.Info, "Photo check", openNotes)
        }
    }
}

/** What was measured: a name and a value on each line; a fault is in the stronger colour. */
@Composable
internal fun NoteRows(notes: List<LookNote>) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs)) {
        notes.forEach { n ->
            Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.Top) {
                Text(n.about, style = Selects.type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(88.dp))
                Text(n.text, style = if (n.good == false) Selects.type.titleMedium else Selects.type.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The words in a photo, to select, copy or share as a note before the photo goes. */
@Composable
private fun TextSheet(text: String, dismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    GlassSheet(onDismiss = dismiss, title = "Text in this photo") {
        Column(Modifier.padding(horizontal = Space.Gutter)) {
            androidx.compose.foundation.text.selection.SelectionContainer(Modifier.padding(top = Space.xs).heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(text, style = Selects.type.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
            Row(Modifier.padding(top = Space.m).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.xs, Alignment.End)) {
                SelectsButton(
                    "Copy",
                    {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                        android.widget.Toast.makeText(context, "Copied", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.M,
                )
                SelectsButton(
                    "Save as note",
                    {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
                        context.startActivity(android.content.Intent.createChooser(send, "Save the text"))
                    },
                    size = ButtonSize.M,
                )
            }
        }
    }
}

/** One photo that can be pinched, double-tapped and panned. Swipes pass to the pager at 1x. */
@Composable
internal fun ZoomablePhoto(photo: Photo, active: Boolean, shared: Boolean, onZoom: (Boolean) -> Unit, onTap: () -> Unit, modifier: Modifier, over: @Composable BoxScope.(scale: Float, offset: Offset) -> Unit = { _, _ -> }) {
    var scale by remember(photo.id) { mutableFloatStateOf(1f) }
    var offset by remember(photo.id) { mutableStateOf(Offset.Zero) }
    val zoomScope = rememberCoroutineScope()
    LaunchedEffect(scale) { onZoom(scale > 1.01f) }
    Box(
        modifier
            .pointerInput(photo.id) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { at ->
                        // Glide to the new zoom rather than jumping to it.
                        val fromScale = scale
                        val fromOffset = offset
                        val toScale = if (scale > 1.01f) 1f else 2.5f
                        val toOffset = if (toScale == 1f) Offset.Zero else (Offset(size.width / 2f, size.height / 2f) - at) * 1.5f
                        zoomScope.launch {
                            androidx.compose.animation.core.animate(0f, 1f, animationSpec = androidx.compose.animation.core.tween(Motion.StandardMs, easing = Motion.Standard)) { t, _ ->
                                scale = fromScale + (toScale - fromScale) * t
                                offset = fromOffset + (toOffset - fromOffset) * t
                            }
                        }
                    },
                )
            }
            .pointerInput(photo.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed == 0) break
                        if (pressed >= 2 || scale > 1.01f) {
                            val zoom = event.calculateZoom()
                            scale = (scale * zoom).coerceIn(1f, 6f)
                            val maxX = size.width * (scale - 1) / 2
                            val maxY = size.height * (scale - 1) / 2
                            val pan = event.calculatePan()
                            offset = Offset((offset.x + pan.x).coerceIn(-maxX, maxX), (offset.y + pan.y).coerceIn(-maxY, maxY))
                            if (scale <= 1.01f) offset = Offset.Zero
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
    ) {
        FullPhoto(
            photo,
            placeholder = Canvas,
            active = active,
            zoomed = scale > 1.6f,
            modifier = Modifier.fillMaxSize()
                .then(if (shared) Modifier.sharedPhoto(photo.id) else Modifier)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
        )
        over(scale, offset)
    }
}

private val dateFormat = DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", Locale.ENGLISH)

private fun when_(photo: Photo): String =
    if (photo.taken <= 0) photo.name else Instant.ofEpochMilli(photo.taken).atZone(ZoneId.systemDefault()).format(dateFormat)

/**
 * The grid's thumbnail shows at once (already in memory). When [active], the photo is decoded at
 * exactly the size it is displayed; zooming in swaps in a sharper decode. While nothing is decoded
 * yet the slot shows [placeholder], transparent by default: the slot's own surface shows through
 * (a light surface in light mode, never a dark block). Only the Viewer passes its black lightbox.
 */
@Composable
fun FullPhoto(photo: Photo, modifier: Modifier, active: Boolean = true, zoomed: Boolean = false, placeholder: Color = Color.Transparent) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val fit =
        with(density) {
            val w = config.screenWidthDp.dp.toPx()
            val h = config.screenHeightDp.dp.toPx()
            val a = photo.aspect
            when {
                a <= 0 -> maxOf(w, h)
                a >= 1 -> minOf(w * 1f, h * a.toFloat()).coerceAtLeast(w)
                else -> minOf(h, w / a.toFloat())
            }
        }
    // Sizes in steps, so neighbouring photos share cache entries.
    val size = ((if (zoomed) fit * 2.5f else fit) / 256f).toInt().plus(1).times(256).coerceAtMost(4096)
    var image by remember(photo.uri) { mutableStateOf(Images.cachedFull(photo, size)) }
    LaunchedEffect(photo.uri, size, active) {
        if (active) Images.full(context, photo, size)?.let { image = it }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val shown = image
        if (shown != null) Image(shown, contentDescription = photo.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        else Thumb(photo, Modifier.fillMaxSize(), size = 384, contentScale = ContentScale.Fit, placeholder = placeholder)
    }
}
