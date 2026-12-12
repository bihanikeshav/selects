package app.selects.mobile.ml

import android.content.Context
import java.io.File
import java.net.URL
import org.json.JSONObject

/** One downloadable file of a model. */
data class ModelFile(val name: String, val url: String, val sha256: String, val bytes: Long)

/** What a model expects as input. */
data class InputSpec(
    /** "image" (float 0..1 RGB) or "tokens" (int32 ids). */
    val kind: String,
    val width: Int = 0,
    val height: Int = 0,
    /** "nchw" or "nhwc". */
    val layout: String = "nchw",
    val length: Int = 0,
    /** "crop" (centre crop, CLIP-style) or "squash" (whole frame stretched, quality models). */
    val fit: String = "crop",
)

data class ModelSpec(
    val id: String,
    val name: String,
    val purpose: String,
    val version: String,
    /** "onnx" (ONNX Runtime, Qualcomm NPU provider) or "tflite" (LiteRT, Qualcomm delegate). */
    val runtime: String,
    /** The file to load; others (weights data, tokenizer) sit beside it. */
    val main: String,
    val files: List<ModelFile>,
    val input: InputSpec,
) {
    val bytes: Long
        get() = files.sumOf { it.bytes }
}

data class Catalog(val updated: String, val models: List<ModelSpec>)

/**
 * The model list and its files are assets of the project's "models" release on GitHub, so anyone can
 * download them. The app keeps the last list it fetched, so everything works offline once downloaded.
 *
 * Every model has one build that runs on any phone (graphics chip, or processor). It may also list
 * "variants": the same model compiled ahead of time for named chips, which starts faster there.
 */
object ModelCatalog {
    const val DEFAULT_SOURCE = "https://github.com/bihanikeshav/selects/releases/download/models/models.json"
    /** A laptop over USB: the default before the models had a public home. */
    const val OLD_SOURCE = "http://127.0.0.1:8765/models.json"

    /** [chip] is the phone's chip name (Build.SOC_MODEL), which picks a variant when one is made for it. */
    fun parse(json: String, source: String, chip: String = Engines.socModel()): Catalog {
        val root = JSONObject(json)
        val base = URL(source)
        val models = root.getJSONArray("models")
        return Catalog(
            root.optString("updated"),
            (0 until models.length()).map { i ->
                val m = models.getJSONObject(i)
                val input = m.getJSONObject("input")
                val variant =
                    m.optJSONArray("variants")?.let { v -> (0 until v.length()).map { v.getJSONObject(it) } }.orEmpty().firstOrNull { v ->
                        chip.isNotBlank() && v.getJSONArray("chips").let { c -> (0 until c.length()).any { chip.startsWith(c.getString(it), true) } }
                    }
                // What can be built per chip; the rest is the same model.
                val build = variant ?: m
                ModelSpec(
                    id = m.getString("id"),
                    name = m.getString("name"),
                    purpose = m.optString("purpose"),
                    version = build.getString("version"),
                    runtime = build.getString("runtime"),
                    main = build.getString("main"),
                    files =
                        build.getJSONArray("files").let { files ->
                            (0 until files.length()).map { j ->
                                val f = files.getJSONObject(j)
                                ModelFile(
                                    f.getString("name"),
                                    URL(base, f.getString("url")).toString(),
                                    f.getString("sha256"),
                                    f.getLong("bytes"),
                                )
                            }
                        },
                    input =
                        InputSpec(
                            input.getString("kind"),
                            input.optInt("width"),
                            input.optInt("height"),
                            input.optString("layout", "nchw"),
                            input.optInt("length"),
                            input.optString("fit", "crop"),
                        ),
                )
            },
        )
    }
}

/** Installed models live in files/models/<id>/<version>/. */
class ModelStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("models", 0)
    val root = File(context.filesDir, "models")

    var source: String
        get() = prefs.getString("source", null)?.takeIf { it.isNotBlank() && it != ModelCatalog.OLD_SOURCE } ?: ModelCatalog.DEFAULT_SOURCE
        set(value) = prefs.edit().putString("source", value.trim()).apply()

    var lastChecked: Long
        get() = prefs.getLong("checked", 0)
        set(value) = prefs.edit().putLong("checked", value).apply()

    fun catalog(): Catalog? =
        prefs.getString("catalog", null)?.let { json ->
            // Its file names are relative to where the list itself came from.
            runCatching { ModelCatalog.parse(json, prefs.getString("catalog_source", null) ?: ModelCatalog.OLD_SOURCE) }.getOrNull()
        }

    /** No list yet, one from another address, or one more than a day old. */
    fun stale(now: Long = System.currentTimeMillis()): Boolean =
        catalog() == null || prefs.getString("catalog_source", null) != source || now - lastChecked > 24 * 3_600_000L

    fun saveCatalog(json: String) {
        ModelCatalog.parse(json, source) // Refuse to store a list we cannot read.
        prefs.edit().putString("catalog", json).putString("catalog_source", source).apply()
    }

    fun dir(id: String, version: String) = File(root, "$id/$version")

    fun installedVersion(id: String): String? =
        File(root, "$id/installed").takeIf { it.isFile }?.readText()?.trim()

    fun installed(spec: ModelSpec): File? {
        val version = installedVersion(spec.id) ?: return null
        return File(dir(spec.id, version), spec.main).takeIf { it.isFile }
    }

    fun markInstalled(spec: ModelSpec) {
        File(root, spec.id).mkdirs()
        File(root, "${spec.id}/installed").writeText(spec.version)
        // Older versions are no longer needed once the new one is verified.
        File(root, spec.id).listFiles()?.filter { it.isDirectory && it.name != spec.version }?.forEach { it.deleteRecursively() }
    }

    fun delete(id: String) {
        File(root, id).deleteRecursively()
        prefs.edit().remove("speed:$id").apply()
    }

    fun sizeOnDisk(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun saveSpeed(id: String, result: SpeedResult) =
        prefs.edit().putString("speed:$id", result.toJson().toString()).apply()

    fun speed(id: String): SpeedResult? =
        prefs.getString("speed:$id", null)?.let { runCatching { SpeedResult.fromJson(JSONObject(it)) }.getOrNull() }
}

data class SpeedResult(
    val accelerator: String,
    val modelMs: Double,
    val loadMs: Double,
    val photos: Int,
    val at: Long,
    val note: String = "",
) {
    fun toJson() =
        JSONObject()
            .put("accelerator", accelerator)
            .put("modelMs", modelMs)
            .put("loadMs", loadMs)
            .put("photos", photos)
            .put("at", at)
            .put("note", note)

    companion object {
        fun fromJson(o: JSONObject) =
            SpeedResult(
                o.getString("accelerator"),
                o.getDouble("modelMs"),
                o.getDouble("loadMs"),
                o.getInt("photos"),
                o.getLong("at"),
                o.optString("note"),
            )
    }
}
