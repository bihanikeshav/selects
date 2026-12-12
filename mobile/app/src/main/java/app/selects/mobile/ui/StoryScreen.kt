package app.selects.mobile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.selects.mobile.Album
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.selects.mobile.FrameFill
import app.selects.mobile.InstaFormat
import app.selects.mobile.MediaAccess
import app.selects.mobile.Reels
import app.selects.mobile.Slide
import app.selects.mobile.Video
import app.selects.mobile.VideoMoments
import app.selects.mobile.Videos
import app.selects.mobile.ui.design.SelectsSwitch
import java.io.File
import app.selects.mobile.InstaFrame
import app.selects.mobile.InstaFrames
import app.selects.mobile.Photo
import app.selects.mobile.Role as PickRole
import app.selects.mobile.StoryPick
import app.selects.mobile.StoryPicker
import app.selects.mobile.StoryAlternatives
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import app.selects.mobile.ui.design.ActionBarHeight
import app.selects.mobile.ui.design.TabBarMargin
import app.selects.mobile.TripCull
import app.selects.mobile.faces.Face
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.LargeTitle
import app.selects.mobile.ui.design.PhotoTile
import app.selects.mobile.ui.design.SectionHeader
import app.selects.mobile.ui.design.SegmentedControl
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SelectsIconButton
import app.selects.mobile.ui.design.SkeletonBlock
import app.selects.mobile.ui.design.SkeletonLine
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.selects.mobile.ui.design.scrolledUnder
import app.selects.mobile.ui.design.scrolledPast
import app.selects.mobile.ui.design.TopBarHeight
import app.selects.mobile.ui.design.largeTitleHeight
import app.selects.mobile.ui.design.TileCaption
import app.selects.mobile.ui.design.bleed

/** Frames in a story: two to twenty. */
private val FrameRange = 2..20

/** A face in the "who's in it" strip. */
private val StripFace = 56.dp

/**
 * A trip in 2 to 20 frames, ready to post: every place gets a frame before any place gets two,
 * and a weak day still gets its best view and its best photo of people.
 */
