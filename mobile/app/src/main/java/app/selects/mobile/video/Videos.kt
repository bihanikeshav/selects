package app.selects.mobile.video

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import kotlin.math.max
import kotlin.math.min
import app.selects.mobile.gallery.GallerySave

/** One video on the phone, from MediaStore. */
data class Video(
    val id: Long,
    val uri: String,
    val name: String,
    val bytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val taken: Long,
    val album: String,
    val relativePath: String,
    /** When the file last changed, in seconds, as Android has it. */
    val modified: Long = 0,
    /** Frames a second, once [FrameRates] has read it; most videos have 30. */
    val fps: Float = 30f,
) {
    /** The shorter side: 2160 for 4K, 1080 for Full HD, 720 for HD, whichever way it was held. */
    val shortSide: Int
        get() = min(width, height)

    /** Bits per second of the whole file, video and sound. */
    val bitrate: Long
        get() = if (durationMs <= 0) 0 else bytes * 8_000 / durationMs
}

/**
 * What a smaller copy becomes: its short side, the least video bitrate it gets (HEVC, at 30 fps;
 * see [Videos.bitrate] for the real rate), and whether to cap at 30 fps.
 */
data class ShrinkTo(val shortSide: Int, val bitrate: Int, val fps30: Boolean = false) {
    val label: String
        get() = "${shortSide}p"

    /** The least bitrate for a video of [fps]: 60 fps footage carries twice the frames. */
    fun bitrateFor(fps: Float): Int = if (fps30 || fps <= 40f) bitrate else bitrate * 2

    companion object {
        val P1080 = ShrinkTo(1080, 8_000_000)
        val P720 = ShrinkTo(720, 4_000_000)
        val P480 = ShrinkTo(480, 2_000_000)
        val ALL = listOf(P1080, P720, P480)
    }
}

object Videos {
    private const val AUDIO_BITRATE = 128_000

    /** Worth offering: at least this much smaller afterwards, both in share and in bytes. */
    private const val MIN_SHARE = 0.3
    private const val MIN_BYTES = 10L * 1024 * 1024

    /**
     * The video bitrate for a copy: the original's, scaled by the pixels kept to the power 0.75 —
     * about a third of the original for 4K to 1080p, a fifth for 4K to 720p. Measured on this
     * phone's 4K clips against straight proportion (a quarter for 1080p): the same at 30 fps (VMAF
     * 97.7 vs 97.1), and 1.5 to 2 points better on 60 fps clips, whose originals are leaner per frame.
     * Capping 60 fps at 30 halves the frames, and the bits the same way. Never below the [ShrinkTo] floor.
     */
    fun bitrate(video: Video, to: ShrinkTo, fps: Float = video.fps): Int {
        val (w, h) = targetSize(video.width, video.height, to.shortSide)
        val pixels = w.toDouble() * h / max(1L, video.width.toLong() * video.height)
        val frames = if (to.fps30 && fps > 40f) 30.0 / fps else 1.0
        val source = (video.bitrate - AUDIO_BITRATE).coerceAtLeast(0)
        return max(source * Math.pow(pixels * frames, 0.75), to.bitrateFor(fps).toDouble()).toInt()
    }

    /** About how big the copy will be (the sound is copied as it is). */
    fun estimate(video: Video, to: ShrinkTo = ShrinkTo.P720): Long = video.durationMs * (bitrate(video, to) + AUDIO_BITRATE) / 8_000

    /** About how much shrinking frees, or 0 when it would not be worth it. */
    fun saving(video: Video, to: ShrinkTo = ShrinkTo.P720): Long {
        // Fewer frames alone can be worth it, at the same size.
        val fewer = to.fps30 && video.fps > 40f && video.shortSide == to.shortSide
        if ((video.shortSide <= to.shortSide && !fewer) || video.durationMs < 1_000) return 0
        // A file already near the target bitrate (an earlier copy, a screen recording) stays as is.
        val saved = video.bytes - estimate(video, to)
        return if (saved >= MIN_BYTES && saved >= video.bytes * MIN_SHARE) saved else 0
    }

    private val ours = Regex(""" (1080|720|480)p\.mp4$""")

    /** Videos worth shrinking to [to], biggest saving first. Copies Selects made itself are never offered. */
    fun shrinkable(videos: List<Video>, to: ShrinkTo = ShrinkTo.P720): List<Video> =
        videos.filter { saving(it, to) > 0 && !ours.containsMatchIn(it.name) }.sortedByDescending { saving(it, to) }

    /** Name of the smaller copy: "VID_2024.mp4" becomes "VID_2024 720p.mp4". */
    fun copyName(name: String, to: ShrinkTo = ShrinkTo.P720): String = name.substringBeforeLast('.') + " " + to.label + ".mp4"

    /**
     * About how long the phone's hardware encoder takes, in seconds. Measured on a Snapdragon 8 Gen 3:
     * 4K30 about a third of real time, 4K60 a half, 4K60 HDR two thirds; rounded up.
     */
    fun seconds(video: Video): Long {
        val factor = when { video.shortSide >= 2000 -> 0.7; video.shortSide >= 1000 -> 0.5; else -> 0.3 }
        return (video.durationMs / 1000.0 * factor).toLong() + 2
    }

    /** Every video MediaStore knows, newest first; none when it cannot be read. Needs the video permission (or picked access). */
    fun list(context: Context): List<Video> = runCatching { all(context) }.getOrDefault(emptyList())

    /** The same, but throws rather than leave any out: for deciding what may be moved or removed. */
    fun all(context: Context): List<Video> {
        val out = ArrayList<Video>()
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection =
            arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.DATE_TAKEN,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.RELATIVE_PATH else MediaStore.Video.Media.DATA,
            )
        context.contentResolver.query(collection, projection, null, null, "${MediaStore.Video.Media.DATE_TAKEN} DESC")?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val taken = c.getLong(6).takeIf { it > 0 } ?: (c.getLong(7) * 1000)
                out +=
                    Video(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id).toString(),
                        name = c.getString(1).orEmpty(),
                        bytes = c.getLong(2),
                        durationMs = c.getLong(3),
                        width = c.getInt(4),
                        height = c.getInt(5),
                        taken = taken,
                        album = c.getString(8).orEmpty(),
                        relativePath = if (Build.VERSION.SDK_INT >= 29) c.getString(9).orEmpty() else GallerySave.folderOf(c.getString(9)),
                        modified = c.getLong(7),
                    )
            }
        } ?: throw java.io.IOException("Gallery provider unavailable")
        return out
    }

    /** The size after shrinking, keeping the shape (even numbers, as encoders need). */
    fun targetSize(width: Int, height: Int, shortSide: Int = 720): Pair<Int, Int> {
        val short = min(width, height)
        if (short <= shortSide) return width to height
        val scale = shortSide.toDouble() / short
        fun even(v: Double) = max(2, (v / 2).toInt() * 2)
        return even(width * scale) to even(height * scale)
    }
}
