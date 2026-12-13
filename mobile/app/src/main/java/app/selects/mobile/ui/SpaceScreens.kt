package app.selects.mobile.ui

import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.ActionSummary
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.Camera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import app.selects.mobile.Photo
import app.selects.mobile.Players
import app.selects.mobile.Raws
import app.selects.mobile.Replacements
import app.selects.mobile.Video
import app.selects.mobile.VideoMoments
import app.selects.mobile.Videos
import app.selects.mobile.formatBytes
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.BadgeTone
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.RowChevron
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.RowValue
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SelectsIconButton
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.intro
import app.selects.mobile.ui.design.tileRows
import app.selects.mobile.ui.design.SheetText
import app.selects.mobile.ui.design.SheetButtons
import app.selects.mobile.ui.design.SummaryActionBar
import app.selects.mobile.ui.design.TileCheck
import app.selects.mobile.ui.design.CheckTone
import app.selects.mobile.TripSpan

/** A video as the photo thumbnails see it (Android makes video thumbnails the same way). */
internal fun Video.asPhoto() =
    Photo(id, uri, name, "ready", null, null, null, "unreviewed", null, taken = taken, album = album, bytes = bytes, source = "gallery", relativePath = relativePath)

internal fun duration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

private fun quality(v: Video): String =
    when {
        v.shortSide >= 2000 -> "4K"
        v.shortSide >= 1400 -> "2K"
        v.shortSide >= 1000 -> "1080p"
        else -> "${v.shortSide}p"
    }

/**
 * Clean up's space savers, above the clutter piles: big videos, long videos, RAW files, and
 * originals waiting to go now that they have a smaller copy.
 */
internal fun androidx.compose.foundation.lazy.LazyListScope.spaceSection(
    space: app.selects.mobile.Space,
    open: (String) -> Unit,
    askVideos: () -> Unit,
) {
    if (!space.loaded) return
    item(key = "space-head") { SectionHeader("Free up space") }
    space.working?.let { (done, total) ->
        item(key = "space-working") {
            Progress(
                if (total > 0) "Making smaller copies, %,d of %,d".format(done, total) else "Making smaller copies",
                if (total > 0) done.toFloat() / total else null,
            )
        }
    }
    if (space.replaced.isNotEmpty())
        item(key = "space-replaced") {
            val cuts = space.replaced.count { it.isCut }
            SpaceRow(
                Icons.Outlined.Compress,
                "%,d smaller cop%s ready".format(space.replaced.size, if (space.replaced.size == 1) "y is" else "ies are"),
                if (cuts > 0) "Compare with the originals · %,d cut".format(cuts) else "Compare with the originals",
                space.replaced.sumOf { it.saved },
            ) { open(SPACE_REPLACED) }
        }
    if (space.late.isNotEmpty())
        item(key = "space-late") {
            SpaceRow(Icons.Outlined.History, "Fix dates for Instagram", "%,d smaller cop%s in the wrong order".format(space.late.size, if (space.late.size == 1) "y" else "ies"), null) { open(SPACE_DATES) }
        }
    if (!space.videoAccess)
        item(key = "space-access") {
            SpaceRow(Icons.Outlined.VideoLibrary, "Videos", "Allow access to videos", null) { askVideos() }
        }
    if (space.bigVideos.isNotEmpty())
        item(key = "space-videos") {
            SpaceRow(Icons.Outlined.VideoLibrary, "Big videos", "%,d videos to shrink".format(space.bigVideos.size), space.videoSaving) { open(SPACE_VIDEOS) }
        }
    if (space.longVideos.isNotEmpty())
        item(key = "space-long") {
            SpaceRow(Icons.Outlined.ContentCut, "Cut long videos", "%,d videos · keep 15-30 s of each".format(space.longVideos.size), null) { open(SPACE_LONG) }
        }
    if (space.rawCopies.isNotEmpty())
        item(key = "space-rawcopies") {
            SpaceRow(Icons.Outlined.FileCopy, "RAW copies", "%,d RAWs with a matching JPEG".format(space.rawCopies.size), space.rawCopies.sumOf { it.bytes }) { open(SPACE_RAW_COPIES) }
        }
    if (space.oldRaws.isNotEmpty())
        item(key = "space-oldraws") {
            SpaceRow(Icons.Outlined.Camera, "Old RAW files", "%,d never edited · save as JPEG".format(space.oldRaws.size), Raws.saving(space.oldRaws)) { open(SPACE_OLD_RAWS) }
        }
}

const val SPACE_VIDEOS = "space:videos"

