package app.selects.mobile.faces

import android.content.Context
import app.selects.mobile.ml.ModelSpec
import app.selects.mobile.ml.ModelStore
import java.io.File

/**
 * The three face models, downloaded from the model catalog like the others:
 *
 * - face-detect: Qualcomm Lightweight-Face-Detection (BSD-3), RGB 0..1 NCHW square input; one
 *   output [1, 15, S/8, S/8]: face probability, box (left, top, right, bottom distances in cells),
 *   5 landmarks (x1..x5, y1..y5 offsets in cells). See [FaceGeometry.decode].
 * - face-embed: CavaFace IR-SE-100 (MIT, ArcFace-style), aligned 112x112 RGB 0..1 NCHW face (ArcFace
 *   template); output a 512-d L2-normalised identity embedding (original + mirrored, inside the model).
 *   Chosen over MobileFaceNet, which split people in sunglasses into separate people.
 * - face-attrib: Qualcomm Facial-Attribute-Detection (BSD-3), 128x128 RGB 0..1 NCHW face; output 5
 *   probabilities: left eye open, right eye open, eyeglasses, mask, sunglasses.
 */
object FaceModels {
    const val DETECT = "face-detect"
    const val EMBED = "face-embed"
    const val ATTRIB = "face-attrib"
    val ALL = listOf(DETECT, EMBED, ATTRIB)

    /** Installed face models by id, with the catalog's description. */
    fun installed(context: Context): Map<String, Pair<ModelSpec, File>> {
        val store = ModelStore(context)
        val catalog = store.catalog() ?: return emptyMap()
        return ALL.mapNotNull { id ->
                val spec = catalog.models.firstOrNull { it.id == id } ?: return@mapNotNull null
                val file = store.installed(spec) ?: installedAnyVersion(store, spec) ?: return@mapNotNull null
                id to (spec to file)
            }
            .toMap()
    }

    /** A phone may hold an older build than the catalog lists; it still works. */
    private fun installedAnyVersion(store: ModelStore, spec: ModelSpec): File? {
        val version = store.installedVersion(spec.id) ?: return null
        val main = File(store.dir(spec.id, version), spec.main)
        return main.takeIf { it.isFile }
    }

    /** Detection and identity are needed; eye checks are added when that model is there. */
    fun ready(context: Context): Boolean = installed(context).keys.containsAll(listOf(DETECT, EMBED))
}