@Composable
fun StoryScreen(
    album: Album,
    cull: TripCull?,
    contentPadding: PaddingValues,
    placeOf: (Photo) -> String?,
    back: () -> Unit,
    people: List<app.selects.mobile.PersonCard> = emptyList(),
    meId: Long? = null,
    /** For previews: the frame whose swap sheet starts open. */
    previewSwap: Int? = null,
    /** The trip's videos; null reads them from the phone. */
    videos: List<Video>? = null,
    startFormat: InstaFormat = InstaFormat.FEED,
    open: (List<Photo>, Int) -> Unit,
) {
    val context = LocalContext.current
    // Who the story is about. By default: you, groups and places. Tap a face to add someone's
    // solo photos; tap again to leave them out entirely.
    var include by rememberSaveable(album.key) { mutableStateOf(listOf<Long>()) }
    var exclude by rememberSaveable(album.key) { mutableStateOf(listOf<Long>()) }
    val inTrip =
        remember(cull, people) {
            val counts = cull?.signals.orEmpty().values.flatMap { it.people.orEmpty() }.groupingBy { it }.eachCount()
            people.filter { (counts[it.person.id] ?: 0) >= 2 }.sortedByDescending { counts[it.person.id] ?: 0 }.take(8)
        }
    var format by rememberSaveable(album.key) { mutableStateOf(startFormat) }
    // Frames the owner adjusted, per format; the rest are worked out from the faces.
    val adjusted = remember(album.key, format) { mutableStateMapOf<Long, InstaFrame>() }
    var editing by remember { mutableStateOf<Photo?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val most = FrameRange.last.coerceAtMost(album.photos.size).coerceAtLeast(FrameRange.first)
    var count by rememberSaveable(album.key) { mutableIntStateOf(10.coerceAtMost(album.photos.size).coerceAtLeast(FrameRange.first)) }
    val picked by
        produceState<List<StoryPick>?>(null, album.key, count, cull, include, exclude) {
            value =
                withContext(Dispatchers.Default) {
                    StoryPicker.pick(
                        album.photos,
                        count,
                        cull?.signals.orEmpty(),
                        cull?.verdicts,
                        placeOf,
                        album.photos.minOfOrNull { it.taken },
                        include = include.toSet(),
                        exclude = exclude.toSet(),
                    )
                }
        }
    // Frames the owner swapped for an alternative, by position; a new pick starts over.
    val swaps = remember(picked) { mutableStateMapOf<Int, Photo>() }
    val tripStart = remember(album.key) { album.photos.minOfOrNull { it.taken } }
    val picks: List<StoryPick>? =
        picked?.mapIndexed { i, p -> swaps[i]?.let { StoryPick(it, StoryAlternatives.caption(it, tripStart, placeOf), p.role) } ?: p }
    var swapping by remember { mutableStateOf<Int?>(previewSwap) }
    val snackbar = remember { SnackbarHostState() }
    val faces by
        produceState(emptyMap<Long, List<Face>>(), picks) {
            val ids = picks.orEmpty().map { it.photo.id }
            if (ids.isNotEmpty()) value = withContext(Dispatchers.IO) { runCatching { app.selects.mobile.faces.Faces.facesIn(context, ids) }.getOrDefault(emptyMap()) }
        }
    fun frameOf(photo: Photo, aspect: Float): InstaFrame = adjusted[photo.id] ?: InstaFrames.auto(aspect, format, faces[photo.id].orEmpty())

    var fill by rememberSaveable { mutableStateOf(PostSettings.fill(context)) }
    val reel = format == InstaFormat.REEL

    val tripVideos by
        produceState(videos.orEmpty(), album.key) {
            if (videos == null && MediaAccess.videos(context)) value = withContext(Dispatchers.IO) { Reels.tripVideos(Videos.list(context), album.photos) }
        }
    // Which videos are in. A Reel starts with a few that match its photos; a post starts with none.
    var chosenClips by rememberSaveable(album.key, format) { mutableStateOf<List<Long>?>(null) }
    val suggested = remember(tripVideos, picked) { Reels.suggest(tripVideos, picked.orEmpty().map { it.photo }, SuggestedClips).map { it.id } }
    val clipIds = chosenClips ?: if (reel) suggested else emptyList()
    // The part of each video that is used: its best stretch once found, or what the owner chose.
    val parts = remember(album.key, reel) { mutableStateMapOf<Long, Pair<Long, Long>>() }
    val clipLength = if (reel) Reels.REEL_CLIP_MS else Reels.POST_CLIP_MS
    suspend fun bestPart(video: Video, lengthMs: Long): VideoMoments.Moment? =
        if (video.durationMs <= lengthMs) VideoMoments.Moment(0, video.durationMs)
        else withContext(Dispatchers.Default) { VideoMoments.find(context, video, lengthMs) }
    LaunchedEffect(clipIds, tripVideos, reel) {
        for (id in clipIds) {
            val video = tripVideos.firstOrNull { it.id == id } ?: continue
            if (id in parts) continue
            bestPart(video, clipLength)?.let { if (id !in parts) parts[id] = it.fromMs to it.toMs }
        }
    }
    val clips =
        clipIds.mapNotNull { id -> tripVideos.firstOrNull { it.id == id } }.map { v -> parts[v.id]?.let { Slide.Clip(v, it.first, it.second) } ?: Reels.middle(v, clipLength) }
    val slides: List<Slide>? = picks?.let { Reels.order(it, clips) }
    var seconds by rememberSaveable(album.key) { mutableIntStateOf(30) }
    var highlights by rememberSaveable(album.key) { mutableStateOf(false) }
    var editingClip by remember { mutableStateOf<Video?>(null) }
    var made by remember { mutableStateOf<Video?>(null) }
    var percent by remember { mutableIntStateOf(0) }

    fun aspectFrame(photo: Photo) = frameOf(photo, photo.aspect.toFloat().takeIf { it > 0f } ?: 1f)

    /** Makes one video of [parts] and puts it in the gallery. */
    suspend fun video(parts: List<Slide>, timing: List<Long>, shape: InstaFormat, name: String): Uri? {
        val file = File(context.cacheDir, "post-${System.nanoTime()}.mp4")
        return try {
            if (!Reels.render(context, parts, timing, shape, fill, file, ::aspectFrame) { percent = it }) null
            else withContext(Dispatchers.IO) { Reels.save(context, file, album.title, name) }
        } finally {
            file.delete()
        }
    }

    fun makeReel() {
        val all = slides?.takeIf { it.isNotEmpty() } ?: return
        exporting = true
        percent = 0
        scope.launch {
            val timing = Reels.timing(all, seconds * 1000L)
            val uri = video(all, timing, InstaFormat.REEL, "${app.selects.mobile.ShareSets.folder(album.title)} reel")
            exporting = false
            if (uri == null) Toast.makeText(context, "Could not make the Reel. Try again.", Toast.LENGTH_SHORT).show()
            else made = Video(ContentUris.parseId(uri), uri.toString(), "Reel", 0, timing.sum(), InstaFormat.REEL.width, InstaFormat.REEL.height, System.currentTimeMillis(), "", "")
        }
    }

    fun export() {
        val chosen = picks ?: return
        val all = slides ?: return
        exporting = true
        scope.launch {
            val caption = InstaFrames.caption(album.title, album.group.dateLabel, chosen.map { it.caption.substringAfter(", ", "") })
            val stamp = System.currentTimeMillis()
            val uris = ArrayList<Uri>()
            val wanted = all.size + if (highlights && format == InstaFormat.FEED) 1 else 0
            percent = 0
            if (wanted > all.size) {
                // Short bits of everything, as the first slide.
                val bits = Reels.order(chosen, tripVideos.filter { it.id in (chosenClips ?: suggested) }.map { v ->
                    val best = bestPart(v, Reels.REEL_CLIP_MS)
                    if (best != null) Slide.Clip(v, best.fromMs, best.toMs) else Reels.middle(v, Reels.REEL_CLIP_MS)
                })
                video(bits, Reels.timing(bits, HighlightsMs), format, "00 highlights")?.let { uris += it }
            }
            for ((i, slide) in all.withIndex()) {
                when (slide) {
                    is Slide.Clip -> video(listOf(slide), listOf(slide.lengthMs), format, "%02d clip".format(i + 1))
                    is Slide.Shot ->
                        withContext(Dispatchers.IO) {
                            runCatching {
                                    val frame = InstaFrames.render(context, slide.photo, format, aspectFrame(slide.photo), fill)
                                    InstaFrames.saveOne(context, album.title, i, stamp, frame).also { frame.recycle() }
                                }
                                .getOrNull()
                        }
                }?.let { uris += it }
            }
            exporting = false
            if (uris.isEmpty()) {
                Toast.makeText(context, "Could not save the frames. Try again.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Caption", caption))
            Toast.makeText(context, if (uris.size < wanted) "Saved ${uris.size} of $wanted. The rest could not be made." else "Saved to your gallery. Caption copied.", Toast.LENGTH_LONG).show()
            app.selects.mobile.ShareSets.share(context, uris, if (all.all { it is Slide.Shot } && uris.size == all.size) "image/jpeg" else "*/*", null, "Post to", caption)
        }
    }

    val grid = rememberLazyGridState()
    val scheme = MaterialTheme.colorScheme
    val fade = app.selects.mobile.ui.design.motion(androidx.compose.animation.core.tween<Float>(Motion.StandardMs, easing = Motion.Standard))
    Box(Modifier.fillMaxSize()) {
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar(
                "${album.title} story",
                topInset = contentPadding.calculateTopPadding(),
                scrolledUnder = grid.scrolledUnder(),
                showTitle = grid.scrolledPast(0, contentPadding.calculateTopPadding() + TopBarHeight, largeTitleHeight()),
                navigation = back,
            )
        },
        actionBar = {
            GlassActionBar {
                if (!reel) SelectsButton(
                    "Preview",
                    { picks?.let { p -> open(p.map { it.photo }, 0) } },
                    Modifier.weight(1f),
                    kind = ButtonKind.Secondary,
                    size = ButtonSize.L,
                    enabled = picks != null,
                )
                SelectsButton(
                    when {
                        exporting && percent in 1..99 -> "Making video, $percent%"
                        exporting -> "Saving…"
                        reel -> "Make Reel"
                        else -> "Save and post"
                    },
                    { if (reel) makeReel() else export() },
                    Modifier.weight(1f),
                    size = ButtonSize.L,
                    enabled = picks != null && !exporting,
                )
            }
        },
    ) { inner ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = grid,
            contentPadding = PaddingValues(start = Space.Gutter, end = Space.Gutter, top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(Space.Related),
            verticalArrangement = Arrangement.spacedBy(Space.s),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "head") {
                Column {
                    LargeTitle("${album.title} story", Modifier.bleed())
                    Text(
                        if (reel) reelSummary(slides.orEmpty(), seconds) else summary(picks.orEmpty()),
                        style = Selects.type.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = Space.xxs),
                    )
                    // Shape and length: a segmented control and a stepper, both fixed size.
                    Row(Modifier.fillMaxWidth().padding(top = Space.m), verticalAlignment = Alignment.CenterVertically) {
                        SegmentedControl(
                            InstaFormat.entries.map { it.label },
                            InstaFormat.entries.indexOf(format),
                            { format = InstaFormat.entries[it] },
                            Modifier.weight(1f),
                        )
                        Row(Modifier.padding(start = Space.s), verticalAlignment = Alignment.CenterVertically) {
                            SelectsIconButton(Icons.Outlined.Remove, "Fewer frames", { if (count > FrameRange.first) count-- }, filled = true, size = ButtonSize.S.height)
                            Text(
                                "%d".format(count),
                                style = Selects.type.labelLarge,
                                color = scheme.onSurface,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                modifier = Modifier.width(Space.xl),
                            )
                            SelectsIconButton(Icons.Outlined.Add, "More frames", { if (count < most) count++ }, filled = true, size = ButtonSize.S.height)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = Space.m), verticalAlignment = Alignment.CenterVertically) {
                        Text("Around whole photos", style = Selects.type.labelLarge, color = scheme.onSurfaceVariant, maxLines = 2, modifier = Modifier.weight(0.5f).padding(end = Space.s))
                        SegmentedControl(
                            FrameFill.entries.map { if (it == FrameFill.COLOUR) "Colour" else it.label },
                            FrameFill.entries.indexOf(fill),
                            {
                                fill = FrameFill.entries[it]
                                PostSettings.setFill(context, fill)
                            },
                            Modifier.weight(1f),
                        )
                    }
                    if (reel)
                        Row(Modifier.fillMaxWidth().padding(top = Space.m), verticalAlignment = Alignment.CenterVertically) {
                            Text("Length", style = Selects.type.labelLarge, color = scheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.weight(0.5f).padding(end = Space.s))
                            SegmentedControl(ReelSeconds.map { "$it s" }, ReelSeconds.indexOf(seconds), { seconds = ReelSeconds[it] }, Modifier.weight(1f))
                        }
                    if (format == InstaFormat.FEED)
                        Row(
                            Modifier.fillMaxWidth().padding(top = Space.m).clip(Corners.Thumb).clickable(role = Role.Switch) { highlights = !highlights },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Open with a highlights video", style = Selects.type.labelLarge, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            SelectsSwitch(checked = highlights, onCheckedChange = { highlights = it })
                        }
                }
            }
            if (tripVideos.isNotEmpty())
                item(span = { GridItemSpan(maxLineSpan) }, key = "clips") {
                    Column(Modifier.bleed()) {
                        SectionHeader("Clips", meta = "tap to add or remove", top = Space.l)
                        LazyRow(contentPadding = PaddingValues(horizontal = Space.Gutter), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                            items(tripVideos.size, key = { tripVideos[it].id }) { i ->
                                val v = tripVideos[i]
                                val on = v.id in clipIds
                                PhotoTile(
                                    v.asPhoto(),
                                    Modifier.width(ClipTile),
                                    shape = Corners.Card,
                                    size = 256,
                                    selected = on,
                                    onClick = {
                                        if (on) chosenClips = clipIds - v.id
                                        else if (reel || clipIds.size + (picks?.size ?: count) < FrameRange.last) chosenClips = clipIds + v.id
                                        else Toast.makeText(context, "A post holds ${FrameRange.last}. Use fewer photos first.", Toast.LENGTH_SHORT).show()
                                    },
                                    badge = { Badge(duration(v.durationMs)) },
                                )
                            }
                        }
                    }
                }
            if (inTrip.isNotEmpty())
                item(span = { GridItemSpan(maxLineSpan) }, key = "who") {
                    Column(Modifier.bleed()) {
                        SectionHeader("Who's in it", meta = "tap to add or leave out", top = Space.l)
                        LazyRow(contentPadding = PaddingValues(horizontal = Space.Gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                            items(inTrip.size, key = { inTrip[it].person.id }) { i ->
                                val card = inTrip[i]
                                val id = card.person.id
                                val isMe = id == meId
                                val state =
                                    when {
                                        id in exclude -> -1
                                        id in include || isMe -> 1
                                        else -> 0
                                    }
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier =
                                        Modifier.width(StripFace + Space.xs).clip(Corners.Thumb).clickable(enabled = !isMe, role = Role.Button) {
                                            when (state) {
                                                0 -> include = include + id
                                                1 -> {
                                                    include = include - id
                                                    exclude = exclude + id
                                                }
                                                else -> exclude = exclude - id
                                            }
                                        },
                                ) {
                                    FaceAvatar(
                                        card.cover,
                                        card.face,
                                        StripFace,
                                        when (state) {
                                            1 -> Modifier.border(2.dp, scheme.primary, Corners.Pill)
                                            -1 -> Modifier.alpha(0.35f)
                                            else -> Modifier
                                        },
                                    )
                                    Text(
                                        when {
                                            isMe -> "You"
                                            state == 1 -> "+ ${card.person.name}"
                                            state == -1 -> "No ${card.person.name}"
                                            else -> card.person.name
                                        },
                                        style = Selects.type.labelMedium,
                                        color = if (state == -1) scheme.onSurfaceVariant else scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = Space.xxs),
                                    )
                                }
                            }
                        }
                    }
                }
            item(span = { GridItemSpan(maxLineSpan) }, key = "frames") {
                SectionHeader(if (reel) "In order" else "Frames", Modifier.bleed(), meta = "tap one to change", top = Space.l)
            }
            // One slot per frame, by position: a placeholder until its pick lands, so nothing moves.
            val shown = slides
            if (shown != null && shown.isEmpty())
                item(span = { GridItemSpan(maxLineSpan) }, key = "none") {
                    EmptyState(Icons.Outlined.Slideshow, "No frames yet", "This trip has no photos to pick from.", Modifier.bleed())
                }
            else
                items(shown?.size ?: count, key = { "frame$it" }) { i ->
                    val slide = shown?.getOrNull(i)
                    Column(
                        Modifier.clip(Corners.Card).clickable(enabled = slide != null) {
                            when (slide) {
                                is Slide.Shot -> swapping = slide.pick
                                is Slide.Clip -> editingClip = slide.video
                                null -> {}
                            }
                        }
                    ) {
                        Box(Modifier.fillMaxWidth().aspectRatio(format.aspect).clip(Corners.Card)) {
                            if (slide == null) SkeletonBlock(Modifier.fillMaxSize())
                            else {
                                // A swapped frame crossfades to its new photo.
                                Crossfade(slide, animationSpec = fade, label = "frame") { s ->
                                    when (s) {
                                        is Slide.Shot -> FramedPhoto(s.photo, format, { aspect -> frameOf(s.photo, aspect) }, Modifier.fillMaxSize(), fill = fill)
                                        is Slide.Clip -> FramedPhoto(s.video.asPhoto(), format, { aspect -> InstaFrames.auto(aspect, format) }, Modifier.fillMaxSize(), fill = fill)
                                    }
                                }
                                Badge("%d".format(i + 1), Modifier.align(Alignment.TopStart).padding(Space.xs))
                                if (slide is Slide.Clip) Badge(duration(slide.lengthMs), Modifier.align(Alignment.BottomEnd).padding(Space.xs), icon = Icons.Outlined.PlayArrow)
                            }
                        }
                        when (slide) {
                            null ->
                                Column(Modifier.padding(top = Space.xs)) {
                                    SkeletonLine(Selects.type.labelMedium, 1f)
                                    SkeletonLine(Selects.type.labelMedium, 0.6f)
                                }
                            is Slide.Shot -> TileCaption(slide.caption)
                            is Slide.Clip -> TileCaption("Clip")
                        }
                    }
                }
        }
    }
    // Undo for a swap: above the action bar, the one floating bar stays put.
    SnackbarHost(
        snackbar,
        Modifier.align(Alignment.BottomCenter).padding(bottom = contentPadding.calculateBottomPadding() + ActionBarHeight + TabBarMargin + Space.xs),
    )
    }
    swapping?.let { i ->
        val frame = picks?.getOrNull(i)
        if (frame == null) {
            if (picks != null) swapping = null
            return@let
        }
        val story = picks.orEmpty().map { it.photo }
        val sections by
            produceState<List<StoryAlternatives.Section>?>(null, frame.photo.id, story) {
                value =
                    withContext(Dispatchers.Default) {
                        StoryAlternatives.find(frame.photo, story, album.photos, cull?.signals.orEmpty(), cull?.verdicts, cull?.stacks.orEmpty(), placeOf)
                    }
            }
        GlassSheet(onDismiss = { swapping = null }, title = "Swap this photo") {
            SwapSheet(
                frame.photo,
                sections,
                swap = { photo ->
                    val before = swaps[i]
                    swaps[i] = photo
                    swapping = null
                    scope.launch {
                        val result = snackbar.showSnackbar("Frame %d swapped".format(i + 1), actionLabel = "Undo", duration = SnackbarDuration.Short)
                        if (result == SnackbarResult.ActionPerformed) {
                            if (before == null) swaps.remove(i) else swaps[i] = before
                        }
                    }
                },
                adjust = {
                    swapping = null
                    editing = frame.photo
                },
                seeDay = {
                    swapping = null
                    val day = StoryAlternatives.sameDay(frame.photo, album.photos)
                    open(day, day.indexOfFirst { it.id == frame.photo.id }.coerceAtLeast(0))
                },
            )
        }
    }
    editingClip?.let { v ->
        val longest = if (reel) 15_000L else 60_000L
        GoodPartSheet(v, { bestPart(it, clipLength) }, dismiss = { editingClip = null }, confirm = "Use this part", allowed = (if (reel) 1_000L else Reels.MIN_MS)..longest) { from, to ->
            parts[v.id] = from to to
            editingClip = null
        }
    }
    made?.let { v ->
        VideoPlayer(v, dismiss = { made = null }) {
            SelectsButton("Post it", { app.selects.mobile.ShareSets.shareVideo(context, Uri.parse(v.uri)) }, size = ButtonSize.S)
        }
    }
    editing?.let { photo ->
        val list = picks.orEmpty().map { it.photo }
        FrameEditor(
            photo,
            format,
            fill,
            current = { aspect -> frameOf(photo, aspect) },
            change = { adjusted[photo.id] = it },
            reset = { adjusted.remove(photo.id) },
            viewFull = {
                editing = null
                open(list, list.indexOfFirst { it.id == photo.id }.coerceAtLeast(0))
            },
            close = { editing = null },
        )
    }
}

