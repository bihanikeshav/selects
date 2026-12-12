package app.selects.mobile.ml

import android.content.Context
import app.selects.mobile.Photo
import app.selects.mobile.PhotoSignals
import app.selects.mobile.PhotoStore
import java.io.File

/** Reading stored model results for culling and stories. */
object Smarts {
    const val SIGLIP_IMAGE = "siglip2-image"
    const val SIGLIP_TEXT = "siglip2-text"
    const val QUALITY = "topiq-quality"
    /**
     * No longer downloaded: the light-and-composition scores on the SigLIP embedding replaced it. A
     * phone that still has it listed keeps using it.
     */
    const val AESTHETIC = "topiq-aesthetics"
    val IMAGE_MODELS = listOf(SIGLIP_IMAGE, QUALITY, AESTHETIC)
    val NEEDED_IMAGE_MODELS = listOf(SIGLIP_IMAGE, QUALITY)
    val ALL_MODELS = IMAGE_MODELS + SIGLIP_TEXT

    /** Stored rows for these photos (absent when not read yet). */
    fun load(context: Context, photos: List<Photo>): Map<Long, Smart> =
        PhotoStore(context).use { SmartsStore(it).load(photos.map { p -> p.id }) }

    /** Culling's signals for these photos, from stored rows. Photos not read yet are absent. */
    fun signals(context: Context, photos: List<Photo>): Map<Long, PhotoSignals> = signals(load(context, photos))

    /** Content tag probabilities (keys in [SmartTags.KEYS]); absent when not computed yet. */
    fun tags(context: Context, photos: List<Photo>): Map<Long, Map<String, Float>> = tags(load(context, photos))

    fun signals(rows: Map<Long, Smart>): Map<Long, PhotoSignals> = rows.mapValues { (_, s) -> signal(s) }

    fun tags(rows: Map<Long, Smart>): Map<Long, Map<String, Float>> =
        rows.filterValues { it.tags.isNotEmpty() }.mapValues { it.value.tags }

    /**
     * Faces are inferred from the tags until a face model exists: people as the subject means at
     * least one face, a group photo at least two. Unknown (null) without tags.
     */
    fun signal(s: Smart): PhotoSignals =
        PhotoSignals(
            quality = s.quality,
            aesthetic = s.aesthetic,
            embedding = s.embedding,
            faces =
                if (s.tags.isEmpty()) null
                else if (s.has("group")) 2
                else if (s.has("people") || s.has("selfie")) 1
                else 0,
            tags = s.tags,
        )

    /**
     * The installed file for a model in the catalog. A phone may hold an older or newer build than
     * the catalog lists (a .tflite where the list now has .onnx, say); then the model file in the
     * installed folder is used with the catalog's input description.
     */
    fun installedModel(store: ModelStore, spec: ModelSpec): Pair<ModelSpec, File>? {
        store.installed(spec)?.let { return spec to it }
        val version = store.installedVersion(spec.id) ?: return null
        val dir = store.dir(spec.id, version)
        val main =
            dir.listFiles()
                ?.filter { it.isFile && (it.extension == "onnx" || it.extension == "tflite") && !it.name.endsWith("_npu_ctx.onnx") }
                ?.maxByOrNull { it.length() }
                ?: return null
        return spec.copy(version = version, main = main.name, runtime = if (main.extension == "onnx") "onnx" else "tflite") to main
    }

    /** True when the three image models are installed, so a full read is worth starting. */
    fun imageModelsReady(context: Context): Boolean {
        val store = ModelStore(context)
        val catalog = store.catalog() ?: return false
        return NEEDED_IMAGE_MODELS.all { id -> catalog.models.firstOrNull { it.id == id }?.let { installedModel(store, it) } != null }
    }
}
