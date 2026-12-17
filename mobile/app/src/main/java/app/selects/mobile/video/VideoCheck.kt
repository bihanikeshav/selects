package app.selects.mobile.video

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.core.net.toUri
import java.io.File
import kotlin.math.abs

/**
 * Checks a smaller copy against its original before the original is offered for the trash: same
 * HDR, 10-bit, frame rate, length and sound. A copy that fails is thrown away and the original kept.
 */
object VideoCheck {
    /** What the file says about its video and sound. */
    data class Info(val width: Int, val height: Int, val fps: Float, val transfer: Int, val tenBit: Boolean, val hasAudio: Boolean, val durationUs: Long) {
        /** PQ (HDR10, HDR10+) or HLG. */
        val hdr: Boolean
            get() = transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG
    }

    data class Result(val ok: Boolean, val why: String)

    fun info(context: Context, uri: String): Info? = read { it.setDataSource(context, uri.toUri(), null) }

    fun info(file: File): Info? = read { it.setDataSource(file.path) }

    private fun read(open: (MediaExtractor) -> Unit): Info? =
        runCatching {
                val extractor = MediaExtractor()
                try {
                    open(extractor)
                    val formats = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                    val video = formats.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return null
                    fun int(f: MediaFormat, key: String, default: Int) = if (f.containsKey(key)) runCatching { f.getInteger(key) }.getOrDefault(default) else default
                    val fps =
                        if (!video.containsKey(MediaFormat.KEY_FRAME_RATE)) 30f
                        else runCatching { video.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrElse { video.getFloat(MediaFormat.KEY_FRAME_RATE) }
                    val profile = int(video, MediaFormat.KEY_PROFILE, 0)
                    val mime = video.getString(MediaFormat.KEY_MIME)
                    val tenBit =
                        (mime == MediaFormat.MIMETYPE_VIDEO_HEVC && profile in TEN_BIT_HEVC) ||
                            int(video, MediaFormat.KEY_COLOR_TRANSFER, 0).let { it == MediaFormat.COLOR_TRANSFER_ST2084 || it == MediaFormat.COLOR_TRANSFER_HLG }
                    Info(
                        width = int(video, MediaFormat.KEY_WIDTH, 0),
                        height = int(video, MediaFormat.KEY_HEIGHT, 0),
                        fps = fps,
                        transfer = int(video, MediaFormat.KEY_COLOR_TRANSFER, 0),
                        tenBit = tenBit,
                        hasAudio = formats.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true },
                        durationUs = if (video.containsKey(MediaFormat.KEY_DURATION)) video.getLong(MediaFormat.KEY_DURATION) else 0,
                    )
                } finally {
                    extractor.release()
                }
            }
            .getOrNull()

    // HEVC Main10, Main10 HDR10, Main10 HDR10+ (MediaCodecInfo.CodecProfileLevel).
    private val TEN_BIT_HEVC = setOf(2, 0x1000, 0x2000)

    /**
     * Whether [out] kept everything but the size: HDR, 10-bit, frame rate, length and sound.
     * (The picture itself was measured on computer against the originals, not here: an on-phone
     * frame comparison could not tell 8 Mbps from 40 and could not read HDR frames at all.)
     */
    fun check(source: Info, out: File, to: ShrinkTo): Result {
        val copy = info(out) ?: return Result(false, "unreadable copy")
        if (source.hdr && copy.transfer != source.transfer) return Result(false, "HDR lost (${source.transfer} -> ${copy.transfer})")
        if (source.tenBit && !copy.tenBit) return Result(false, "10-bit lost")
        if (source.hasAudio && !copy.hasAudio) return Result(false, "sound lost")
        val expectedFps = if (to.fps30 && source.fps > 40f) 30f else source.fps
        if (abs(copy.fps - expectedFps) > 2f) return Result(false, "frame rate ${copy.fps} not $expectedFps")
        if (source.durationUs > 0 && abs(copy.durationUs - source.durationUs) > maxOf(500_000L, source.durationUs / 100)) return Result(false, "length changed")
        return Result(true, "ok")
    }
}