/** Not a page: fixes the dates at once. */
const val SPACE_DATES = "space:dates"
const val SPACE_LONG = "space:long"
const val SPACE_RAW_COPIES = "space:rawcopies"
const val SPACE_REPLACED = "space:replaced"
const val SPACE_PROTECTED = "space:protected"
const val SPACE_OLD_RAWS = "space:oldraws"

/**
 * One space saver: its own icon, what it is, and the same trailing shape on every row (the
 * fixed-width size column, empty when there is no estimate, then the chevron). The row is the tap.
 */
@Composable
private fun SpaceRow(icon: ImageVector, title: String, detail: String, bytes: Long?, open: () -> Unit) {
    ListRow(
        title,
        subtitle = detail,
        leading = { RowIcon(icon) },
        value = bytes?.let { "~" + formatBytes(it) } ?: "",
        onClick = open,
    )
}

private fun s(n: Int) = if (n == 1) "" else "s"

/** How old a video must be to show: everything, or older than 6 months, 1 year, 2 years. */
private val AGES = listOf("All" to 0L, "6 mo+" to 182L, "1 yr+" to 365L, "2 yr+" to 730L)

private fun minutes(seconds: Long): String =
    when {
        seconds < 90 -> "about a minute"
        seconds < 3600 -> "about ${seconds / 60} min"
        else -> "about %.1f h".format(seconds / 3600.0)
    }

/**
 * Big videos: filter by age, choose the size and frame rate, untick what stays at full
 * resolution, then shrink. Everything in the filter starts ticked: shrinking makes a copy, and the
 * originals stay until they are cleared on their own page.
 */
@Composable
fun BigVideosScreen(
    videos: List<Video>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    trips: List<TripSpan> = emptyList(),
    /** Videos whose original the owner chose over a smaller copy: they start unticked. */
    leave: Set<Long> = emptySet(),
    shrink: (List<Long>, app.selects.mobile.ShrinkTo) -> Unit,
) {
    var age by rememberSaveable { mutableIntStateOf(0) }
    var size by rememberSaveable { mutableIntStateOf(1) }
    var fps30 by rememberSaveable { mutableStateOf(false) }
    var kept by rememberSaveable { mutableStateOf(leave) }
    val to = app.selects.mobile.ShrinkTo.ALL[size].copy(fps30 = fps30)
    val now = remember { System.currentTimeMillis() }
    val fitting =
        remember(videos, age, size, fps30) {
            val cutoff = now - AGES[age].second * 86_400_000L
            Videos.shrinkable(videos.filter { AGES[age].second == 0L || it.taken in 1 until cutoff }, to)
        }
    val page = rememberTripPage("big", fitting, trips, listOf(Order.LARGEST, Order.TRIP, Order.NEWEST), { it.taken }, { Videos.saving(it, to) })
    val shown = page.items
    val chosen = shown.filter { it.id !in kept }
    fun tickAll(some: List<Video>) {
        val ids = some.mapTo(HashSet()) { it.id }
        kept = if (some.all { it.id !in kept }) kept + ids else kept - ids
    }
    val all = shown.isNotEmpty() && chosen.size == shown.size
    var playing by remember { mutableStateOf<Video?>(null) }
    PushedPage(
        "Big videos",
        contentPadding,
        back,
        actionBar = {
            SummaryActionBar(
                title = if (chosen.isEmpty()) "Nothing ticked" else "Could free ~" + formatBytes(chosen.sumOf { Videos.saving(it, to) }),
                detail = if (chosen.isEmpty()) "Tick the videos to shrink" else "%,d video%s · %s".format(chosen.size, s(chosen.size), minutes(chosen.sumOf { Videos.seconds(it) })),
                button = "Shrink",
                enabled = chosen.isNotEmpty(),
            ) {
                shrink(chosen.map { it.id }, to)
                back()
            }
        },
    ) {
        intro(if (shown.isEmpty()) null else "Makes smaller copies. The originals stay until you clear them.")
        item(key = "filters") {
            Column(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                SegmentedControl(AGES.map { it.first }, age, { age = it }, Modifier.fillMaxWidth())
                SegmentedControl(app.selects.mobile.ShrinkTo.ALL.map { it.label }, size, { size = it }, Modifier.fillMaxWidth())
                SegmentedControl(listOf("Original fps", "30 fps"), if (fps30) 1 else 0, { fps30 = it == 1 }, Modifier.fillMaxWidth())
            }
        }
        orderChips(page)
        item(key = "head") {
            SectionHeader(
                "Videos",
                meta = "%,d of %,d".format(chosen.size, shown.size),
                action = if (shown.isEmpty()) null else if (all) "Select none" else "Select all",
                onAction = { tickAll(shown) },
                top = Space.l,
            )
        }
        if (shown.isEmpty())
            item(key = "empty") { EmptyState(Icons.Outlined.VideoLibrary, "Nothing to shrink here", "No videos here can be made much smaller.") }
        val rows: Rows<Video> = { some ->
            items(some, key = { it.id }) { v ->
                val on = v.id !in kept
                val flip = { kept = if (on) kept + v.id else kept - v.id }
                ListRow(
                    dateLabel(v.taken),
                    subtitle = "${quality(v)} · ${formatBytes(v.bytes)} → ${formatBytes(Videos.estimate(v, to))} · ${duration(v.durationMs)}",
                    leading = { VideoThumb(v.asPhoto()) { playing = v } },
                    trailing = { Checkbox(checked = on, onCheckedChange = { flip() }) },
                    onClick = flip,
                )
            }
        }
        if (page.byTrip) tripSections(page.sections, { it.bytes }, { some -> (if (some.all { it.id !in kept }) "Select none" else "Select all") to { tickAll(some) } }, rows)
        else rows(shown)
    }
    playing?.let { v ->
        val on = v.id !in kept
        VideoPlayer(v, dismiss = { playing = null }) {
            SelectsButton(if (on) "Keep full size" else "Shrink this one", { kept = if (on) kept + v.id else kept - v.id }, kind = ButtonKind.Secondary, size = ButtonSize.S)
        }
    }
}