/** Alternatives in a sheet are 1:1 tiles, three to a row. */
private const val SwapColumns = 3

/**
 * "Swap this photo": the frame's photo first (marked), then its alternatives by tier under a one
 * line label ("Same moment", "Same day · Leh"), best first, three to a row. One tap swaps.
 */
@Composable
internal fun SwapSheet(current: Photo, sections: List<StoryAlternatives.Section>?, swap: (Photo) -> Unit, adjust: () -> Unit, seeDay: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().heightIn(max = Space.xxl * 11).verticalScroll(rememberScrollState()).padding(horizontal = Space.Gutter),
    ) {
        val rows: List<Pair<String?, List<Photo?>>> =
            when {
                sections == null -> listOf<Pair<String?, List<Photo?>>>(null to listOf(current, null, null))
                sections.isEmpty() -> listOf<Pair<String?, List<Photo?>>>(null to listOf(current))
                // The frame's own photo leads its own moment or day; otherwise it gets a row.
                sections.first().tier == StoryAlternatives.Tier.MOMENT || sections.first().tier == StoryAlternatives.Tier.DAY_PLACE ->
                    sections.mapIndexed { n, sec -> sec.label to (if (n == 0) listOf(current) + sec.photos else sec.photos) }
                else -> listOf<Pair<String?, List<Photo?>>>("In the story" to listOf(current)) + sections.map { it.label to it.photos }
            }
        rows.forEachIndexed { n, (label, photos) ->
            if (label != null)
                Text(
                    label,
                    style = Selects.type.labelLarge,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = if (n == 0) Space.xs else Space.m, bottom = Space.xs),
                )
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                photos.chunked(SwapColumns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                        row.forEach { p ->
                            when {
                                p == null -> SkeletonBlock(Modifier.weight(1f).aspectRatio(1f))
                                p.id == current.id ->
                                    PhotoTile(p, Modifier.weight(1f), shape = Corners.Card, size = 320, selected = true, badge = { Badge("Now") })
                                else -> PhotoTile(p, Modifier.weight(1f), shape = Corners.Card, size = 320, onClick = { swap(p) })
                            }
                        }
                        repeat(SwapColumns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        if (sections != null && sections.isEmpty())
            Text(
                "Nothing else from this day and place.",
                style = Selects.type.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(top = Space.s),
            )
    }
    Row(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        SelectsButton("Adjust crop", adjust, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.M)
        SelectsButton("All from this day", seeDay, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.M)
    }
}

/** A Reel's length choices, in seconds. */
private val ReelSeconds = listOf(15, 30, 60)
private const val HighlightsMs = 15_000L
private const val SuggestedClips = 4
private val ClipTile = 88.dp

private fun reelSummary(slides: List<Slide>, seconds: Int): String {
    if (slides.isEmpty()) return "Your trip as one video."
    val clips = slides.count { it is Slide.Clip }
    val photos = slides.size - clips
    val length = duration(Reels.timing(slides, seconds * 1000L).sum())
    return "$photos photos" + (if (clips > 0) ", $clips ${if (clips == 1) "clip" else "clips"}" else "") + ", $length. Add music in Instagram."
}

/** What the owner chose last time for posts. */
private object PostSettings {
    private fun prefs(context: android.content.Context) = context.getSharedPreferences("post", 0)

    fun fill(context: android.content.Context): FrameFill = FrameFill.entries.firstOrNull { it.name == prefs(context).getString("fill", null) } ?: FrameFill.BLACK

    fun setFill(context: android.content.Context, fill: FrameFill) = prefs(context).edit().putString("fill", fill.name).apply()
}

private fun summary(picks: List<StoryPick>): String {
    if (picks.isEmpty()) return "Picking one frame per moment, in trip order."
    val places = picks.mapNotNull { it.caption.substringAfter(", ", "").ifBlank { null } }.distinct().size
    val people = picks.count { it.role == PickRole.PEOPLE }
    val views = picks.count { it.role == PickRole.VIEW }
    val parts = buildList {
        if (places > 1) add("$places places")
        if (views > 0) add("$views views")
        if (people > 0) add("$people with people")
    }
    return if (parts.isEmpty()) "One frame per moment, in trip order."
    else parts.joinToString(", ").replaceFirstChar { it.uppercase() } + ". In trip order."
}

/**
 * A photo as it will be posted: cropped to the frame, or whole with [fill] around it.
 * [frameFor] gets the photo's real shape, read from its thumbnail.
 */
@Composable
internal fun FramedPhoto(photo: Photo, format: InstaFormat, frameFor: (Float) -> InstaFrame, modifier: Modifier = Modifier, size: Int = 512, fill: FrameFill = FrameFill.BLACK) {
    val context = LocalContext.current
    var image by remember(photo.uri, size) { mutableStateOf(Images.cached(photo, size)) }
    LaunchedEffect(photo.uri, size) { if (image == null) image = Images.thumbnail(context, photo, size) }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        val bitmap = image ?: return@Box
        val aspect = bitmap.width.toFloat() / bitmap.height
        val frame = frameFor(aspect)
        if (frame.fit) {
            // The same fill the saved frame gets.
            when (fill) {
                FrameFill.BLACK -> Box(Modifier.fillMaxSize().background(Color.Black))
                FrameFill.COLOUR -> {
                    val colour = remember(bitmap) { Color(InstaFrames.averageColour(bitmap.asAndroidBitmap())) }
                    Box(Modifier.fillMaxSize().background(colour))
                }
                FrameFill.BLUR -> {
                    val soft = remember(bitmap, format) { InstaFrames.blurred(bitmap.asAndroidBitmap(), format).asImageBitmap() }
                    androidx.compose.foundation.Image(soft, null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                }
            }
            androidx.compose.foundation.Image(bitmap, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else CroppedImage(bitmap, InstaFrames.window(aspect, format, frame), Modifier.fillMaxSize())
    }
}

/** Draws only [window] (fractions of the image) of a bitmap, filling the space. */
@Composable
private fun CroppedImage(bitmap: ImageBitmap, window: android.graphics.RectF, modifier: Modifier) {
    Canvas(modifier) {
        drawImage(
            bitmap,
            srcOffset = IntOffset((window.left * bitmap.width).roundToInt(), (window.top * bitmap.height).roundToInt()),
            srcSize =
                IntSize(
                    (window.width() * bitmap.width).roundToInt().coerceIn(1, bitmap.width),
                    (window.height() * bitmap.height).roundToInt().coerceIn(1, bitmap.height),
                ),
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        )
    }
}

/** One photo's frame, large: drag to move the crop, or show the photo whole. */
@Composable
private fun FrameEditor(
    photo: Photo,
    format: InstaFormat,
    fill: FrameFill,
    current: (Float) -> InstaFrame,
    change: (InstaFrame) -> Unit,
    reset: () -> Unit,
    viewFull: () -> Unit,
    close: () -> Unit,
) {
    val context = LocalContext.current
    var image by remember(photo.uri) { mutableStateOf(Images.cached(photo, 1024)) }
    LaunchedEffect(photo.uri) { if (image == null) image = Images.thumbnail(context, photo, 1024) }
    GlassSheet(onDismiss = close, title = "Frame") {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter), horizontalAlignment = Alignment.CenterHorizontally) {
            val bitmap = image
            val aspect = bitmap?.let { it.width.toFloat() / it.height } ?: (photo.aspect.toFloat().takeIf { it > 0f } ?: 1f)
            val frame = current(aspect)
            var size by remember { mutableStateOf(IntSize.Zero) }
            Box(
                Modifier.fillMaxWidth(if (format == InstaFormat.FEED) 0.8f else 0.62f)
                    .padding(top = Space.xs)
                    .aspectRatio(format.aspect)
                    .clip(Corners.Card)
                    .onSizeChanged { size = it }
                    .pointerInput(frame.fit, aspect, format) {
                        if (frame.fit) return@pointerInput
                        detectDragGestures { change0, drag ->
                            change0.consume()
                            if (size.width > 0 && size.height > 0)
                                change(InstaFrames.moved(aspect, format, current(aspect), drag.x / size.width, drag.y / size.height))
                        }
                    }
            ) {
                FramedPhoto(photo, format, { current(it) }, Modifier.fillMaxSize(), size = 1024, fill = fill)
            }
            SegmentedControl(
                listOf("Crop", "Whole photo"),
                if (frame.fit) 1 else 0,
                { if (it == 0) { if (frame.fit) change(InstaFrame(false, 0.5f, 0.45f)) } else change(frame.copy(fit = true)) },
                Modifier.fillMaxWidth().padding(top = Space.m),
            )
            Text(
                if (frame.fit) "The whole photo, nothing cut off." else "Drag to choose what stays in the frame.",
                style = Selects.type.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.fillMaxWidth().padding(top = Space.xs),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.fillMaxWidth().padding(top = Space.m)) {
                SelectsButton("Reset", reset, Modifier.weight(1f), kind = ButtonKind.Tertiary, size = ButtonSize.M)
                SelectsButton("View photo", viewFull, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.M)
                SelectsButton("Done", close, Modifier.weight(1f), size = ButtonSize.M)
            }
        }
    }
}

/** Shares the original photos in story order, so the carousel keeps that order. */
private fun share(context: android.content.Context, photos: List<Photo>) {
    if (photos.isEmpty()) return
    val uris = ArrayList(photos.map { Uri.parse(it.uri) })
    val intent =
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    context.startActivity(Intent.createChooser(intent, "Share story"))
}

/** The Stories tab: every trip, its strongest photo, one tap to its story. */
@Composable
fun StoriesTab(state: app.selects.mobile.UiState, contentPadding: PaddingValues, open: (Album) -> Unit) {
    val trips = state.albums.filter { it.group.kind == app.selects.mobile.GroupKind.TRIP }
    val grid = rememberLazyGridState()
    val scheme = MaterialTheme.colorScheme
    GlassScaffold(
        contentPadding,
        topBar = {
            GlassTopBar("Stories", topInset = contentPadding.calculateTopPadding(), scrolledUnder = grid.scrolledUnder(), showTitle = grid.scrolledPast(0, contentPadding.calculateTopPadding() + TopBarHeight, largeTitleHeight()))
        },
    ) { inner ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = grid,
            contentPadding = PaddingValues(start = Space.Gutter, end = Space.Gutter, top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding()),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.m),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "head") {
                Column {
                    LargeTitle("Stories", Modifier.bleed())
                    Text(
                        "Each trip in a few frames, ready to post.",
                        style = Selects.type.bodyMedium,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(top = Space.xxs, bottom = Space.xs),
                    )
                }
            }
            if (trips.isEmpty())
                item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                    EmptyState(Icons.Outlined.Slideshow, "No trips yet", "Trips appear once your photos have places.", Modifier.bleed())
                }
            itemsIndexed(trips, key = { _, a -> a.key }) { _, album ->
                val cover = state.culls[album.key]?.best?.firstOrNull()?.photo ?: album.covers.firstOrNull()
                Column(Modifier.clip(Corners.Card).clickable { open(album) }) {
                    if (cover != null) PhotoTile(cover, Modifier.fillMaxWidth(), aspect = 4f / 5f, shape = Corners.Card, size = 512)
                    else SkeletonBlock(Modifier.fillMaxWidth().aspectRatio(4f / 5f))
                    Text(album.title, style = Selects.type.titleMedium, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = Space.xs))
                    Text(album.group.dateLabel, style = Selects.type.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
