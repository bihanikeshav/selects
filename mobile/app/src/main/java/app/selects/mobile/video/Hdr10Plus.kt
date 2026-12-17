package app.selects.mobile.video

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.container.Mp4OrientationData
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Carries HDR10+ (the per-scene brightness data Samsung records with HDR video) from an original
 * into its smaller copy. The phone's encoder drops it, so the copy is rewritten once more with each
 * frame's data put back: frame k of the copy gets frame k of the original, in display order. The
 * data describes brightness, not pixels, so it holds at any size; checked against the originals
 * with hdr10plus_tool, all 655 frames of a test clip came back identical.
 */
object Hdr10Plus {
    private const val TAG = "SelectsVideo"
    private const val SEI_PREFIX = 39

    /** Each frame of [uri] in display order: its time and HDR10+ SEI. Null when it has no HDR10+. */
    fun read(context: Context, uri: String): List<Pair<Long, ByteArray?>>? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri.toUri(), null)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_HEVC } ?: return null
            extractor.selectTrack(track)
            val frames = ArrayList<Pair<Long, ByteArray?>>()
            val buffer = ByteBuffer.allocate(maxOf(1 shl 20, extractor.getTrackFormat(track).let { if (it.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) it.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0 }))
            var any = false
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val au = ByteArray(size).also { buffer.get(it, 0, size) }
                val sei = nals(au).firstOrNull { isHdr10Plus(it) }
                if (sei != null) any = true
                frames += extractor.sampleTime to sei
                extractor.advance()
                // HDR10+ is on every frame when it is there at all; a clip without it on the first frames has none.
                if (!any && frames.size >= 8) return null
            }
            return if (any) frames.sortedBy { it.first } else null
        } catch (e: Exception) {
            Log.w(TAG, "HDR10+ read failed: ${e.message}")
            return null
        } finally {
            extractor.release()
        }
    }

    /**
     * Rewrites [file] with [seis] put into its frames (by display order) and [metadata] kept.
     * Leaves [file] untouched and returns false if anything does not line up.
     */
    fun carry(file: File, source: List<Pair<Long, ByteArray?>>, metadata: Collection<Metadata.Entry>): Boolean {
        val out = File(file.path + ".hdr10plus.mp4")
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val video = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return false
            // Display order of the copy's frames.
            extractor.selectTrack(video)
            val times = ArrayList<Long>()
            while (extractor.sampleTime >= 0) {
                times += extractor.sampleTime
                extractor.advance()
            }
            val shift = shift(times.sorted(), source.map { it.first })
            if (shift == null) {
                Log.w(TAG, "HDR10+ not carried: ${times.size} frames in the copy, ${source.size} in the original")
                return false
            }
            val seis = source.drop(shift).map { it.second }
            val rank = times.sorted().withIndex().associate { (i, t) -> t to i }
            extractor.unselectTrack(video)
            for (t in 0 until extractor.trackCount) extractor.selectTrack(t)
            extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var rotation = 0
            FileOutputStream(out).use { stream ->
                val muxer = Mp4Muxer.Builder(stream).build()
                val ids = IntArray(extractor.trackCount)
                for (t in 0 until extractor.trackCount) {
                    val mf = extractor.getTrackFormat(t)
                    if (t == video && mf.containsKey(MediaFormat.KEY_ROTATION)) rotation = mf.getInteger(MediaFormat.KEY_ROTATION)
                    ids[t] = muxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(mf))
                }
                metadata.forEach { muxer.addMetadataEntry(it) }
                if (metadata.none { it is Mp4OrientationData }) muxer.addMetadataEntry(Mp4OrientationData(rotation))
                val buffer = ByteBuffer.allocate(8 shl 20)
                while (true) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val track = extractor.sampleTrackIndex
                    val time = extractor.sampleTime
                    val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) C.BUFFER_FLAG_KEY_FRAME else 0
                    var data = ByteArray(size).also { buffer.get(it, 0, size) }
                    if (track == video) seis[rank[time] ?: error("unknown frame time $time")]?.let { data = insert(data, it) }
                    muxer.writeSampleData(ids[track], ByteBuffer.wrap(data), BufferInfo(time, data.size, flags))
                    extractor.advance()
                }
                muxer.close()
            }
            if (!out.renameTo(file)) {
                file.delete()
                if (!out.renameTo(file)) return false
            }
            return true
        } catch (e: Exception) {
            Log.w(TAG, "HDR10+ not carried: ${e.message}")
            return false
        } finally {
            extractor.release()
            out.delete()
        }
    }

    /**
     * Which original frame the copy's first frame is, when the encoder dropped a few at either end:
     * the shift that keeps the gap between copy and original times steadiest. Null when the frame
     * counts are too far apart to be the same frames (a 30 fps cap, a cut).
     */
    fun shift(copy: List<Long>, source: List<Long>): Int? {
        val extra = source.size - copy.size
        if (extra < 0 || extra > maxOf(10, source.size / 50) || copy.size < 3) return null
        // Phones record at a slightly uneven rate, and the copy keeps that rhythm: the right shift
        // leaves the gap between the two steady. The first frame and the odd end frame move on their
        // own, so the spread ignores the outer tenth. Even footage gives no clue; frames dropped by
        // the encoder were at the end in every clip measured, so the earliest shift wins ties.
        return (0..extra).minByOrNull { s ->
            val gaps = (1 until copy.size).map { copy[it] - source[it + s] }.sorted()
            gaps[gaps.size * 9 / 10] - gaps[gaps.size / 10]
        }
    }

    /** The NAL units of an access unit, without start codes or length prefixes. */
    fun nals(au: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        if (au.size >= 4 && !(au[0].toInt() == 0 && au[1].toInt() == 0 && (au[2].toInt() == 1 || (au[2].toInt() == 0 && au[3].toInt() == 1)))) {
            // Four-byte lengths, as stored in MP4.
            var i = 0
            while (i + 4 <= au.size) {
                val n = (au[i].toInt() and 0xff shl 24) or (au[i + 1].toInt() and 0xff shl 16) or (au[i + 2].toInt() and 0xff shl 8) or (au[i + 3].toInt() and 0xff)
                if (n <= 0 || i + 4 + n > au.size) break
                out += au.copyOfRange(i + 4, i + 4 + n)
                i += 4 + n
            }
            return out
        }
        val starts = ArrayList<Pair<Int, Int>>() // (start code position, payload start)
        var i = 0
        while (i + 2 < au.size) {
            if (au[i].toInt() == 0 && au[i + 1].toInt() == 0 && au[i + 2].toInt() == 1) {
                val at = if (i > 0 && au[i - 1].toInt() == 0) i - 1 else i
                starts += at to i + 3
                i += 3
            } else i++
        }
        starts.forEachIndexed { k, (_, from) ->
            val to = if (k + 1 < starts.size) starts[k + 1].first else au.size
            if (to > from) out += au.copyOfRange(from, to)
        }
        return out
    }

    /** Whether [nal] is a prefix SEI carrying HDR10+ (ITU-T T.35, Samsung's 0xB5 0x003C 0x0001 0x04). */
    fun isHdr10Plus(nal: ByteArray): Boolean {
        if (nal.size < 10 || (nal[0].toInt() shr 1 and 0x3f) != SEI_PREFIX) return false
        val rbsp = unescape(nal, 2)
        var i = 0
        var type = 0
        while (i < rbsp.size && rbsp[i].toInt() and 0xff == 0xff) {
            type += 255
            i++
        }
        if (i >= rbsp.size) return false
        type += rbsp[i++].toInt() and 0xff
        while (i < rbsp.size && rbsp[i].toInt() and 0xff == 0xff) i++
        i++
        if (type != 4 || i + 6 > rbsp.size) return false
        val p = IntArray(6) { rbsp[i + it].toInt() and 0xff }
        return p[0] == 0xB5 && p[1] == 0x00 && p[2] == 0x3C && p[3] == 0x00 && p[4] == 0x01 && p[5] == 0x04
    }

    private fun unescape(nal: ByteArray, from: Int): ByteArray {
        val out = ByteArrayOutputStream(nal.size)
        var zeros = 0
        for (k in from until nal.size) {
            val b = nal[k].toInt() and 0xff
            if (zeros >= 2 && b == 3) {
                zeros = 0
                continue
            }
            out.write(b)
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    /** [au] with [sei] placed before its first picture slice, in the access unit's own framing. */
    fun insert(au: ByteArray, sei: ByteArray): ByteArray {
        val units = nals(au)
        val annexB = !(au.size >= 4 && !(au[0].toInt() == 0 && au[1].toInt() == 0 && (au[2].toInt() == 1 || (au[2].toInt() == 0 && au[3].toInt() == 1))))
        val at = units.indexOfFirst { (it[0].toInt() shr 1 and 0x3f) < 32 }.let { if (it < 0) units.size else it }
        val ordered = units.take(at) + listOf(sei) + units.drop(at)
        val out = ByteArrayOutputStream(au.size + sei.size + 8)
        for (n in ordered) {
            if (annexB) out.write(byteArrayOf(0, 0, 0, 1)) else out.write(byteArrayOf((n.size ushr 24).toByte(), (n.size ushr 16).toByte(), (n.size ushr 8).toByte(), n.size.toByte()))
            out.write(n)
        }
        return out.toByteArray()
    }
}
