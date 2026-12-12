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
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import app.selects.mobile.MediaAccess
import app.selects.mobile.Photo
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

    fun cached(photo: Photo, size: Int): ImageBitmap? = thumbnails.get("${photo.uri}@$size")

    /** Screenshot tests put real images in place of the phone's thumbnail cache. */
    internal fun prime(photo: Photo, image: ImageBitmap, sizes: List<Int> = listOf(192, 240, 256, 320, 384, 512, 720, 1024)) {
        sizes.forEach { thumbnails.put("${photo.uri}@$it", image) }
    }

    suspend fun thumbnail(context: Context, photo: Photo, size: Int): ImageBitmap? {
        val key = "${photo.uri}@$size"
        thumbnails.get(key)?.let { return it }
        return withContext(thumbnailIo) {
            try {
                val uri = photo.uri.toUri()
                val bitmap =
                    if (Build.VERSION.SDK_INT >= 29 && (MediaAccess.direct(uri) || MediaAccess.video(uri)))
                        context.contentResolver.loadThumbnail(uri, Size(size, size), null)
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

/** A photo thumbnail that fades in once and shows a quiet placeholder while loading. */
@Composable
fun Thumb(
    photo: Photo,
    modifier: Modifier = Modifier,
    size: Int = 384,
    contentScale: ContentScale = ContentScale.Crop,
    placeholder: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    val context = LocalContext.current
    val cached = remember(photo.uri, size) { Images.cached(photo, size) }
    var image by remember(photo.uri, size) { mutableStateOf(cached) }
    LaunchedEffect(photo.uri, size) {
        if (image == null) image = Images.thumbnail(context, photo, size)
    }
    // Cached images appear instantly; new ones fade in rather than pop.
    val alpha by
        animateFloatAsState(
            if (image != null) 1f else 0f,
            animationSpec = if (cached != null) tween(0) else tween(Motion.StandardMs, easing = Motion.Standard),
            label = "thumb",
        )
    Box(modifier.background(placeholder)) {
        image?.let {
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
