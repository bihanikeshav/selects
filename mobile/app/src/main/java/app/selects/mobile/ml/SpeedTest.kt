package app.selects.mobile.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Size
import java.io.File
import app.selects.mobile.Photo

/** Turns a thumbnail into what an image model expects: centre crop, RGB 0..1, in its layout. */
object ImageInput {
    /** [out] and [argb] are reused when given (right size), so a long run allocates nothing per photo. */
    fun pixels(source: Bitmap, input: InputSpec, out: FloatArray? = null, argb: IntArray? = null): FloatArray {
        val w = input.width
        val h = input.height
        val software = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
        val scale = maxOf(w.toFloat() / software.width, h.toFloat() / software.height)
        val scaled =
            if (input.fit == "squash") Bitmap.createScaledBitmap(software, w, h, true)
            else
                Bitmap.createScaledBitmap(
                    software,
                    maxOf(w, (software.width * scale).toInt()),
                    maxOf(h, (software.height * scale).toInt()),
                    true,
                )
        val argb = argb?.takeIf { it.size == w * h } ?: IntArray(w * h)
        scaled.getPixels(argb, 0, w, (scaled.width - w) / 2, (scaled.height - h) / 2, w, h)
        if (scaled !== software) scaled.recycle()
        if (software !== source) software.recycle()
        val out = out?.takeIf { it.size == 3 * w * h } ?: FloatArray(3 * w * h)
        if (input.layout == "nhwc")
            for (i in argb.indices) {
                val p = argb[i]
                out[i * 3] = ((p shr 16) and 255) / 255f
                out[i * 3 + 1] = ((p shr 8) and 255) / 255f
                out[i * 3 + 2] = (p and 255) / 255f
            }
        else {
            val plane = w * h
            for (i in argb.indices) {
                val p = argb[i]
                out[i] = ((p shr 16) and 255) / 255f
                out[plane + i] = ((p shr 8) and 255) / 255f
                out[2 * plane + i] = (p and 255) / 255f
            }
        }
        return out
    }
}

/** Times a model on real photos from the camera folder: how fast, and on which processor. */
object SpeedTest {
    /** A 1024 px model's photo is 12 MB as numbers: twenty at once would fill the app's memory. */
    private const val INPUT_BYTES = 32L * 1024 * 1024

    /** How many different photos to keep ready; a test runs through them again until it has enough. */
    internal fun kept(input: InputSpec, count: Int): Int =
        (INPUT_BYTES / (4L * 3 * input.width.coerceAtLeast(1) * input.height.coerceAtLeast(1))).toInt().coerceIn(1, count)

    fun run(context: Context, spec: ModelSpec, file: File, photos: List<Photo>, count: Int = 20): SpeedResult {
        Engines.open(context, spec, file).use { engine ->
            val inputs: List<FloatArray> =
                if (spec.input.kind == "image")
                    photos.shuffled().asSequence().mapNotNull { photo ->
                        runCatching {
                            val uri = Uri.parse(photo.uri)
                            val thumb =
                                if (Build.VERSION.SDK_INT >= 29) context.contentResolver.loadThumbnail(uri, Size(512, 512), null)
                                else
                                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                                        decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / 512).coerceAtLeast(1))
                                    }
                            ImageInput.pixels(thumb, spec.input).also { thumb.recycle() }
                        }.getOrNull()
                    }.take(kept(spec.input, count)).toList()
                else emptyList()
            val ids = IntArray(spec.input.length.coerceAtLeast(1)) { if (it < 6) 100 + it * 37 else 0 }
            val runs = count
            require(spec.input.kind != "image" || inputs.isNotEmpty()) { "No photos to test with" }
            repeat(2) { if (spec.input.kind == "image") engine.run(inputs[it % inputs.size]) else engine.runTokens(ids) }
            val started = System.nanoTime()
            repeat(runs) { if (spec.input.kind == "image") engine.run(inputs[it % inputs.size]) else engine.runTokens(ids) }
            val ms = (System.nanoTime() - started) / 1e6 / runs
            return SpeedResult(engine.accelerator.name, ms, engine.loadMs, if (spec.input.kind == "image") inputs.size else runs, System.currentTimeMillis())
        }
    }
}