/** A video's 48dp row thumbnail with a play mark; tapping it plays the video when [play] is set. */
@Composable
private fun VideoThumb(photo: Photo, play: (() -> Unit)?) {
    val colors = Selects.colors
    Box(
        Modifier.size(Space.xxl)
            .clip(Corners.Thumb)
            .then(if (play != null) Modifier.clickable(role = Role.Button, onClickLabel = "Play", onClick = play) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Thumb(photo, Modifier.fillMaxSize(), size = 192)
        Box(Modifier.size(Space.l).clip(Corners.Pill).background(colors.photoScrim), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = colors.onPhoto, modifier = Modifier.size(20.dp))
        }
    }
}

/** A video full screen with the usual controls and sound. [actions] sit at the top end. */
@Composable
internal fun VideoPlayer(video: Video, dismiss: () -> Unit, detail: String = "${quality(video)} · ${formatBytes(video.bytes)}", actions: @Composable RowScope.() -> Unit = {}) {
    val context = LocalContext.current
    val colors = Selects.colors
    val player =
        remember(video.id) {
            Players.builder(context)
                .setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
                .build()
                .apply {
                    setMediaItem(MediaItem.fromUri(video.uri.toUri()))
                    prepare()
                    play()
                }
        }
    DisposableEffect(player) { onDispose { player.release() } }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = dismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // Video plays on black in both themes, like any viewer.
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim)) {
            AndroidView(
                factory = { PlayerView(it).apply { this.player = player; useController = true; setShowNextButton(false); setShowPreviousButton(false) } },
                modifier = Modifier.fillMaxSize().systemBarsPadding(),
            )
            PreviewHeader(video.taken, detail, dismiss, actions)
        }
    }
}

/** Over a photo or video shown large: back, when it was taken, [detail], and what can be done with it. */
@Composable
private fun PreviewHeader(taken: Long, detail: String, dismiss: () -> Unit, actions: @Composable RowScope.() -> Unit) {
    val colors = Selects.colors
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = Space.xs, end = Space.m), verticalAlignment = Alignment.CenterVertically) {
        SelectsIconButton(Icons.AutoMirrored.Outlined.ArrowBack, "Back", dismiss, tint = colors.onPhoto)
        Column(Modifier.weight(1f).padding(start = Space.xxs)) {
            Text(dateLabel(taken), style = Selects.type.titleMedium, color = colors.onPhoto, maxLines = 1)
            Text(detail, style = Selects.type.labelMedium, color = colors.onPhoto.copy(alpha = 0.7f), maxLines = 1)
        }
        actions()
    }
}

/** A cleared photo large, or a cleared video playing, with its date, size and days left. */
@Composable
private fun ClearedPreview(item: app.selects.mobile.ClearedItem, dismiss: () -> Unit, deleteForGood: () -> Unit, restore: () -> Unit) {
    val left = app.selects.mobile.Cleared.daysLeft(item)
    val days = "%,d day%s left".format(left, if (left == 1) "" else "s")
    val actions: @Composable RowScope.() -> Unit = {
        SelectsIconButton(Icons.Outlined.DeleteForever, "Delete for good", deleteForGood, tint = Selects.colors.onPhoto)
        SelectsButton("Restore", restore, size = ButtonSize.S)
    }
    if (item.video) {
        val video = item.asVideo()
        return VideoPlayer(video, dismiss, "${duration(item.durationMs)} · ${formatBytes(item.bytes)} · $days", actions)
    }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = dismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim)) {
            ZoomablePhoto(item.asPhoto(), active = true, shared = false, onZoom = {}, onTap = dismiss, modifier = Modifier.fillMaxSize())
            PreviewHeader(item.taken, "${formatBytes(item.bytes)} · $days", dismiss, actions)
        }
    }
}

