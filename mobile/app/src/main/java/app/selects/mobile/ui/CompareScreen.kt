package app.selects.mobile.ui

import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import app.selects.mobile.db.Photo
import app.selects.mobile.video.Players
import app.selects.mobile.video.Replacements
import app.selects.mobile.util.formatBytes
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.Chip
import app.selects.mobile.ui.design.ChipRow
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.SelectsIconButton
import kotlin.math.abs
import kotlinx.coroutines.delay

/** How the original and its copy share the screen. */
enum class CompareLayout(val label: String) {
    /** Original over copy: best for wide videos on an upright phone. */
    STACKED("Stacked"),
    SIDE("Side by side"),
    /** Both in the same place, with a line to drag across. */
    SLIDER("Slider"),
}

/** The zoom both pictures share, so the same detail is on both. */
@Stable
private class Zoom {
    var scale by mutableFloatStateOf(1f)
    var x by mutableFloatStateOf(0f)
    var y by mutableFloatStateOf(0f)

    /** [x] and [y] are shares of the frame, so they mean the same in frames of any size. */
    fun move(zoom: Float, panX: Float, panY: Float, size: IntSize) {
        scale = (scale * zoom).coerceIn(1f, 8f)
        val edge = (scale - 1) / 2
        x = (x + panX / size.width.coerceAtLeast(1)).coerceIn(-edge, edge)
        y = (y + panY / size.height.coerceAtLeast(1)).coerceIn(-edge, edge)
    }

    fun flip() {
        if (scale > 1f) {
            scale = 1f
            x = 0f
            y = 0f
        } else scale = 3f
    }
}

/**
 * The original and its smaller copy, together, before anything is cleared. Videos play in step from
 * the same moment; pinch to look closer and both zoom to the same spot. The owner decides here
 * whether the copy is good enough: [accept] ticks the original to go.
 */
@Composable
internal fun CompareScreen(item: Replacements.Done, original: Photo, ticked: Boolean, dismiss: () -> Unit, accept: () -> Unit, startAs: CompareLayout = CompareLayout.STACKED) {
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        CompareContent(item, original, ticked, dismiss, accept, startAs)
    }
}

