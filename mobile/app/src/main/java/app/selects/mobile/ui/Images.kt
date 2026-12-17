package app.selects.mobile.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.core.net.toUri
import app.selects.mobile.gallery.MediaAccess
import app.selects.mobile.db.Photo
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Thumbnails come from Android's thumbnail cache and stay in memory while scrolling. Full-size
 * images for the viewer are decoded to screen size, a few at a time.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
object Images {
    private val thumbnails =
        object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 10 / 1024).toInt()) {
            override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4 / 1024
        }
    // Hardware bitmaps live in graphics memory, so screen-sized ones cost the heap nothing. Enough
    // for two screens of six photos, or for a few zoomed ones.
    private val large =
        object : LruCache<String, ImageBitmap>(192 * 1024) {
            override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4 / 1024
        }
    private val thumbnailIo = Dispatchers.IO.limitedParallelism(6)
    private val largeIo = Dispatchers.IO.limitedParallelism(2)

    /** With the shape: a small copy is another picture once the right one is known. */
    private fun key(photo: Photo, size: Int) = "${photo.uri}@$size@${(photo.aspect * 100).toInt()}"

    fun cached(photo: Photo, size: Int): ImageBitmap? = thumbnails.get(key(photo, size))

    /** Screenshot tests put real images in place of the phone's thumbnail cache. */
    internal fun prime(photo: Photo, image: ImageBitmap, sizes: List<Int> = listOf(192, 240, 256, 320, 384, 512, 720, 1024)) {
        sizes.forEach { thumbnails.put(key(photo, it), image) }
    }

    suspend fun thumbnail(context: Context, photo: Photo, size: Int): ImageBitmap? {
        val key = key(photo, size)
        thumbnails.get(key)?.let { return it }
        return withContext(thumbnailIo) {
            try {
                val uri = photo.uri.toUri()
                val bitmap =
                    if (Build.VERSION.SDK_INT >= 29 && MediaAccess.video(uri)) context.contentResolver.loadThumbnail(uri, Size(size, size), null)
                    else if (MediaAccess.direct(uri)) app.selects.mobile.gallery.SmallCopy.load(context, uri, size, photo.aspect)
                    else decode(context, photo, size)
                bitmap.asImageBitmap().also { thumbnails.put(key, it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    fun cachedFull(photo: Photo, size: Int): ImageBitmap? = large.get("${photo.uri}@$size")

    /**
     * A photo decoded straight into graphics memory at the size it is shown, so drawing it never
     * stalls the screen with a texture upload and swiping does not churn the heap.
     */
    suspend fun full(context: Context, photo: Photo, size: Int): ImageBitmap? {
        val key = "${photo.uri}@$size"
        large.get(key)?.let { return it }
        return withContext(largeIo) {
            try {
                decode(context, photo, size, hardware = true).asImageBitmap().also { large.put(key, it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    /** A square part of the photo about [size] px wide, from the photo itself. [where] gives the part in a picture that wide and high. */
    suspend fun part(context: Context, photo: Photo, size: Int, where: (Int, Int) -> android.graphics.Rect): ImageBitmap? =
        withContext(largeIo) {
            try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, photo.uri.toUri())) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val whole = where(info.size.width, info.size.height).width()
                    val scale = (size.toDouble() / whole).coerceAtMost(1.0)
                    val w = max(1, (info.size.width * scale).toInt())
                    val h = max(1, (info.size.height * scale).toInt())
                    decoder.setTargetSize(w, h)
                    decoder.crop = where(w, h)
                }.asImageBitmap()
            } catch (_: Exception) {
                null
            }
        }

    private fun decode(context: Context, photo: Photo, size: Int, hardware: Boolean = false): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, photo.uri.toUri())) {
            decoder,
            info,
            _ ->
            if (hardware) decoder.allocator = ImageDecoder.ALLOCATOR_HARDWARE
            val scale = (size.toDouble() / max(info.size.width, info.size.height)).coerceAtMost(1.0)
            decoder.setTargetSize(
                max(1, (info.size.width * scale).toInt()),
                max(1, (info.size.height * scale).toInt()),
            )
        }
}

/**
 * The longest side, in pixels, a photo needs to fill a box without being stretched: cropping to the
 * box's shape leaves only part of it. In steps, so boxes of nearly one size share a picture.
 */
internal fun sharpSide(aspect: Double, width: Int, height: Int): Int {
    if (width <= 0 || height <= 0) return 0
    if (aspect <= 0) return max(sharpSide(16.0 / 9, width, height), sharpSide(9.0 / 16, width, height))
    val shape = aspect
    val shown = max(width.toDouble(), height * shape)
    val longest = if (shape >= 1) shown else shown / shape
    return ((longest / 256).toInt() + 1).coerceAtMost(10) * 256
}

/** A photo thumbnail that fades in once and shows a quiet placeholder while loading. */
@Composable
fun Thumb(
    photo: Photo,
    modifier: Modifier = Modifier,
    size: Int = 384,
    /** Android's small copy first, then the photo itself at the size of this box. For the few large pictures, not for grids. */
    sharp: Boolean = false,
    contentScale: ContentScale = ContentScale.Crop,
    placeholder: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    val context = LocalContext.current
    val cached = remember(photo.uri, size) { Images.cached(photo, size) }
    var image by remember(photo.uri, size) { mutableStateOf(cached) }
    LaunchedEffect(photo.uri, size) {
        if (image == null) image = Images.thumbnail(context, photo, size)
    }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val side = if (sharp) sharpSide(photo.aspect, box.width, box.height) else 0
    var full by remember(photo.uri, side) { mutableStateOf(if (side > 0) Images.cachedFull(photo, side) else null) }
    if (side > 0) LaunchedEffect(photo.uri, side) { if (full == null) full = Images.full(context, photo, side) }
    // Cached images appear instantly; new ones fade in rather than pop.
    val alpha by
        animateFloatAsState(
            if (image != null || full != null) 1f else 0f,
            animationSpec = if (cached != null) tween(0) else tween(Motion.StandardMs, easing = Motion.Standard),
            label = "thumb",
        )
    Box(modifier.background(placeholder).then(if (sharp) Modifier.onSizeChanged { box = it } else Modifier)) {
        (full ?: image)?.let {
            Image(
                it,
                contentDescription = null,
                contentScale = contentScale,
                // A layer only while fading in: a grid of fully shown thumbnails draws without one each.
                modifier = Modifier.fillMaxSize().then(if (alpha < 1f) Modifier.alpha(alpha) else Modifier),
            )
        }
    }
}
