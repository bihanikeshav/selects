package app.selects.mobile.video

import android.content.Context
import java.io.File

/**
 * How many frames a second each video has. Android's list does not say, so it is read from the
 * files, once per version of a file, and kept.
 */
object FrameRates {
    private fun file(context: Context) = File(context.filesDir, "framerates.tsv")

    private fun key(v: Video) = "${v.id}:${v.bytes}:${v.modified}"

    private var known: HashMap<String, Float>? = null

    @Synchronized
    private fun known(context: Context): HashMap<String, Float> =
        known ?: HashMap<String, Float>().also { map ->
            runCatching { file(context).forEachLine { l -> l.split('\t').let { p -> p.getOrNull(1)?.toFloatOrNull()?.let { map[p[0]] = it } } } }
            known = map
        }

    /** [videos] with the frame rates already known. */
    @Synchronized
    fun on(context: Context, videos: List<Video>): List<Video> = known(context).let { map -> videos.map { v -> map[key(v)]?.let { v.copy(fps = it) } ?: v } }

    @Synchronized
    fun missing(context: Context, videos: List<Video>): List<Video> = known(context).let { map -> videos.filter { key(it) !in map } }

    /** Reads those of [videos] that are not known yet: a few milliseconds each. An unreadable one counts as 30. */
    fun read(context: Context, videos: List<Video>, of: (Video) -> Float? = { VideoCheck.info(context, it.uri)?.fps }) {
        missing(context, videos).chunked(50).forEach { some ->
            val found = some.associate { key(it) to (of(it)?.takeIf { f -> f.isFinite() && f in 1f..1000f } ?: 30f) }
            synchronized(this) {
                known(context).putAll(found)
                runCatching { file(context).appendText(found.entries.joinToString("") { "${it.key}\t${it.value}\n" }) }
            }
        }
    }

    internal fun forget() {
        known = null
    }
}
