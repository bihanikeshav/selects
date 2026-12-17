package app.selects.mobile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.db.TextStore
import app.selects.mobile.gallery.AlbumSources
import app.selects.mobile.cleanup.Cleanup

/** Dumps the Done and IDs piles of a real library, with the text behind each. Skipped unless SELECTS_DB is set. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotesReport {
    @Test
    fun report() {
        val source = System.getenv("SELECTS_DB")?.let(::File)
        assumeTrue(source?.isFile == true)
        val context: Context = ApplicationProvider.getApplicationContext()
        for (name in listOf("selects.db", "texts.db")) {
            context.deleteDatabase(name)
            val target = context.getDatabasePath(name).apply { parentFile?.mkdirs() }
            listOf("", "-wal", "-shm").forEach { suffix ->
                val file = File(source!!.parentFile, name + suffix)
                if (file.isFile) file.copyTo(File(target.path + suffix), overwrite = true)
            }
        }
        val store = PhotoStore(context)
        val gallery = store.catalog().filter { it.source == "gallery" }
        val smarts = app.selects.mobile.ml.SmartsStore(store)
        val texts = TextStore(context).use { it.all() }
        val tags = smarts.tags(texts.keys.toList())
        val groups = Cleanup.notes(gallery, texts, { tags[it] })
        val inDone = groups.flatMap { it.candidates }.mapTo(HashSet()) { it.id }
        val out = File(System.getenv("SELECTS_REPORT") ?: "build/notes-report.tsv")
        fun clean(s: String) = s.replace(Regex("""\s+"""), " ").take(300)
        out.writeText(
            buildString {
                appendLine("pile\twhy\tsource\ttaken\tname\tpath\ttopTags\ttext")
                groups.forEach { g ->
                    g.candidates.forEach { p ->
                        val top = tags[p.id].orEmpty().entries.sortedByDescending { it.value }.take(3).joinToString(",") { "%s:%.2f".format(it.key, it.value) }
                        appendLine(listOf(g.kind, g.why[p.id].orEmpty(), AlbumSources.classify(p), java.time.Instant.ofEpochMilli(p.taken).toString().take(10),
                            p.name, p.relativePath + p.name, top, clean(texts[p.id].orEmpty())).joinToString("\t"))
                    }
                }
                // Read but not offered: to look for ones the rules miss.
                gallery.filter { it.id in texts && it.id !in inDone }.forEach { p ->
                    val top = tags[p.id].orEmpty().entries.sortedByDescending { it.value }.take(3).joinToString(",") { "%s:%.2f".format(it.key, it.value) }
                    appendLine(listOf("-", "", AlbumSources.classify(p), java.time.Instant.ofEpochMilli(p.taken).toString().take(10),
                        p.name, p.relativePath + p.name, top, clean(texts[p.id].orEmpty())).joinToString("\t"))
                }
            }
        )
        println("NotesReport:${texts.size} read, " + groups.joinToString { "${it.kind}=${it.candidates.size}" } + " -> ${out.absolutePath}")
    }
}