@Composable
internal fun CompareContent(item: Replacements.Done, original: Photo, ticked: Boolean, dismiss: () -> Unit, accept: () -> Unit, startAs: CompareLayout = CompareLayout.STACKED) {
    val context = LocalContext.current
    val colors = Selects.colors
    var layout by rememberSaveable { mutableStateOf(startAs) }
    val zoom = remember { Zoom() }
    var split by remember { mutableFloatStateOf(0.5f) }
    val pair = if (item.isVideo) remember(item.original) { PlayerPair(context, item) } else null
    DisposableEffect(pair) { onDispose { pair?.release() } }
    if (pair != null) LaunchedEffect(pair) { pair.keepInStep() }

    val before: @Composable (Modifier) -> Unit = { m -> Picture(m, zoom, pair?.original, original, pair?.aspect) }
    val after: @Composable (Modifier) -> Unit = { m -> Picture(m, zoom, pair?.copy, original.copy(id = -original.id, uri = item.copy), pair?.aspect) }
    val beforeTag: @Composable BoxScope.(Alignment) -> Unit = { at -> Tag("Original", pair?.originalSize, item.originalBytes, pair != null && !pair.copySound, Modifier.align(at)) { pair?.listen(false) } }
    val afterTag: @Composable BoxScope.(Alignment) -> Unit = { at -> Tag("Copy", pair?.copySize, item.copyBytes, pair != null && pair.copySound, Modifier.align(at)) { pair?.listen(true) } }

    // Video is judged on black in both themes, like any viewer.
    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            SelectsIconButton(Icons.AutoMirrored.Outlined.ArrowBack, "Back", dismiss, tint = colors.onPhoto)
            Text("Original and copy", style = Selects.type.titleMedium, color = colors.onPhoto, maxLines = 1, modifier = Modifier.padding(start = Space.xxs))
        }
        Dark {
            ChipRow(Modifier.padding(vertical = Space.xs)) { CompareLayout.entries.forEach { l -> Chip(l.label, layout == l, { layout = l }) } }
        }
        val touch =
            Modifier.pointerInput(Unit) { detectTransformGestures { _, pan, z, _ -> zoom.move(z, pan.x, pan.y, size) } }
                .pointerInput(Unit) { detectTapGestures(onTap = { pair?.toggle() }, onDoubleTap = { zoom.flip() }) }
        when (layout) {
            CompareLayout.STACKED ->
                Column(Modifier.weight(1f).fillMaxWidth().then(touch), verticalArrangement = Arrangement.spacedBy(Space.Grid)) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { before(Modifier.fillMaxSize()); beforeTag(Alignment.TopStart) }
                    Box(Modifier.weight(1f).fillMaxWidth()) { after(Modifier.fillMaxSize()); afterTag(Alignment.TopStart) }
                }
            CompareLayout.SIDE ->
                Row(Modifier.weight(1f).fillMaxWidth().then(touch), horizontalArrangement = Arrangement.spacedBy(Space.Grid)) {
                    Box(Modifier.weight(1f).fillMaxHeight()) { before(Modifier.fillMaxSize()); beforeTag(Alignment.TopStart) }
                    Box(Modifier.weight(1f).fillMaxHeight()) { after(Modifier.fillMaxSize()); afterTag(Alignment.TopStart) }
                }
            CompareLayout.SLIDER ->
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().then(touch)) {
                    val width = maxWidth
                    after(Modifier.fillMaxSize())
                    before(Modifier.fillMaxSize().drawWithContent { clipRect(right = size.width * split) { this@drawWithContent.drawContent() } })
                    beforeTag(Alignment.TopStart)
                    afterTag(Alignment.TopEnd)
                    // The line to drag; its touch area is wider than it looks.
                    Box(
                        Modifier.offset(x = width * split - 24.dp)
                            .width(48.dp)
                            .fillMaxHeight()
                            .pointerInput(Unit) {
                                detectTransformGestures { _, pan, _, _ -> split = (split + pan.x / width.toPx()).coerceIn(0.02f, 0.98f) }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.width(2.dp).fillMaxHeight().background(colors.onPhoto))
                        Box(Modifier.width(6.dp).fillMaxHeight(0.08f).clip(Corners.Pill).background(colors.onPhoto))
                    }
                }
        }
        if (pair != null) Transport(pair)
        Text(
            pair?.problem ?: if (pair != null) "Pinch to look closer. Tap a label to hear that one." else "Pinch to look closer.",
            style = Selects.type.labelMedium,
            color = colors.onPhoto.copy(alpha = 0.7f),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = Space.Gutter, vertical = Space.xs),
        )
        Dark {
            Row(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                SelectsButton("Keep original", { if (ticked) accept(); dismiss() }, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L)
                SelectsButton("Copy is good", { if (!ticked) accept(); dismiss() }, Modifier.weight(1f), size = ButtonSize.L)
            }
        }
    }
}

/** The dark theme's controls, whatever the app's theme: this screen is always black. */
@Composable
private fun Dark(content: @Composable () -> Unit) = SelectsTheme(darkTheme = true, content = content)

/** One of the two: a playing video or a still, fitted whole and zoomed with the other. */
@Composable
private fun Picture(modifier: Modifier, zoom: Zoom, player: Player?, still: Photo, aspect: Float?) {
    Box(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.x * size.width
                translationY = zoom.y * size.height
            },
            contentAlignment = Alignment.Center,
        ) {
            if (player == null) Still(still)
            else
                AndroidView(
                    // A texture, not a surface: it clips and zooms with the page. Both videos get the same treatment.
                    factory = { TextureView(it) },
                    update = { (player as? ExoPlayer)?.setVideoTextureView(it) },
                    onRelease = { (player as? ExoPlayer)?.clearVideoTextureView(it) },
                    modifier = Modifier.aspectRatio(aspect ?: (16f / 9f)),
                )
        }
    }
}

/** The file itself, not a thumbnail of it: what is being judged is its detail. */
@Composable
private fun Still(photo: Photo) {
    val context = LocalContext.current
    var image by remember(photo.uri) { mutableStateOf(Images.cachedFull(photo, STILL)) }
    LaunchedEffect(photo.uri) { if (image == null) image = Images.full(context, photo, STILL) }
    image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
}

private const val STILL = 3072

/** "Original · 2160p · 412 MB". For videos a tap makes this the one you hear. */
@Composable
private fun Tag(name: String, size: VideoSize?, bytes: Long, heard: Boolean, modifier: Modifier, listen: () -> Unit) {
    val colors = Selects.colors
    val quality = size?.takeIf { it.width > 0 }?.let { "${minOf(it.width, it.height)}p" }
    Row(
        modifier.padding(Space.xs).clip(Corners.Pill).background(colors.photoScrim).clickable(role = Role.Button, onClick = listen).padding(horizontal = Space.s, vertical = Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(name, style = Selects.type.labelLarge, color = colors.onPhoto, maxLines = 1)
            Text(listOfNotNull(quality, formatBytes(bytes)).joinToString(" · "), style = Selects.type.labelMedium, color = colors.onPhoto, maxLines = 1)
        }
        if (heard) Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = "You hear this one", tint = colors.onPhoto, modifier = Modifier.padding(start = Space.xs).size(18.dp))
    }
}

