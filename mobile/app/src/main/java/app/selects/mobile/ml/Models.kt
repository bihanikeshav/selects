package app.selects.mobile.ml

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File
import java.net.URL
import kotlin.math.ceil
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
    /** What to run it on, best first: measured on phones like this one where the list says so. */
    val processors: List<Accelerator> = Accelerator.entries,
    /** The speed to expect here; null when nothing like this phone was measured. */
    val expected: MeasuredSpeed? = null,
) {
    val bytes: Long
        get() = files.sumOf { it.bytes }
}

/** One measurement from the list. [same]: on this phone's own chip, not just a similar one. */
data class MeasuredSpeed(val phone: String, val on: Accelerator, val ms: Double, val same: Boolean)

/** A phone as the list sees it: the names Android gives its chip, and its memory. */
data class Device(val names: List<String>, val ramGb: Int) {
    companion object {
        fun current(context: Context): Device {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
            // Android reports a little less than what is built in: 7.3 GB on an 8 GB phone.
            return Device(listOf(Engines.socModel(), Build.BOARD.orEmpty(), Build.HARDWARE.orEmpty()).filter { it.isNotBlank() }, ceil(info.totalMem / 1073741824.0).toInt())
        }
    }
}

/** [chip] and [tier] describe this phone; the chip is null when the list does not know it. */
data class Catalog(val updated: String, val models: List<ModelSpec>, val chip: String? = null, val tier: String = "")

/**
 * The model list is selects.best/models/models.json, kept in git (mobile/models writes it); the files
 * are assets of the project's "models" release. The app keeps the last list it fetched, so everything
 * works offline once downloaded.
 *
 * The list says, per chip, what was measured on real phones, so each phone gets the build that suits
 * it and runs it on the processor that was fastest there. A chip that was not measured goes by a
 * similar one; a chip the list does not know goes by the phone's memory.
 */
object ModelCatalog {
    const val DEFAULT_SOURCE = "https://selects.best/models/models.json"
    /** A laptop over USB: the default before the models had a public home. */
    const val OLD_SOURCE = "http://127.0.0.1:8765/models.json"

    private class Chip(val id: String, val name: String, val tier: String, val like: String?)

    fun parse(json: String, source: String, device: Device): Catalog {
        val root = JSONObject(json)
        root.getJSONArray("models") // Anything else a server may answer with is not a list.
        val base = URL(source)
        val chip = root.objects("chips").firstOrNull { c -> c.strings("match").any { m -> device.names.any { same(it, m) } } }?.let { Chip(it.getString("id"), it.getString("name"), it.getString("tier"), it.text("like")) }
        val tiers = root.objects("tiers")
        val tier =
            tiers.firstOrNull { it.getString("id") == chip?.tier }
                ?: tiers.filter { device.ramGb >= it.optInt("min_ram_gb") }.maxByOrNull { it.optInt("min_ram_gb") }
        // Whose measurements speak for this phone, closest first.
        val alike = listOfNotNull(chip?.id, chip?.like, tier?.text("like").takeIf { chip == null })
        val models =
            root.objects("models").filter { device.ramGb >= it.optInt("min_ram_gb") }.mapNotNull { m ->
                // A list without "builds" (a laptop's, while testing) describes one build itself.
                val builds = m.objects("builds").ifEmpty { listOf(m) }
                val fits = builds.filter { device.ramGb >= it.optInt("min_ram_gb") }
                val build = fits.firstOrNull { chip != null && chip.id in it.strings("chips") } ?: fits.firstOrNull { !it.has("chips") } ?: return@mapNotNull null
                val version = build.getString("version")
                val speeds = m.objects("speeds").filter { it.text("version") == null || it.text("version") == version }
                val (about, results) = alike.firstNotNullOfOrNull { id -> speeds.filter { it.getString("chip") == id }.ifEmpty { null }?.let { id to it } } ?: (null to emptyList())
                val ran = results.filter { !it.optBoolean("failed") && processor(it) != null }.sortedBy { it.getDouble("ms") }
                val failed = results.filter { it.optBoolean("failed") }.mapNotNull(::processor).toSet()
                val input = m.getJSONObject("input")
                ModelSpec(
                    id = m.getString("id"),
                    name = m.getString("name"),
                    purpose = m.optString("purpose"),
                    version = version,
                    runtime = build.getString("runtime"),
                    main = build.getString("main"),
                    files =
                        build.objects("files").map { f ->
                            ModelFile(f.getString("name"), URL(base, f.getString("url")).toString(), f.getString("sha256"), f.getLong("bytes"))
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
                    processors = order(ran.mapNotNull(::processor), failed),
                    expected = ran.firstOrNull()?.let { MeasuredSpeed(it.getString("phone"), processor(it)!!, it.getDouble("ms"), about == chip?.id) },
                )
            }
        return Catalog(root.optString("updated"), models, chip?.name, tier?.text("id").orEmpty())
    }

    /**
     * Measured processors first, fastest first, then the ones nobody measured, without those known not
     * to work. The main processor can always run a model, and nothing measured slower than it is tried.
     */
    internal fun order(measured: List<Accelerator>, failed: Set<Accelerator>): List<Accelerator> {
        val known = measured.distinct()
        val unknown = Accelerator.entries.filter { it !in known && it !in failed && it != Accelerator.CPU }
        val cpu = known.indexOf(Accelerator.CPU)
        return (if (cpu >= 0) known.take(cpu) else known) + unknown + Accelerator.CPU
    }

    /** "SM8650" is "SM8650-AC" too, but "Tensor" is not "Tensor G3" and "SM865" not "SM8650". */
    internal fun same(name: String, match: String): Boolean =
        name.startsWith(match, ignoreCase = true) && name.getOrNull(match.length).let { it == null || !(it.isDigit() || it == ' ') }

    private fun processor(speed: JSONObject): Accelerator? = Accelerator.entries.firstOrNull { it.name.equals(speed.optString("on"), true) }

    private fun JSONObject.objects(key: String): List<JSONObject> = optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()

    private fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()

    private fun JSONObject.text(key: String): String? = if (has(key) && !isNull(key)) getString(key) else null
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
            runCatching { ModelCatalog.parse(json, prefs.getString("catalog_source", null) ?: prefs.getString("source", null)?.takeIf { it.isNotBlank() } ?: ModelCatalog.OLD_SOURCE, Device.current(context)) }.getOrNull()
        }

    /** No list yet, one from another address, or one more than a day old. */
    fun stale(now: Long = System.currentTimeMillis()): Boolean =
        catalog() == null || prefs.getString("catalog_source", null) != source || now - lastChecked > 24 * 3_600_000L

    fun saveCatalog(json: String) {
        ModelCatalog.parse(json, source, Device.current(context)) // Refuse to store a list we cannot read.
        prefs.edit().putString("catalog", json).putString("catalog_source", source).apply()
    }

    fun dir(id: String, version: String) = File(root, "$id/$version")

    fun installedVersion(id: String): String? =
        File(root, "$id/installed").takeIf { it.isFile }?.readText()?.trim()

    fun installed(spec: ModelSpec): File? {
        val version = installedVersion(spec.id) ?: return null
        return File(dir(spec.id, version), spec.main).takeIf { it.isFile }
    }

    /** Model [id] of [catalog] as installed here, see [Smarts.installedModel]. */
    fun installedModel(catalog: Catalog?, id: String): Pair<ModelSpec, File>? =
        catalog?.models?.firstOrNull { it.id == id }?.let { Smarts.installedModel(this, it) }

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
