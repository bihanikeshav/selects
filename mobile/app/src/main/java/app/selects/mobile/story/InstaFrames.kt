package app.selects.mobile.story

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.GallerySave

/** What is being made: a swipeable post (4:5, the feed's tallest), story frames, or one Reel video. */
enum class InstaFormat(val label: String, val width: Int, val height: Int) {
    FEED("Post", 1080, 1350),
    STORY("Story", 1080, 1920),
    REEL("Reel", 1080, 1920);

    val aspect: Float
        get() = width.toFloat() / height
}

/** What goes around a photo that is shown whole. */
enum class FrameFill(val label: String) {
    BLACK("Black"),
    COLOUR("Photo colour"),
    BLUR("Blur"),
}

/**
 * How one photo sits in the frame. Cropped: [cx], [cy] is the centre of the crop window, as a
 * fraction of the photo. Fitted: the whole photo, with a
 * [FrameFill] around it.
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
    fun render(context: Context, photo: Photo, format: InstaFormat, frame: InstaFrame, fill: FrameFill = FrameFill.BLACK): Bitmap {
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
            drawFill(canvas, source, format, fill)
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

    /** Paints the whole frame with [fill], taken from [source]. */
    fun drawFill(canvas: Canvas, source: Bitmap, format: InstaFormat, fill: FrameFill) {
        when (fill) {
            FrameFill.BLACK -> canvas.drawColor(Color.BLACK)
            FrameFill.COLOUR -> canvas.drawColor(averageColour(source))
            FrameFill.BLUR -> {
                val small = blurred(source, format)
                canvas.drawBitmap(small, null, Rect(0, 0, format.width, format.height), Paint(Paint.FILTER_BITMAP_FLAG))
                small.recycle()
            }
        }
    }

    /** The photo's average colour. */
    fun averageColour(source: Bitmap): Int {
        val small = Bitmap.createScaledBitmap(shrunk(source), 16, 16, true)
        val px = IntArray(256)
        small.getPixels(px, 0, 16, 0, 0, 16, 16)
        return Color.rgb(px.sumOf { Color.red(it) } / 256, px.sumOf { Color.green(it) } / 256, px.sumOf { Color.blue(it) } / 256)
    }

    /** Halved until small, so the last step down still counts every pixel. Always readable. */
    private fun shrunk(source: Bitmap): Bitmap {
        var b = if (source.config == Bitmap.Config.ARGB_8888) source else source.copy(Bitmap.Config.ARGB_8888, false)
        while (min(b.width, b.height) > 64) b = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        return b
    }

    /** A tiny copy that fills the frame, dimmed; drawn large it is a soft blur, on any Android. */
    fun blurred(source: Bitmap, format: InstaFormat): Bitmap {
        val small = shrunk(source)
        val win = window(small.width.toFloat() / small.height, format, InstaFrame(false))
        val h = (18 / format.aspect).roundToInt()
        val out = Bitmap.createBitmap(18, h, Bitmap.Config.ARGB_8888)
        val dim = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.7f, 0.7f, 0.7f, 1f) }) }
        val src = Rect((win.left * small.width).toInt(), (win.top * small.height).toInt(), max(1, (win.right * small.width).toInt()), max(1, (win.bottom * small.height).toInt()))
        Canvas(out).drawBitmap(small, src, Rect(0, 0, 18, h), dim)
        return out
    }

    /** Saves frames in order to Pictures/Selects/Instagram/<name>; returns their new uris. */
    fun save(context: Context, name: String, frames: List<Bitmap>): List<Uri> {
        val stamp = System.currentTimeMillis()
        return frames.mapIndexedNotNull { i, bitmap -> saveOne(context, name, i, stamp, bitmap) }
    }

    /** Saves the frame at place [i] of a set started at [stamp]; null when it could not be written. */
    fun saveOne(context: Context, name: String, i: Int, stamp: Long, bitmap: Bitmap): Uri? {
        val folder = ShareSets.folder(name)
        val values =
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "%s %02d.jpg".format(folder, i + 1))
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.DATE_TAKEN, stamp + i)
                GallerySave.place(this, "Pictures/Selects/Instagram/$folder")
            }
        val resolver = context.contentResolver
        val uri = runCatching { resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) }.getOrNull() ?: return null
        return runCatching {
                resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) } ?: error("no stream")
                GallerySave.finish(context, uri)
                uri
            }
            .getOrElse {
                resolver.delete(uri, null, null)
                null
            }
    }

    /** A caption to start from: where and when, then the places in order. */
    fun caption(title: String, dates: String, places: List<String>): String {
        val head = listOf(title, dates).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        val stops = places.filter { it.isNotBlank() && !title.contains(it, ignoreCase = true) }.distinct()
        return if (stops.isEmpty()) head else head + "\n" + stops.joinToString(" → ")
    }
}