private val dateFormat = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.ENGLISH)

private fun dateLabel(ms: Long): String =
    if (ms <= 0) "Unknown date" else java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(dateFormat)

/** Long videos: open one, Selects finds its best stretch, you watch it and keep it. */
@Composable
fun LongVideosScreen(
    videos: List<Video>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    find: suspend (Video) -> VideoMoments.Moment?,
    trips: List<TripSpan> = emptyList(),
    keep: (Video, Long, Long) -> Unit,
) {
    val page = rememberTripPage("long", videos, trips, listOf(Order.LARGEST, Order.TRIP, Order.NEWEST), { it.taken }, { it.bytes })
    var open by remember { mutableStateOf<Video?>(null) }
    var playing by remember { mutableStateOf<Video?>(null) }
    PushedPage("Cut long videos", contentPadding, back) {
        intro(if (videos.isEmpty()) null else "Saves 15-30 s of a video as a new file.")
        orderChips(page)
        if (!page.byTrip && videos.isNotEmpty()) item(key = "head") { SectionHeader("Long videos", count = videos.size, top = Space.l) }
        if (videos.isEmpty())
            item(key = "empty") { EmptyState(Icons.Outlined.ContentCut, "No long videos", "Videos longer than a few minutes are listed here.") }
        val rows: Rows<Video> = { some ->
            items(some, key = { it.id }) { v ->
                ListRow(
                    v.album.ifBlank { v.name },
                    subtitle = "${duration(v.durationMs)} · ${formatBytes(v.bytes)}",
                    leading = { VideoThumb(v.asPhoto()) { playing = v } },
                    onClick = { open = v },
                )
            }
        }
        if (page.byTrip) tripSections(page.sections, { it.bytes }, { null }, rows) else rows(page.items)
    }
    playing?.let { v ->
        VideoPlayer(v, dismiss = { playing = null }) {
            SelectsButton("Choose part", { playing = null; open = v }, kind = ButtonKind.Secondary, size = ButtonSize.S)
        }
    }
    open?.let { v -> GoodPartSheet(v, find, dismiss = { open = null }) { from, to -> keep(v, from, to); open = null } }
}

/** Finds the best stretch, plays it on a loop, and lets the owner nudge either end before keeping it. */
@Composable
internal fun GoodPartSheet(
    video: Video,
    find: suspend (Video) -> VideoMoments.Moment?,
    dismiss: () -> Unit,
    confirm: String = "Keep this part",
    /** The shortest and longest part that can be kept. */
    allowed: LongRange = 1_000L..Long.MAX_VALUE,
    keep: (Long, Long) -> Unit,
) {
    var looking by remember(video.id) { mutableStateOf(true) }
    var range by remember(video.id) { mutableStateOf(0f..1f) }
    LaunchedEffect(video.id) {
        val found = find(video) ?: VideoMoments.Moment(0, VideoMoments.windowFor(video.durationMs).coerceAtMost(video.durationMs))
        range = found.fromMs.toFloat() / video.durationMs..found.toMs.toFloat() / video.durationMs
        looking = false
    }
    val from = (range.start * video.durationMs).toLong()
    val to = (range.endInclusive * video.durationMs).toLong()
    val colors = Selects.colors
    GlassSheet(onDismiss = dismiss, title = "Part to keep") {
        Box(
            Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xs).fillMaxWidth().aspectRatio(16f / 9f).clip(Corners.Card).background(MaterialTheme.colorScheme.scrim),
            contentAlignment = Alignment.Center,
        ) {
            if (looking)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(Modifier.size(Space.l), color = colors.onPhoto, strokeWidth = 2.dp)
                    Text("Finding the best part", style = Selects.type.labelMedium, color = colors.onPhoto, maxLines = 1, modifier = Modifier.padding(top = Space.xs))
                }
            else ClipPlayer(video, from, to)
        }
        // The slider and times are there from the start (disabled while looking), so nothing moves.
        RangeSlider(value = range, onValueChange = { range = it }, enabled = !looking, modifier = Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.xs))
        Text(
            if (looking) "Looking…" else "${duration(from)} – ${duration(to)} of ${duration(video.durationMs)}",
            style = Selects.type.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = Space.Gutter),
        )
        SheetButtons("Cancel", dismiss, confirm, enabled = !looking && to - from in allowed) { keep(from, to) }
    }
}

