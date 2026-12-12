package app.selects.mobile

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri
import app.selects.mobile.faces.Face
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Instagram's two shapes: the feed's tallest (4:5) and a full-screen story (9:16). */
enum class InstaFormat(val label: String, val width: Int, val height: Int) {
    FEED("Feed 4:5", 1080, 1350),
    STORY("Story 9:16", 1080, 1920);

    val aspect: Float
        get() = width.toFloat() / height
}

/**
 * How one photo sits in the frame. Cropped: [cx], [cy] is the centre of the crop window, as a
 * fraction of the photo. Fitted: the whole photo, over a blurred copy of itself.
 */
data class InstaFrame(val fit: Boolean, val cx: Float = 0.5f, val cy: Float = 0.5f)

object InstaFrames {
    /** Below this share of the photo kept, cropping loses too much: fit it instead. */
    const val MIN_KEPT = 0.55f

    /** The share of the photo a crop keeps (width share for wide photos, height for tall ones). */
    fun kept(imageAspect: Float, target: Float): Float =
        if (imageAspect >= target) target / imageAspect else imageAspect / target

    /**
     * The starting frame: crop around the faces, heads in the upper part of a tall frame; with no
     * faces, the middle (a touch high, where subjects usually are). Fit when a crop keeps too little.
     */
    fun auto(imageAspect: Float, format: InstaFormat, faces: List<Face> = emptyList()): InstaFrame {
        if (imageAspect <= 0f) return InstaFrame(fit = false)
        if (kept(imageAspect, format.aspect) < MIN_KEPT) return InstaFrame(fit = true)
        val clear = faces.filter { it.w > 0.03f }
        if (clear.isEmpty()) return InstaFrame(fit = false, cx = 0.5f, cy = 0.45f)
        val left = clear.minOf { it.x }
        val right = clear.maxOf { it.x + it.w }
        val top = clear.minOf { it.y }
        val bottom = clear.maxOf { it.y + it.h }
        val cx = (left + right) / 2
        // Faces sit about 40% down the crop, leaving room for shoulders and the scene below.
        val faceMid = (top + bottom) / 2
        val windowH = if (imageAspect >= format.aspect) 1f else imageAspect / format.aspect
        val cy = faceMid + windowH * 0.1f
        return InstaFrame(fit = false, cx = cx, cy = cy)
    }

    /** The crop window as fractions of the photo (left, top, right, bottom), kept inside it. */
    fun window(imageAspect: Float, format: InstaFormat, frame: InstaFrame): RectF {
        if (frame.fit || imageAspect <= 0f) return RectF(0f, 0f, 1f, 1f)
        val target = format.aspect
        val w = if (imageAspect >= target) target / imageAspect else 1f
        val h = if (imageAspect >= target) 1f else imageAspect / target
        val l = (frame.cx - w / 2).coerceIn(0f, 1f - w)
        val t = (frame.cy - h / 2).coerceIn(0f, 1f - h)
        return RectF(l, t, l + w, t + h)
    }

    /** The frame moved by a drag of ([dx], [dy]) in fractions of the shown crop. */
    fun moved(imageAspect: Float, format: InstaFormat, frame: InstaFrame, dx: Float, dy: Float): InstaFrame {
        if (frame.fit) return frame
        val win = window(imageAspect, format, frame)
        val c = InstaFrame(false, win.centerX() - dx * win.width(), win.centerY() - dy * win.height())
        val clamped = window(imageAspect, format, c)
        return InstaFrame(false, clamped.centerX(), clamped.centerY())
    }

    /** One finished frame at Instagram's full size. */
    fun render(context: Context, photo: Photo, format: InstaFormat, frame: InstaFrame): Bitmap {
        val source =
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, photo.uri.toUri())) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                // Enough pixels that the crop still fills the frame, without decoding a 50 MP original.
                val need = 2 * max(format.width, format.height)
                val scale = (need.toDouble() / max(info.size.width, info.size.height)).coerceAtMost(1.0)
                decoder.setTargetSize(max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()))
            }
        val out = Bitmap.createBitmap(format.width, format.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val aspect = source.width.toFloat() / source.height
        if (!frame.fit) {
            val win = window(aspect, format, frame)
            val src =
                Rect(
                    (win.left * source.width).roundToInt(),
                    (win.top * source.height).roundToInt(),
                    (win.right * source.width).roundToInt(),
                    (win.bottom * source.height).roundToInt(),
                )
            canvas.drawBitmap(source, src, Rect(0, 0, format.width, format.height), paint)
        } else {
            drawBlurredFill(canvas, source, format, paint)
            val scale = min(format.width.toFloat() / source.width, format.height.toFloat() / source.height)
            val w = source.width * scale
            val h = source.height * scale
            val l = (format.width - w) / 2
            val t = (format.height - h) / 2
            canvas.drawBitmap(source, null, RectF(l, t, l + w, t + h), paint)
        }
        source.recycle()
        return out
    }

    /** The photo stretched to fill the frame, blurred by shrinking it hard, and dimmed. */
    private fun drawBlurredFill(canvas: Canvas, source: Bitmap, format: InstaFormat, paint: Paint) {
        val aspect = source.width.toFloat() / source.height
        val win = window(aspect, format, InstaFrame(false))
        val crop =
            Bitmap.createBitmap(
                source,
                (win.left * source.width).toInt(),
                (win.top * source.height).toInt(),
                max(1, (win.width() * source.width).toInt()),
                max(1, (win.height() * source.height).toInt()),
            )
        var small = Bitmap.createScaledBitmap(crop, 27, max(1, (27 / format.aspect).roundToInt()), true)
        // Two passes up and down smooth the blocks into a soft blur.
        small = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(small, 54, max(1, (54 / format.aspect).roundToInt()), true), 18, max(1, (18 / format.aspect).roundToInt()), true)
        val dim = Paint(paint).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.7f, 0.7f, 0.7f, 1f) }) }
        canvas.drawBitmap(small, null, Rect(0, 0, format.width, format.height), dim)
        if (crop !== source) crop.recycle()
        small.recycle()
    }

    /** Saves frames in order to Pictures/Selects/Instagram/<name>; returns their new uris. */
    fun save(context: Context, name: String, frames: List<Bitmap>): List<Uri> {
        val folder = name.replace(Regex("[^\\p{L}\\p{N} &'_-]"), "").trim().ifEmpty { "Trip" }.take(60)
        val stamp = System.currentTimeMillis()
        return frames.mapIndexedNotNull { i, bitmap ->
            val values =
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "%s %02d.jpg".format(folder, i + 1))
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.DATE_TAKEN, stamp + i)
                    if (Build.VERSION.SDK_INT >= 29) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Selects/Instagram/$folder")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@mapIndexedNotNull null
            runCatching {
                    resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                    if (Build.VERSION.SDK_INT >= 29) resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                    uri
                }
                .getOrElse {
                    resolver.delete(uri, null, null)
                    null
                }
        }
    }

    /** A caption to start from: where and when, then the places in order. */
    fun caption(title: String, dates: String, places: List<String>): String {
        val head = listOf(title, dates).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        val stops = places.filter { it.isNotBlank() && !title.contains(it, ignoreCase = true) }.distinct()
        return if (stops.isEmpty()) head else head + "\n" + stops.joinToString(" → ")
    }
}
