package app.selects.mobile.video

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Where a video was taken, carried from an original to its smaller copy: the encoder leaves it out,
 * and without it the copy drops off the gallery's map and out of its trip.
 */
object VideoPlace {
    private const val TAG = "SelectsVideo"
    private const val XYZ = 0xA978797A.toInt() // ©xyz

    /** "+30.3285+035.4444/", or null when the video has no place or the app may not see it. */
    fun read(context: Context, uri: String): String? {
        val retriever = MediaMetadataRetriever()
        return try {
            // Android blanks the place unless the file is asked for as it is.
            val whole = uri.toUri().let { if (Build.VERSION.SDK_INT >= 29 && it.authority == MediaStore.AUTHORITY) MediaStore.setRequireOriginal(it) else it }
            context.contentResolver.openFileDescriptor(whole, "r")?.use { retriever.setDataSource(it.fileDescriptor) } ?: return null
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /** Gives copies made before places were carried the place of their original, while it is still here. */
    fun repair(context: Context) {
        for (done in Replacements.all(context)) {
            if (!done.isVideo) continue
            val place = read(context, done.originalUri) ?: continue
            if (read(context, done.copy) != null) continue
            runCatching {
                    context.contentResolver.openFileDescriptor(done.copy.toUri(), "rw")?.use { file ->
                        FileInputStream(file.fileDescriptor).channel.use { r -> FileOutputStream(file.fileDescriptor).channel.use { w -> put(r, w, place) } }
                    }
                }
                .onFailure { Log.w(TAG, "Place not carried: ${it.message}") }
        }
    }

    private class Box(val at: Long, val size: Long, val type: Int, val header: Int) {
        val end = at + size
    }

    /**
     * Writes [place] into the header of an MP4 without moving anything else: at the end of the file,
     * or into the spare room writers leave after a header at the front. False, and nothing changed,
     * when there is no room. [read] and [write] are the same file.
     */
    fun put(read: FileChannel, write: FileChannel, place: String): Boolean {
        fun int(at: Long): Int {
            val b = ByteBuffer.allocate(4)
            while (b.hasRemaining()) if (read.read(b, at + b.position()) < 0) error("The file ends early")
            return b.getInt(0)
        }
        fun boxes(from: Long, to: Long): List<Box> {
            val found = ArrayList<Box>()
            var at = from
            while (at + 8 <= to) {
                val small = int(at).toLong() and 0xFFFFFFFFL
                val (size, header) =
                    when (small) {
                        0L -> to - at to 8
                        1L -> ((int(at + 8).toLong() shl 32) or (int(at + 12).toLong() and 0xFFFFFFFFL)) to 16
                        else -> small to 8
                    }
                if (size < header || at + size > to) error("Not an MP4")
                found += Box(at, size, int(at + 4), header)
                at += size
            }
            return found
        }
        fun type(name: String) = ByteBuffer.wrap(name.toByteArray(Charsets.US_ASCII)).getInt()

        val top = boxes(0, read.size())
        val moov = top.firstOrNull { it.type == type("moov") && it.header == 8 } ?: return false
        val inside = boxes(moov.at + 8, moov.end)
        val udta = inside.firstOrNull { it.type == type("udta") }
        if (udta != null) {
            if (boxes(udta.at + udta.header, udta.end).any { it.type == XYZ }) return true
            if (udta.end != moov.end || udta.header != 8) return false
        }
        val text = place.toByteArray(Charsets.US_ASCII)
        val xyz = ByteBuffer.allocate(12 + text.size).putInt(12 + text.size).putInt(XYZ).putShort(text.size.toShort()).putShort(0x15C7).put(text).array()
        val add = if (udta != null) xyz else ByteBuffer.allocate(8 + xyz.size).putInt(8 + xyz.size).putInt(type("udta")).put(xyz).array()
        val next = top.firstOrNull { it.at == moov.end }
        val spare = next?.takeIf { it.type == type("free") && it.header == 8 }
        if (next != null && (spare == null || spare.size < add.size + 8)) return false

        fun write(at: Long, bytes: ByteArray) {
            val b = ByteBuffer.wrap(bytes)
            while (b.hasRemaining()) write.write(b, at + b.position())
        }
        fun size(at: Long, value: Long) = write(at, ByteBuffer.allocate(4).putInt(value.toInt()).array())
        if (spare != null) write(moov.end + add.size, ByteBuffer.allocate(8).putInt((spare.size - add.size).toInt()).putInt(type("free")).array())
        write(moov.end, add)
        // The outer one first: cut off in between, the header is still whole.
        size(moov.at, moov.size + add.size)
        if (udta != null) size(udta.at, udta.size + add.size)
        write.force(true)
        return true
    }
}
