package app.selects.mobile.story

import app.selects.mobile.util.localDate
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.core.net.toUri
import app.selects.mobile.faces.Face
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.math.max
import app.selects.mobile.db.Photo

/**
 * One face, held still in the same spot, while the photos it is in flip by from the oldest to the
 * newest. Photos are only read; the video is a new file in Movies/Selects.
 */
object Flipbook {
    class Page(val photo: Photo, val face: Face, val year: String)

    const val MOST = 48
    const val FEWEST = 8
    /** More than this takes long to make and to watch. */
    const val LIMIT = 200
    /** Photos a second to choose from. Each is a whole number of frames, so the pages turn evenly. */
    val SPEEDS = listOf(1, 2, 3, 5, 6, 10, 15)
    const val SPEED = 5
    /** The last page stays for a moment. */
    const val LAST_MS = 1_400L

    /** Where the face sits in the frame, and how tall it is, as shares of the frame. */
    private const val FACE_X = 0.5f
    private const val FACE_Y = 0.4f
    private const val FACE_H = 0.26f
    private const val MIN_PX = 56
    private const val MAX_YAW = 0.4f

    /** Every photo that can be a page, by day, the best of a day first. */
    class Book(private val days: List<List<Pair<Photo, Face>>>, private val zone: ZoneId) {
        /** The most pages that can be asked for. */
        val most = minOf(days.sumOf { it.size }, LIMIT)

        fun without(photoIds: Set<Long>) = if (photoIds.isEmpty()) this else Book(days.map { d -> d.filter { it.first.id !in photoIds } }.filter { it.isNotEmpty() }, zone)

        /** How many it has when nobody says: one a day, or more when there are only a few days. */
        val usual: Int
            get() {
                var each = 1
                while (days.sumOf { minOf(it.size, each) } < FEWEST * 2 && each < 6) each++
                return minOf(days.sumOf { minOf(it.size, each) }, MOST)
            }

        /** [count] pages, oldest first, as few as possible from one day and spread evenly over the days there are. */
        fun pages(count: Int = usual): List<Page> {
            val want = count.coerceIn(0, most)
            if (want == 0) return emptyList()
            var each = 1
            while (days.sumOf { minOf(it.size, each) } < want) each++
            val all = days.flatMap { it.take(each) }.sortedWith(compareBy({ it.first.taken }, { it.first.id }))
            val chosen = if (all.size <= want) all else if (want == 1) all.take(1) else List(want) { i -> all[(i.toLong() * (all.size - 1) / (want - 1)).toInt()] }
            return chosen.map { (p, f) -> Page(p, f, Instant.ofEpochMilli(p.taken).atZone(zone).year.toString()) }
        }
    }

    fun book(photos: List<Photo>, faces: Map<Long, List<Face>>, personId: Long, zone: ZoneId = ZoneId.systemDefault()) =
        Book(
            photos
                .filter { it.taken > 0 }
                .mapNotNull { p ->
                    val f = faces[p.id].orEmpty().filter { it.personId == personId && it.px >= MIN_PX && it.yaw <= MAX_YAW && it.h > 0 }.maxByOrNull { it.px } ?: return@mapNotNull null
                    p to f
                }
                .groupBy { (p, _) -> localDate(p.taken, zone) }
                .toSortedMap()
                .values
                .map { day -> day.sortedByDescending { (_, f) -> f.px * f.score * (1 - (f.eyesClosed ?: 0.2f) / 2) } },
            zone,
        )

    /** Where a photo [w] by [h] goes in a frame [fw] by [fh], for its [face] to land on the spot. */
    fun place(face: Face, w: Int, h: Int, fw: Float, fh: Float): RectF {
        val scale = FACE_H * fh / (face.h * h)
        val left = FACE_X * fw - (face.x + face.w / 2) * w * scale
        val top = FACE_Y * fh - (face.y + face.h / 2) * h * scale
        return RectF(left, top, left + w * scale, top + h * scale)
    }

    /** One page, [width] wide in a Reel's shape; null when the photo cannot be read. */
    fun render(context: Context, page: Page, width: Int): Bitmap? =
        runCatching {
                val format = InstaFormat.REEL
                val shrink = width.toFloat() / format.width
                val source =
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, page.photo.uri.toUri())) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val scale = (2_600.0 * shrink / max(info.size.width, info.size.height)).coerceAtMost(1.0)
                        decoder.setTargetSize(max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()))
                    }
                val out = Bitmap.createBitmap(width, (format.height * shrink).toInt(), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                canvas.scale(shrink, shrink)
                InstaFrames.drawFill(canvas, source, format, FrameFill.BLUR)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
                canvas.drawBitmap(source, null, place(page.face, source.width, source.height, format.width.toFloat(), format.height.toFloat()), paint)
                source.recycle()
                val text =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.WHITE
                        textSize = 96f
                        textAlign = Paint.Align.CENTER
                        typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setShadowLayer(14f, 0f, 3f, 0x99000000.toInt())
                    }
                canvas.drawText(page.year, format.width / 2f, format.height * 0.82f, text)
                out
            }
            .getOrNull()

    fun pageMs(speed: Int) = 1000L / speed

    fun lengthMs(pages: Int, speed: Int) = (pages - 1) * pageMs(speed) + LAST_MS

    /** Makes the video and puts it in the gallery; null when it could not be made. */
    suspend fun make(context: Context, pages: List<Page>, speed: Int, name: String, progress: (Int) -> Unit): Uri? {
        val file = File(context.cacheDir, "flip-${System.nanoTime()}.mp4")
        return try {
            val done = Reels.stills(context, pages.size, { render(context, pages[it], InstaFormat.REEL.width) }, { if (it == pages.lastIndex) LAST_MS else pageMs(speed) }, file, progress)
            if (done) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Reels.save(context, file, "Flipbooks", ShareSets.folder(name)) } else null
        } finally {
            file.delete()
        }
    }
}
