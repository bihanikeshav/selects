package app.selects.mobile.gallery

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Samsung's "SEF" trailer, appended after the image data by Samsung cameras (JPEG and HEIC).
 *
 * Layout, all integers little-endian, read from the end of the file:
 * ```
 * ... image ... | data blocks ... | "SEFH" ver:i32 count:i32 {pad:u16 type:u16 back:i32 len:i32}*count | dirLen:i32 "SEFT"
 * ```
 * `dirLen` is the size of the SEFH directory (12 + 12 * count). Each entry's data block starts
 * `back` bytes before "SEFH" and is `len` bytes long: pad:u16 type:u16 nameLen:i32 name value.
 *
 * Keys seen on a Galaxy S24 Ultra (ver 107): `Burst_Shot_Info` (value: the burst group id, ASCII
 * digits), `BurstShot_Best_Photo_Info` (present on the camera's best frame only), `Image_UTC_Data`
 * (ASCII epoch milliseconds), `MCC_Data` (mobile country code), `Camera_Capture_Mode_Info`,
 * `Camera_Scene_Info`, `Photo_HDR_Info`, `Color_Display_P3`, `Front_Cam_Selfie_Info`,
 * `Video_Snapshot_Info`.
 */
data class Sef(val entries: Map<String, ByteArray>) {
    fun text(key: String): String? = entries[key]?.toString(Charsets.ISO_8859_1)?.trim('\u0000', ' ')

    /** The camera's burst group: every frame of one burst carries the same id. */
    val burstId: String?
        get() = text(SamsungSef.BURST)?.takeIf { it.isNotEmpty() }

    /** The frame the camera chose as the burst's best. */
    val burstBest: Boolean
        get() = SamsungSef.BURST_BEST in entries

    /** Capture time in UTC epoch milliseconds, independent of the EXIF time zone. */
    val utcMillis: Long?
        get() = text("Image_UTC_Data")?.toLongOrNull()

    val selfie: Boolean
        get() = "Front_Cam_Selfie_Info" in entries

    val videoSnapshot: Boolean
        get() = "Video_Snapshot_Info" in entries
}

object SamsungSef {
    const val BURST = "Burst_Shot_Info"
    const val BURST_BEST = "BurstShot_Best_Photo_Info"

    /** First read; real S24 Ultra trailers need under 300 bytes. */
    internal const val FIRST_READ = 4096
    /** Never read more than this from the end (larger entries, e.g. embedded video, are skipped). */
    internal const val MAX_READ = 65536

    private val SEFH = byteArrayOf('S'.code.toByte(), 'E'.code.toByte(), 'F'.code.toByte(), 'H'.code.toByte())
    private val SEFT = byteArrayOf('S'.code.toByte(), 'E'.code.toByte(), 'F'.code.toByte(), 'T'.code.toByte())

    /** Only camera JPEG/HEIC files can carry a trailer worth reading. */
    fun candidate(name: String, relativePath: String, album: String = ""): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in setOf("jpg", "jpeg", "heic", "heif")) return false
        return if (relativePath.isNotEmpty()) relativePath.startsWith("DCIM/Camera", ignoreCase = true)
        else album.equals("Camera", ignoreCase = true)
    }

    private fun ByteArray.le32(at: Int): Int =
        ByteBuffer.wrap(this, at, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun ByteArray.le16(at: Int): Int =
        ByteBuffer.wrap(this, at, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff

    private fun ByteArray.matches(at: Int, magic: ByteArray): Boolean =
        at >= 0 && at + magic.size <= size && magic.indices.all { this[at + it] == magic[it] }

    /**
     * How many bytes from the end of the file hold the whole trailer, from the end of [tail]
     * (the last bytes of a file), or null when there is no trailer.
     */
    fun extent(tail: ByteArray): Int? {
        val dir = directory(tail) ?: return null
        var far = 8 + dir.second
        val count = tail.le32(dir.first + 8)
        for (i in 0 until count) {
            val e = dir.first + 12 + i * 12
            far = maxOf(far, 8 + dir.second + tail.le32(e + 4).coerceAtLeast(0))
        }
        return far
    }

    /** (start of "SEFH" in [tail], directory length), or null. */
    private fun directory(tail: ByteArray): Pair<Int, Int>? {
        if (tail.size < 8 + 12 || !tail.matches(tail.size - 4, SEFT)) return null
        val length = tail.le32(tail.size - 8)
        val start = tail.size - 8 - length
        if (length < 12 || start < 0 || !tail.matches(start, SEFH)) return null
        val count = tail.le32(start + 8)
        if (count < 0 || 12 + count * 12 > length) return null
        return start to length
    }

    /**
     * Parses the trailer at the end of [tail]. Entries whose data lies before the start of [tail]
     * or is malformed are skipped. Null when there is no trailer.
     */
    fun parse(tail: ByteArray): Sef? {
        val (start, _) = directory(tail) ?: return null
        val count = tail.le32(start + 8)
        val entries = LinkedHashMap<String, ByteArray>()
        for (i in 0 until count) {
            val e = start + 12 + i * 12
            val back = tail.le32(e + 4)
            val length = tail.le32(e + 8)
            val data = start - back
            if (back <= 0 || length < 8 || data < 0 || data + length > start) continue
            val nameLength = tail.le32(data + 4)
            if (nameLength <= 0 || 8 + nameLength > length) continue
            val name = String(tail, data + 8, nameLength, Charsets.ISO_8859_1)
            entries[name] = tail.copyOfRange(data + 8 + nameLength, data + length)
        }
        return Sef(entries)
    }

    /**
     * Reads only the end of the file: one positioned read of at most [FIRST_READ] bytes, and a
     * second of at most [MAX_READ] only when the trailer is longer. Null when there is no trailer
     * or the file cannot be read.
     */
    fun read(context: Context, uri: Uri): Sef? =
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.let { fd ->
                ParcelFileDescriptor.AutoCloseInputStream(fd).use { stream ->
                    val channel = stream.channel
                    val size = channel.size()
                    fun tail(n: Int): ByteArray {
                        val buffer = ByteBuffer.allocate(n)
                        var position = size - n
                        while (buffer.hasRemaining()) {
                            val got = channel.read(buffer, position)
                            if (got <= 0) break
                            position += got
                        }
                        return if (buffer.hasRemaining()) ByteArray(0) else buffer.array()
                    }
                    var bytes = tail(minOf(size, FIRST_READ.toLong()).toInt())
                    val need = extent(bytes) ?: return@use null
                    if (need > bytes.size && bytes.size < size && need <= MAX_READ)
                        bytes = tail(minOf(size, need.toLong()).toInt())
                    parse(bytes)
                }
            }
        } catch (_: Exception) {
            null
        }
}
