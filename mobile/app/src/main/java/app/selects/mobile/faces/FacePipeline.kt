package app.selects.mobile.faces

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import app.selects.mobile.ml.Engine
import app.selects.mobile.ml.Engines
import app.selects.mobile.ml.ModelSpec
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Faces in one preview: detection on a square input, then for each face big enough an aligned
 * 112 px crop for the identity embedding and a 128 px crop for eyes and sunglasses.
 * Not thread-safe: run it on one inference thread.
 */
class FacePipeline(
    val detect: Engine,
    val detectSize: Int,
    val embed: Engine,
    val attrib: Engine?,
) : AutoCloseable {
    /** What this pipeline has done so far, for the run log. */
    val stats = FaceTimes()

    /** Faces in one preview: detection, then identity and eyes for each face. */
    fun read(bitmap: Bitmap): List<NewFace> = withSoftware(bitmap) { faces(it, detect(it)) }

    /** Face boxes in [bitmap] pixels, most confident first. */
    fun detect(bitmap: Bitmap): List<Detection> =
        withSoftware(bitmap) { software ->
            val t = System.nanoTime()
            val (input, scale) = FaceCrops.detectorInput(software, detectSize)
            val out = detect.run(input)
            FaceGeometry.decode(out, detectSize / FaceGeometry.STRIDE, scale, DETECT_THRESHOLD).also { stats.detectNs += System.nanoTime() - t }
        }

    /**
     * True when [found] in a small preview has faces worth a sharper look: big enough to identify,
     * but with fewer pixels here than the identity crop. Android's thumbnails differ in size from
     * phone to phone and photo to photo, so the pixels are counted, not assumed.
     */
    fun needsDetail(bitmap: Bitmap, found: List<Detection>): Boolean {
        val long = max(bitmap.width, bitmap.height)
        if (long >= DETAIL_PREVIEW * 3 / 4) return false
        val unit = 1024f / long
        return found.any { max(it.width, it.height).let { side -> side * unit >= EMBED_PX && side < DETAIL_BELOW_PX } }
    }

    /** Identity and eyes for each detected face in [bitmap]. */
    fun faces(bitmap: Bitmap, found: List<Detection>): List<NewFace> =
        withSoftware(bitmap) { software ->
            val w = software.width.toFloat()
            val h = software.height.toFloat()
            // Sizes are measured against a 1024 px preview, whatever size the preview came in.
            val unit = 1024f / max(w, h)
            found
                .filter { max(it.width, it.height) * unit >= MIN_FACE_PX }
                .map { d ->
                    val px = (max(d.width, d.height) * unit).roundToInt()
                    var embedding: FloatArray? = null
                    var attributes: FloatArray? = null
                    if (px >= EMBED_PX) {
                        val t = System.nanoTime()
                        embedding = FaceClustering.unit(embed.run(FaceCrops.aligned(software, d, 112)).copyOf())
                        stats.embedNs += System.nanoTime() - t
                    }
                    if (px >= EYES_PX && attrib != null) {
                        val t = System.nanoTime()
                        attributes = attrib.run(FaceCrops.square(software, d, 128, ATTRIB_SCALE))
                        stats.attribNs += System.nanoTime() - t
                    }
                    stats.faces++
                    val left = d.left.coerceIn(0f, w)
                    val top = d.top.coerceIn(0f, h)
                    NewFace(
                        x = left / w,
                        y = top / h,
                        w = (d.right.coerceIn(0f, w) - left) / w,
                        h = (d.bottom.coerceIn(0f, h) - top) / h,
                        score = d.score,
                        px = px,
                        yaw = d.yaw,
                        embedding = embedding,
                        leftOpen = attributes?.getOrNull(0),
                        rightOpen = attributes?.getOrNull(1),
                        glasses = attributes?.getOrNull(2),
                        mask = attributes?.getOrNull(3),
                        sunglasses = attributes?.getOrNull(4),
                    )
                }
        }

    private inline fun <T> withSoftware(bitmap: Bitmap, block: (Bitmap) -> T): T {
        val software = app.selects.mobile.gallery.SmallCopy.software(bitmap)
        try {
            return block(software)
        } finally {
            if (software !== bitmap) software.recycle()
        }
    }

    fun describe() = "detect:${detect.accelerator},embed:${embed.accelerator},attrib:${attrib?.accelerator}"

    override fun close() {
        runCatching { detect.close() }
        runCatching { embed.close() }
        runCatching { attrib?.close() }
    }

    companion object {
        private const val TAG = "SelectsFaces"

        /** Detector probability for a face. */
        const val DETECT_THRESHOLD = 0.55f

        /** Faces smaller than this (px in a 1024 preview) are ignored entirely. */
        const val MIN_FACE_PX = 12

        /** Faces at least this big get an identity embedding (they may join a known person). */
        const val EMBED_PX = 20

        /** Eye checks need a face at least this big. */
        const val EYES_PX = 24

        /**
         * The sharper preview read when the thumbnail shows faces too small to identify well. On
         * 1,002 trip photos, identity embeddings from a 512 px thumbnail agreed with ones from a
         * 2048 px preview at cosine 0.48 (faces of 20-40 px), 0.66 (40-60), 0.82 (60-90),
         * 0.93 (90-112) and 0.95+ above 112 px; detection itself found the same faces.
         */
        const val DETAIL_PREVIEW = 2048

        /** Faces with fewer pixels than this in the thumbnail are identified from the sharper preview. */
        const val DETAIL_BELOW_PX = 112

        /** The attribute model's crop: the detector box, this much larger. */
        const val ATTRIB_SCALE = 1.0f

        private const val CHIPS_AGAIN = "chips_again_kept"

        /** Opens the installed face models; null without the detector or the embedding model. */
        fun open(context: Context, installed: Map<String, Pair<ModelSpec, File>>): FacePipeline? {
            // The chips were turned off for the face models when the phone went down while two passes
            // closed and reopened them within a second. They now stay loaded (see Kept): both chips are
            // tried once more, and the guard turns one off again if the phone goes down while loading.
            val prefs = context.getSharedPreferences("faces", 0)
            if (!prefs.getBoolean(CHIPS_AGAIN, false)) {
                listOf(FaceModels.DETECT, FaceModels.EMBED, FaceModels.ATTRIB).forEach {
                    app.selects.mobile.ml.NpuGuard.reenable(context, it)
                    app.selects.mobile.ml.NpuGuard.reenable(context, it + app.selects.mobile.ml.NpuGuard.GPU)
                }
                prefs.edit().putBoolean(CHIPS_AGAIN, true).apply()
            }
            fun load(id: String): Engine? {
                val (spec, file) = installed[id] ?: return null
                // The AI chip first, as measured fastest for this chip (recognition about 15 ms a face there, about
                // 240 ms on the graphics chip). The models stay loaded between passes (see Kept).
                return runCatching { Engines.open(context, spec, file) }
                    .onSuccess { Log.i(TAG, "$id ${spec.version} on ${it.accelerator} in %.0f ms".format(it.loadMs)) }
                    .onFailure { Log.w(TAG, "$id failed to open: ${it.message}") }
                    .getOrNull()
            }
            val detect = load(FaceModels.DETECT) ?: return null
            val embed = load(FaceModels.EMBED) ?: return null.also { detect.close() }
            val size = installed.getValue(FaceModels.DETECT).first.input.width.takeIf { it > 0 } ?: 1024
            return FacePipeline(detect, size, embed, load(FaceModels.ATTRIB))
        }
    }
}

/** Accumulated nanoseconds of detection (with its input), identity and eyes; faces found; photos read again sharper. */
class FaceTimes {
    var detectNs = 0L
    var embedNs = 0L
    var attribNs = 0L
    var faces = 0L
    var sharper = 0L
}