@Composable
private fun Transport(pair: PlayerPair) {
    val colors = Selects.colors
    var dragging by remember { mutableStateOf<Float?>(null) }
    Row(Modifier.fillMaxWidth().padding(start = Space.xs, end = Space.Gutter), verticalAlignment = Alignment.CenterVertically) {
        SelectsIconButton(if (pair.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (pair.playing) "Pause" else "Play", pair::toggle, tint = colors.onPhoto)
        Dark {
            Slider(
                value = dragging ?: if (pair.duration > 0) (pair.position.toFloat() / pair.duration).coerceIn(0f, 1f) else 0f,
                onValueChange = {
                    dragging = it
                    pair.seek((it * pair.duration).toLong())
                },
                onValueChangeFinished = { dragging = null },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** What to do about two players [drift] ms apart (copy minus original). */
internal enum class Nudge { NONE, SLOWER, FASTER, JUMP }

internal fun nudge(drift: Long): Nudge =
    when {
        abs(drift) > 400 -> Nudge.JUMP
        drift > 40 -> Nudge.SLOWER
        drift < -40 -> Nudge.FASTER
        else -> Nudge.NONE
    }

/** The original and its copy, playing the same moment. A cut's original plays only the part kept. */
@Stable
private class PlayerPair(context: android.content.Context, item: Replacements.Done) {
    var playing by mutableStateOf(true)
        private set

    var position by mutableLongStateOf(0L)
        private set

    var duration by mutableLongStateOf(0L)
        private set

    var copySound by mutableStateOf(false)
        private set

    var originalSize by mutableStateOf<VideoSize?>(null)
        private set

    var copySize by mutableStateOf<VideoSize?>(null)
        private set

    var problem by mutableStateOf<String?>(null)
        private set

    /** The shape of the picture, the same for both. */
    val aspect: Float?
        get() = (originalSize ?: copySize)?.takeIf { it.height > 0 }?.let { it.width * it.pixelWidthHeightRatio / it.height }

    val original: ExoPlayer =
        player(context, "original", { originalSize = it }) {
            MediaItem.Builder()
                .setUri(item.originalUri.toUri())
                .apply {
                    if (item.isCut && item.toMs > item.fromMs)
                        setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(item.fromMs).setEndPositionMs(item.toMs).build())
                }
                .build()
        }
    val copy: ExoPlayer = player(context, "copy", { copySize = it }) { MediaItem.fromUri(item.copy.toUri()) }

    init {
        listen(false)
    }

    private fun player(context: android.content.Context, name: String, sized: (VideoSize) -> Unit, media: () -> MediaItem): ExoPlayer =
        Players.builder(context).build().apply {
            addListener(
                object : Player.Listener {
                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        if (videoSize.width > 0) sized(videoSize)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        problem = "The $name can't be played here."
                    }
                }
            )
            setMediaItem(media())
            prepare()
        }

    fun listen(toCopy: Boolean) {
        copySound = toCopy
        original.volume = if (toCopy) 0f else 1f
        copy.volume = if (toCopy) 1f else 0f
    }

    fun toggle() {
        playing = !playing
    }

    fun seek(to: Long) {
        position = to
        original.seekTo(to)
        copy.seekTo(to)
    }

    /**
     * Starts both only when both can play, loops them together, and takes out drift: a small one by
     * playing the copy 5% faster or slower for a moment, a big one by jumping.
     */
    suspend fun keepInStep() {
        while (true) {
            val both = listOf(original, copy)
            duration = both.map { it.duration }.filter { it > 0 }.minOrNull() ?: 0L
            if (both.any { it.playbackState == Player.STATE_ENDED }) {
                seek(0)
            }
            val can = both.all { it.playbackState == Player.STATE_READY }
            both.forEach { it.playWhenReady = playing && can }
            position = original.currentPosition
            if (can && playing)
                when (nudge(copy.currentPosition - original.currentPosition)) {
                    Nudge.JUMP -> copy.seekTo(original.currentPosition)
                    Nudge.SLOWER -> copy.setPlaybackSpeed(0.95f)
                    Nudge.FASTER -> copy.setPlaybackSpeed(1.05f)
                    Nudge.NONE -> copy.setPlaybackSpeed(1f)
                }
            delay(100)
        }
    }

    fun release() {
        original.release()
        copy.release()
    }
}