/** Plays [fromMs]..[toMs] of a video on a loop with its sound (so what is said can be heard), restarting when the range changes. */
@Composable
private fun ClipPlayer(video: Video, fromMs: Long, toMs: Long) {
    val context = LocalContext.current
    val colors = Selects.colors
    var muted by remember { mutableStateOf(false) }
    val player =
        remember(video.id) {
            Players.builder(context)
                // Takes audio focus like any player, so music pauses while the clip plays.
                .setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
                .build()
                .apply { repeatMode = Player.REPEAT_MODE_ONE }
        }
    DisposableEffect(player) { onDispose { player.release() } }
    LaunchedEffect(muted) { player.volume = if (muted) 0f else 1f }
    LaunchedEffect(fromMs, toMs) {
        player.setMediaItem(
            MediaItem.Builder().setUri(video.uri.toUri())
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(fromMs).setEndPositionMs(toMs).build())
                .build()
        )
        player.prepare()
        player.play()
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { PlayerView(it).apply { useController = false; this.player = player } }, modifier = Modifier.fillMaxSize())
        Box(
            Modifier.align(Alignment.BottomEnd).size(Space.xxl).clip(Corners.Pill).clickable(role = Role.Button, onClick = { muted = !muted }),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(Space.xl).clip(Corners.Pill).background(colors.photoScrim), contentAlignment = Alignment.Center) {
                Icon(
                    if (muted) Icons.AutoMirrored.Outlined.VolumeOff else Icons.AutoMirrored.Outlined.VolumeUp,
                    contentDescription = if (muted) "Sound on" else "Mute",
                    tint = colors.onPhoto,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

/** RAW files: copies with a JPEG twin go to the trash; old lone ones become JPEGs first. */
@Composable
fun RawScreen(
    copies: Boolean,
    photos: List<Photo>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    open: (List<Photo>, Int) -> Unit,
    trips: List<TripSpan> = emptyList(),
    act: (List<Photo>) -> Unit,
) {
    val orders = if (copies) listOf(Order.LARGEST, Order.TRIP, Order.NEWEST) else listOf(Order.OLDEST, Order.TRIP, Order.LARGEST)
    val page = rememberTripPage("raw$copies", photos, trips, orders, { it.taken }, { it.bytes })
    val shown = page.items
    // Keep-first: nothing starts ticked.
    var picked by rememberSaveable(copies) { mutableStateOf(emptySet<Long>()) }
    LaunchedEffect(photos) { picked = picked intersect photos.map { it.id }.toSet() }
    val chosen = shown.filter { it.id in picked }
    val all = shown.isNotEmpty() && chosen.size == shown.size
    fun tickAll(some: List<Photo>) {
        val ids = some.mapTo(HashSet()) { it.id }
        picked = if (picked.containsAll(ids)) picked - ids else picked + ids
    }
    PushedPage(
        if (copies) "RAW copies" else "Old RAW files",
        contentPadding,
        back,
        actionBar =
            if (photos.isEmpty()) null
            else {
                {
                    SummaryActionBar(
                        title =
                            when {
                                chosen.isEmpty() -> "Nothing ticked"
                                copies -> "%,d RAW%s going · %s".format(chosen.size, s(chosen.size), formatBytes(chosen.sumOf { it.bytes }))
                                else -> "Could free ~" + formatBytes(Raws.saving(chosen))
                            },
                        detail =
                            when {
                                chosen.isEmpty() && copies -> "Tick RAW files to clear"
                                chosen.isEmpty() -> "Tick RAW files to save as JPEG"
                                copies -> TRASH_LINE
                                else -> "%,d RAW%s · originals stay".format(chosen.size, s(chosen.size))
                            },
                        button = if (copies) "Clear" else "Save as JPEG",
                        enabled = chosen.isNotEmpty(),
                    ) {
                        act(chosen)
                        if (!copies) back()
                    }
                }
            },
    ) {
        intro(
            if (photos.isEmpty()) null
            else if (copies) "Each has a JPEG. The JPEG stays."
            else "Saves a JPEG. The RAW file stays until you clear it."
        )
        if (photos.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.Camera, "No RAW files", "RAW files found here are listed on this page.") }
            return@PushedPage
        }
        orderChips(page)
        item(key = "head") {
            SectionHeader("RAW files", count = shown.size, action = if (all) "Untick all" else "Tick all", onAction = { tickAll(shown) }, top = Space.l)
        }
        val rows: Rows<Photo> = { some ->
            tileRows(some, { it.id }, captioned = false) { p ->
                val on = p.id in picked
                val flip = { picked = if (on) picked - p.id else picked + p.id }
                PhotoTile(
                    p,
                    Modifier.fillMaxWidth(),
                    size = 320,
                    onClick = { open(shown, shown.indexOf(p)) },
                    onLongClick = flip,
                    overlay = {
                        if (copies) TileCheck(on, if (on) "Keep this one" else "Clear this one", flip, tone = CheckTone.Going)
                        else TileCheck(on, if (on) "Chosen" else "Choose", flip)
                    },
                )
            }
        }
        if (page.byTrip) tripSections(page.sections, { it.bytes }, { some -> (if (some.all { it.id in picked }) "Untick all" else "Tick all") to { tickAll(some) } }, rows)
        else rows(shown)
    }
}

