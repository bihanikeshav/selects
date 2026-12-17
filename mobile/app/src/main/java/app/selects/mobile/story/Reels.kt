package app.selects.mobile.story

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.GallerySave
import app.selects.mobile.video.Video

/** One thing in a post, in order: a photo, or part of a video. */
sealed interface Slide {
    val taken: Long

    /** [pick] is the photo's place among the picks, which swapping and cropping go by. */
    data class Shot(val photo: Photo, val caption: String, val pick: Int) : Slide {
        override val taken
            get() = photo.taken
    }

    data class Clip(val video: Video, val fromMs: Long, val toMs: Long) : Slide {
        override val taken
            get() = video.taken

        val lengthMs
            get() = toMs - fromMs
    }
}

/**
 * Videos made for posting: a clip cut to the post's shape, and a Reel that runs through a trip's
 * photos and clips. Originals are only read; every result is a new file in Movies/Selects/Instagram.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object Reels {
    private const val TAG = "SelectsReel"
    /** Instagram takes no video shorter than this. */
    const val MIN_MS = 3_000L
    /** A clip inside a post, unless the owner stretches it. */
    const val POST_CLIP_MS = 15_000L
    const val REEL_CLIP_MS = 3_000L
    private const val PHOTO_MIN_MS = 800L
    private const val PHOTO_MAX_MS = 3_000L
    private const val EDGE_MS = 2 * 3_600_000L
    private const val FPS = 30
    private const val BITRATE = 12_000_000

    /** The camera's videos from the trip, oldest first. Not chat videos or our own copies. */
    fun tripVideos(all: List<Video>, photos: List<Photo>): List<Video> {
        val times = photos.map { it.taken }.filter { it > 0 }
        if (times.isEmpty()) return emptyList()
        val range = times.min() - EDGE_MS..times.max() + EDGE_MS
        return all.filter { it.taken in range && it.durationMs >= MIN_MS && it.relativePath.startsWith("DCIM/") && !it.name.contains(" cut.") }.sortedBy { it.taken }
    }

    /** Up to [max] videos shot closest to the picked photos, no two from the same half hour. */
    fun suggest(videos: List<Video>, picks: List<Photo>, max: Int): List<Video> {
        val chosen = ArrayList<Video>()
        for (v in videos.sortedBy { v -> picks.minOfOrNull { abs(it.taken - v.taken) } ?: 0L }) {
            if (chosen.size >= max) break
            if (chosen.none { abs(it.taken - v.taken) < 30 * 60_000L }) chosen += v
        }
        return chosen.sortedBy { it.taken }
    }

    /** The first pick stays the opener; the rest of the photos and the clips follow in trip order. */
    fun order(picks: List<StoryPick>, clips: List<Slide.Clip>): List<Slide> {
        val shots = picks.mapIndexed { i, p -> Slide.Shot(p.photo, p.caption, i) }
        // Merged, so the photos keep the order they were picked in even where one was swapped.
        val rest = shots.drop(1).toMutableList()
        val out = ArrayList<Slide>(shots.take(1))
        for (clip in clips.sortedBy { it.taken }) {
            while (rest.isNotEmpty() && rest.first().taken <= clip.taken) out += rest.removeAt(0)
            out += clip
        }
        return out + rest
    }

    /** The middle of a video, for when there is nothing better to go by. */
    fun middle(video: Video, lengthMs: Long): Slide.Clip {
        val length = min(lengthMs, video.durationMs)
        val from = (video.durationMs - length) / 2
        return Slide.Clip(video, from, from + length)
    }

    /** How long each slide shows: clips play out, photos share what is left of [totalMs]. */
    fun timing(slides: List<Slide>, totalMs: Long): List<Long> {
        val clips = slides.filterIsInstance<Slide.Clip>().sumOf { it.lengthMs }
        val photos = slides.count { it is Slide.Shot }
        val each = if (photos == 0) 0 else ((totalMs - clips) / photos).coerceIn(PHOTO_MIN_MS, PHOTO_MAX_MS)
        return slides.map { if (it is Slide.Clip) it.lengthMs else each }
    }

    /**
     * Renders [slides] into one H.264 video of [format]'s size. Photos drift in slowly unless shown
     * whole; a video that would lose too much to a crop is shown whole over [fill]. Clips keep their
     * sound and HDR becomes ordinary colour, which is what Instagram plays.
     */
    suspend fun render(
        context: Context,
        slides: List<Slide>,
        timing: List<Long>,
        format: InstaFormat,
        fill: FrameFill,
        out: File,
        frameOf: (Photo) -> InstaFrame,
        progress: (Int) -> Unit = {},
    ): Boolean {
        if (slides.isEmpty()) return false
        val work = File(context.cacheDir, "reel-${System.nanoTime()}").apply { mkdirs() }
        try {
            val items =
                withContext(Dispatchers.IO) {
                    slides.mapIndexedNotNull { i, slide ->
                        runCatching {
                                when (slide) {
                                    is Slide.Shot -> photoItem(context, slide.photo, timing[i], format, fill, frameOf(slide.photo), File(work, "$i.jpg"))
                                    is Slide.Clip -> clipItem(context, slide, format, fill)
                                }
                            }
                            .onFailure { Log.w(TAG, "Left out slide $i: ${it.message}") }
                            .getOrNull()
                    }
                }
            if (items.isEmpty()) return false
            return encode(context, items, out, progress)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { work.deleteRecursively() }
        }
    }

    /** [count] still pictures one after another, each already drawn at its final size. One that cannot be drawn is left out. */
    internal suspend fun stills(context: Context, count: Int, draw: (Int) -> Bitmap?, ms: (Int) -> Long, out: File, progress: (Int) -> Unit = {}): Boolean {
        val work = File(context.cacheDir, "stills-${System.nanoTime()}").apply { mkdirs() }
        try {
            val items =
                withContext(Dispatchers.IO) {
                    (0 until count).mapNotNull { i ->
                        ensureActive()
                        val bitmap = draw(i) ?: return@mapNotNull null
                        val file = File(work, "$i.jpg")
                        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                        bitmap.recycle()
                        // Drawing is the longer half of the work.
                        progress(i * 60 / count)
                        EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(file)).setMimeType(MimeTypes.IMAGE_JPEG).setImageDurationMs(ms(i)).build())
                            .setDurationUs(ms(i) * 1000)
                            .setFrameRate(FPS)
                            .build()
                    }
                }
            return items.isNotEmpty() && encode(context, items, out) { progress(60 + it * 40 / 100) }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { work.deleteRecursively() }
        }
    }

    private fun photoItem(context: Context, photo: Photo, ms: Long, format: InstaFormat, fill: FrameFill, frame: InstaFrame, file: File): EditedMediaItem {
        val bitmap = InstaFrames.render(context, photo, format, frame, fill)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
        val effects = ArrayList<Effect>()
        if (!frame.fit) effects += drift(ms)
        effects += Presentation.createForWidthAndHeight(format.width, format.height, Presentation.LAYOUT_SCALE_TO_FIT)
        return EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(file)).setMimeType(MimeTypes.IMAGE_JPEG).setImageDurationMs(ms).build())
            .setDurationUs(ms * 1000)
            .setFrameRate(FPS)
            .setEffects(Effects(emptyList(), effects))
            .build()
    }

    /** A slow push in, so a still does not sit dead next to moving clips. */
    private fun drift(ms: Long): MatrixTransformation {
        var first = -1L
        return MatrixTransformation { timeUs ->
            if (first < 0 || timeUs < first) first = timeUs
            val s = 1f + 0.06f * ((timeUs - first) / (ms * 1000f)).coerceIn(0f, 1f)
            Matrix().apply { setScale(s, s) }
        }
    }

    private fun clipItem(context: Context, clip: Slide.Clip, format: InstaFormat, fill: FrameFill): EditedMediaItem {
        val media =
            MediaItem.Builder()
                .setUri(clip.video.uri.toUri())
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clip.fromMs).setEndPositionMs(clip.toMs).build())
                .build()
        // A frame of the video gives its upright shape, and the colour for its bars.
        val still = still(context, clip.video, (clip.fromMs + clip.toMs) / 2)
        val aspect = still?.let { it.width.toFloat() / it.height } ?: (clip.video.width.toFloat() / clip.video.height.coerceAtLeast(1))
        val whole = InstaFrames.auto(aspect, format).fit
        val effects = ArrayList<Effect>()
        effects += FrameDropEffect.createDefaultFrameDropEffect(FPS.toFloat())
        effects +=
            Presentation.createForWidthAndHeight(format.width, format.height, if (whole) Presentation.LAYOUT_SCALE_TO_FIT else Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        if (whole && fill != FrameFill.BLACK && still != null)
            effects += OverlayEffect(listOf(BitmapOverlay.createStaticBitmapOverlay(bars(still, aspect, format, fill))))
        still?.recycle()
        return EditedMediaItem.Builder(media).setEffects(Effects(emptyList(), effects)).build()
    }

    private fun still(context: Context, video: Video, atMs: Long): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, video.uri.toUri())
            retriever.getScaledFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 512, 512)?.let {
                if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false)
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** The frame's fill with a hole where the video shows. */
    internal fun bars(still: Bitmap, aspect: Float, format: InstaFormat, fill: FrameFill): Bitmap {
        val out = Bitmap.createBitmap(format.width, format.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        InstaFrames.drawFill(canvas, still, format, fill)
        val w = min(format.width.toFloat(), format.height * aspect)
        val h = w / aspect
        val l = (format.width - w) / 2
        val t = (format.height - h) / 2
        canvas.drawRect(RectF(l, t, l + w, t + h), Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
        return out
    }

    private suspend fun encode(context: Context, items: List<EditedMediaItem>, out: File, progress: (Int) -> Unit): Boolean =
        withContext(Dispatchers.Main) {
            coroutineScope {
                var transformer: Transformer? = null
                val watch = launch {
                    val holder = ProgressHolder()
                    while (isActive) {
                        if (transformer?.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress(holder.progress)
                        delay(250)
                    }
                }
                try {
                    suspendCancellableCoroutine { cont ->
                        val t =
                            Transformer.Builder(context)
                                .setVideoMimeType(MimeTypes.VIDEO_H264)
                                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                                .setEncoderFactory(
                                    DefaultEncoderFactory.Builder(context)
                                        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(BITRATE).build())
                                        .setEnableFallback(true)
                                        .build()
                                )
                                .addListener(
                                    object : Transformer.Listener {
                                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                            if (cont.isActive) cont.resume(true)
                                        }

                                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                            Log.w(TAG, "Could not make the video: ${exportException.errorCodeName}", exportException)
                                            if (cont.isActive) cont.resume(false)
                                        }
                                    }
                                )
                                .build()
                        transformer = t
                        // Photos and silent videos carry silence, so the sound track has no holes.
                        val sequence = EditedMediaItemSequence.Builder(items).experimentalSetForceAudioTrack(true).build()
                        val composition =
                            Composition.Builder(sequence)
                                .apply { if (Build.VERSION.SDK_INT >= 29) setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL) }
                                .build()
                        t.start(composition, out.path)
                        cont.invokeOnCancellation { android.os.Handler(android.os.Looper.getMainLooper()).post { t.cancel() } }
                    }
                } finally {
                    watch.cancel()
                }
            }
        }

    /** Adds [file] to the gallery in Movies/Selects/Instagram/<trip>; null when it could not be saved. */
    fun save(context: Context, file: File, trip: String, name: String): Uri? {
        val resolver = context.contentResolver
        val collection =
            if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val values =
            ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$name.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis())
                GallerySave.place(this, "Movies/Selects/Instagram/${ShareSets.folder(trip)}")
            }
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        return runCatching {
                resolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } } ?: error("no stream")
                GallerySave.finish(context, uri)
                uri
            }
            .getOrElse {
                resolver.delete(uri, null, null)
                null
            }
    }
}