/** Recently cleared: what is in the phone's trash, with the days left, and Restore. */
@Composable
fun ClearedScreen(
    items: List<app.selects.mobile.ClearedItem>,
    contentPadding: PaddingValues,
    back: () -> Unit,
    deleteForGood: (List<app.selects.mobile.ClearedItem>) -> Unit = {},
    restore: (List<app.selects.mobile.ClearedItem>) -> Unit = {},
    /** Chosen from the start, for screenshots. */
    start: Set<Long> = emptySet(),
    trips: List<TripSpan> = emptyList(),
) {
    // By trip, the photos and videos of a trip sit together in the order they were taken.
    val page =
        rememberTripPage(
            "cleared", items, trips, listOf(Order.TRIP, Order.TAKEN, Order.LEAVING), { it.taken }, { it.bytes },
            leaving = { it.expires }, inTrip = compareBy<app.selects.mobile.ClearedItem> { it.taken }.thenBy { it.uri },
        )
    // By address: a photo and a video can carry the same number.
    var picked by remember { mutableStateOf(items.filter { it.id in start }.map { it.uri }.toSet()) }
    var shown by remember { mutableStateOf<app.selects.mobile.ClearedItem?>(null) }
    val cleared = page.items
    val chosen = cleared.filter { it.uri in picked }
    fun chooseAll(some: List<app.selects.mobile.ClearedItem>) {
        val uris = some.mapTo(HashSet()) { it.uri }
        picked = if (picked.containsAll(uris)) picked - uris else picked + uris
    }
    shown?.let { item ->
        ClearedPreview(
            item,
            { shown = null },
            deleteForGood = {
                shown = null
                deleteForGood(listOf(item))
            },
        ) {
            shown = null
            restore(listOf(item))
        }
    }
    PushedPage(
        "Recently cleared",
        contentPadding,
        back,
        actionBar =
            if (cleared.isEmpty()) null
            else {
                {
                    GlassActionBar {
                        ActionSummary(
                            if (chosen.isEmpty()) "Nothing chosen" else "%,d chosen".format(chosen.size),
                            if (chosen.isEmpty()) "Tap to choose, hold to look" else if (chosen.size > TRASH_BATCH) "First %,d now".format(TRASH_BATCH) else formatBytes(chosen.sumOf { it.bytes }),
                        )
                        if (chosen.isNotEmpty())
                            // Android asks once more. What it leaves in the trash is still here after.
                            SelectsButton("Delete", { deleteForGood(chosen) }, kind = ButtonKind.Secondary, size = ButtonSize.L)
                        SelectsButton(
                            "Restore",
                            { restore(chosen) },
                            size = ButtonSize.L,
                            enabled = chosen.isNotEmpty(),
                        )
                    }
                }
            },
    ) {
        intro(if (cleared.isEmpty()) null else "Files stay here for 30 days, then Android deletes them. They use space until then.")
        if (cleared.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.RestoreFromTrash, "Nothing here", "Cleared files stay here for 30 days.") }
            return@PushedPage
        }
        orderChips(page)
        item(key = "head") {
            SectionHeader(
                "Waiting",
                meta = "%,d · %s".format(cleared.size, formatBytes(cleared.sumOf { it.bytes })),
                action = if (chosen.size == cleared.size) "Choose none" else "Choose all",
                onAction = { chooseAll(cleared) },
                top = Space.l,
            )
        }
        val rows: Rows<app.selects.mobile.ClearedItem> = { some ->
            tileRows(some, { it.uri }, captioned = false) { item ->
                val on = item.uri in picked
                PhotoTile(
                    item.asPhoto(),
                    Modifier.fillMaxWidth(),
                    size = 320,
                    selected = on,
                    onClick = { picked = if (on) picked - item.uri else picked + item.uri },
                    onLongClick = { shown = item },
                    badge = { Badge("%,dd left".format(app.selects.mobile.Cleared.daysLeft(item))) },
                    overlay = {
                        // The tick of a chosen one takes this corner.
                        if (item.video && !on)
                            Box(Modifier.align(Alignment.TopEnd).padding(Space.xs).size(20.dp).clip(Corners.Pill).background(Selects.colors.photoScrim), contentAlignment = Alignment.Center) {
                                Icon(Icons.Outlined.PlayArrow, contentDescription = "Video", tint = Selects.colors.onPhoto, modifier = Modifier.size(14.dp))
                            }
                        if (item.taken > 0) Badge(dateLabel(item.taken), Modifier.align(Alignment.BottomStart).padding(Space.xs))
                    },
                )
            }
        }
        if (page.byTrip) tripSections(page.sections, { it.bytes }, { some -> (if (some.all { it.uri in picked }) "Choose none" else "Choose all") to { chooseAll(some) } }, rows)
        else rows(cleared)
    }
}

const val SPACE_CLEARED = "space:cleared"

private fun Replacements.Done.asPhoto() =
    Photo(original, originalUri, "", "ready", null, null, null, "unreviewed", null, bytes = originalBytes, source = "gallery")

/** "Shrunk", "Cut 0:24 of 3:10", "RAW → JPEG". */
internal fun replacedKind(r: Replacements.Done): String =
    when {
        r.isCut -> if (r.toMs > r.fromMs && r.durationMs > 0) "Cut ${duration(r.toMs - r.fromMs)} of ${duration(r.durationMs)}" else "Cut: only part kept"
        r.kind == Replacements.RAW -> "RAW → JPEG"
        r.kind == Replacements.PHOTO -> "Photo, same resolution"
        else -> "Shrunk"
    }

/**
 * Originals that now have a smaller copy, to confirm one by one before they go. Whole copies
 * (shrunk videos, JPEGs of RAW files) and cuts are listed apart, and cuts never start ticked: a
 * cut kept only part of its video, so its original holds the rest.
 */
@Composable
fun ReplacedScreen(items: List<Replacements.Done>, contentPadding: PaddingValues, back: () -> Unit, trips: List<TripSpan> = emptyList(), keep: (Set<String>) -> Unit = {}, trash: (Set<String>) -> Unit) {
    val page = rememberTripPage("replaced", items, trips, listOf(Order.SUGGESTED, Order.TRIP, Order.NEWEST, Order.LARGEST), { it.taken }, { it.saved })
    val whole = page.items.filter { !it.isCut }
    val cuts = page.items.filter { it.isCut }
    var picked by rememberSaveable { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(items) { picked = picked intersect items.map { it.key }.toSet() }
    val chosen = page.items.filter { it.key in picked }
    fun tickAll(some: List<Replacements.Done>) {
        val keys = some.mapTo(HashSet()) { it.key }
        picked = if (picked.containsAll(keys)) picked - keys else picked + keys
    }
    var confirmCuts by remember { mutableStateOf(false) }
    var confirmKeep by remember { mutableStateOf(false) }
    var comparing by remember { mutableStateOf<String?>(null) }
    val flip = { r: Replacements.Done -> picked = if (r.key in picked) picked - r.key else picked + r.key }
    PushedPage(
        "Smaller copies",
        contentPadding,
        back,
        actionBar =
            if (items.isEmpty()) null
            else {
                {
                    GlassActionBar {
                        ActionSummary(
                            if (chosen.isEmpty()) "Nothing ticked" else "%,d original%s".format(chosen.size, s(chosen.size)),
                            if (chosen.isEmpty()) "Keep or clear originals" else formatBytes(chosen.sumOf { it.originalBytes }),
                        )
                        SelectsButton("Keep", { confirmKeep = true }, kind = ButtonKind.Secondary, size = ButtonSize.L, enabled = chosen.isNotEmpty())
                        SelectsButton(
                            "Clear",
                            { if (chosen.any { it.isCut }) confirmCuts = true else trash(chosen.map { it.key }.toSet()) },
                            size = ButtonSize.L,
                            enabled = chosen.isNotEmpty(),
                        )
                    }
                }
            },
    ) {
        intro(if (items.isEmpty()) null else "Tap to compare. Clear removes the original. Keep removes the copy.")
        if (items.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.Compress, "Nothing waiting", "Finished copies are listed here.") }
            return@PushedPage
        }
        orderChips(page)
        if (whole.isNotEmpty()) {
            item(key = "whole-head") {
                val all = whole.all { it.key in picked }
                SectionHeader(
                    "Whole copies",
                    count = whole.size,
                    action = if (all) "Untick all" else "Tick all",
                    onAction = { tickAll(whole) },
                    top = Space.l,
                )
            }
            item(key = "whole-note") { Note("Full length, smaller file.") }
            val rows: Rows<Replacements.Done> = { some ->
                items(some, key = { "w" + it.key }) { r -> ReplacedRow(r, r.key in picked, { comparing = r.key }) { flip(r) } }
            }
            // Cuts stay in their own list below, so a trip's "Tick all" never takes one along.
            if (page.byTrip) tripSections(page.sectionsWith { !it.isCut }, { it.originalBytes }, { some -> (if (some.all { it.key in picked }) "Untick all" else "Tick all") to { tickAll(some) } }, rows)
            else rows(whole)
        }
        if (cuts.isNotEmpty()) {
            item(key = "cuts-head") { SectionHeader("Cuts", count = cuts.size, top = if (whole.isEmpty()) Space.l else Space.Section) }
            item(key = "cuts-note") { Note("Only the chosen part was saved.") }
            items(cuts, key = { "c" + it.key }) { r -> ReplacedRow(r, r.key in picked, { comparing = r.key }) { flip(r) } }
        }
    }
    items.firstOrNull { it.key == comparing }?.let { r ->
        CompareScreen(r, r.asPhoto(), r.key in picked, { comparing = null }, { flip(r) })
    }
    if (confirmKeep) {
        val n = chosen.size
        val cut = chosen.any { it.isCut }
        GlassSheet(onDismiss = { confirmKeep = false }, title = "Keep %,d original%s?".format(n, s(n))) {
            SheetText(
                (if (n == 1) "Deletes the smaller copy permanently. The original is not changed." else "Deletes the smaller copies permanently. The originals are not changed.") +
                    if (cut) " This includes cut videos." else ""
            )
            SheetButtons("Cancel", { confirmKeep = false }, if (n == 1) "Delete copy" else "Delete copies") {
                confirmKeep = false
                keep(chosen.map { it.key }.toSet())
            }
        }
    }
    if (confirmCuts) {
        val n = chosen.count { it.isCut }
        GlassSheet(onDismiss = { confirmCuts = false }, title = "Clear %,d full-length original%s?".format(n, s(n))) {
            SheetText("Only the cut part of ${if (n == 1) "it" else "each"} stays. The rest of the video goes to the trash with the original, and is gone when the trash empties.")
            SheetButtons("Cancel", { confirmCuts = false }, "Clear anyway") {
                confirmCuts = false
                trash(chosen.map { it.key }.toSet())
            }
        }
    }
}

/** A line under a section header saying what the section holds. */
@Composable
internal fun Note(text: String) {
    Text(
        text,
        style = Selects.type.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.xxs),
    )
}

/** Tapping the row compares the two; only the checkbox ticks the original to go. */
@Composable
private fun ReplacedRow(r: Replacements.Done, on: Boolean, compare: () -> Unit, flip: () -> Unit) {
    ListRow(
        replacedKind(r),
        subtitle = "${formatBytes(r.originalBytes)} → ${formatBytes(r.copyBytes)}" + if (r.isCut) " · part kept" else "",
        leading = { if (r.isVideo) VideoThumb(r.asPhoto(), null) else app.selects.mobile.ui.design.RowThumb(r.asPhoto()) },
        trailing = {
            if (on) Badge("Going", tone = BadgeTone.Going)
            Checkbox(checked = on, onCheckedChange = { flip() })
        },
        onClick = compare,
    )
}

/** Photos the owner told Clean up never to suggest: look through them, and let any back in. */
@Composable
fun ProtectedScreen(photos: List<Photo>, contentPadding: PaddingValues, back: () -> Unit, open: (List<Photo>, Int) -> Unit, unprotect: (List<Photo>) -> Unit) {
    var picked by remember { mutableStateOf(emptySet<Long>()) }
    val chosen = photos.filter { it.id in picked }
    PushedPage(
        "Protected photos",
        contentPadding,
        back,
        actionBar =
            if (photos.isEmpty()) null
            else {
                {
                    SummaryActionBar(
                        title = if (chosen.isEmpty()) "Nothing chosen" else "Allow %,d again".format(chosen.size),
                        detail = if (chosen.isEmpty()) "Tick photos to allow" else "Clean up can suggest them",
                        button = "Allow",
                        enabled = chosen.isNotEmpty(),
                    ) {
                        unprotect(chosen)
                        picked = emptySet()
                    }
                }
            },
    ) {
        intro(if (photos.isEmpty()) null else "Clean up does not suggest these.")
        if (photos.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.Shield, "No protected photos", "Untick a photo in Clean up to protect it.") }
            return@PushedPage
        }
        item(key = "head") { SectionHeader("Keeping", count = photos.size, top = Space.l) }
        tileRows(photos, { it.id }, captioned = false) { p ->
            val on = p.id in picked
            val flip = { picked = if (on) picked - p.id else picked + p.id }
            PhotoTile(p, Modifier.fillMaxWidth(), size = 320, onClick = { open(photos, photos.indexOf(p)) }, onLongClick = flip, overlay = { TileCheck(on, if (on) "Chosen" else "Choose", flip) })
        }
    }
}
