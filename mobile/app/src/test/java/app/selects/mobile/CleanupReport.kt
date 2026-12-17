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
import app.selects.mobile.gallery.AlbumSources
import app.selects.mobile.cleanup.Cleanup

/** Dumps every lookalike match on a real library. Skipped unless SELECTS_DB is set. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CleanupReport {
    @Test
    fun report() {
        val source = System.getenv("SELECTS_DB")?.let(::File)
        assumeTrue(source?.isFile == true)
        val context: Context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("selects.db")
        val target = context.getDatabasePath("selects.db").apply { parentFile?.mkdirs() }
        listOf("", "-wal", "-shm").forEach { suffix ->
            val file = File(source!!.path + suffix)
            if (file.isFile) file.copyTo(File(target.path + suffix), overwrite = true)
        }
        val store = PhotoStore(context)
        val gallery = store.catalog().filter { it.source == "gallery" }
        val smarts = app.selects.mobile.ml.SmartsStore(store)
        val plain = Cleanup.suggestions(gallery, tagsOf = { id -> smarts.tags(listOf(id))[id] })
        val groups = Cleanup.withBursts(plain, gallery, emptyMap())
        println("bursts and retakes: ${plain.count { it.kind == Cleanup.SIMILAR }} sets by fingerprint, ${groups.count { it.kind == Cleanup.SIMILAR }} with bursts")
        val out = File(System.getenv("SELECTS_REPORT") ?: "build/cleanup-report.tsv")
        out.writeText(
            buildString {
                appendLine("kind\tkeeperSource\tkeeperAlbum\tcopySource\tcopyAlbum\thamming\tcolor\taspect\tdetailK\tdetailC\tclipK\tclipC\tkeeper\tcopy\tkeeperPath\tcopyPath\tminutesApart")
                groups.filter { it.keeper != null }.forEach { g ->
                    val k = g.keeper!!
                    g.candidates.forEach { c ->
                        appendLine(
                            listOf(g.kind, AlbumSources.classify(k), k.album, AlbumSources.classify(c), c.album,
                                Cleanup.hashDistance(k, c), "%.4f".format(Cleanup.colorError(k, c) ?: -1.0), "%.3f".format(k.aspect),
                                "%.5f".format(k.detail ?: -1.0), "%.5f".format(c.detail ?: -1.0),
                                "%.2f".format(k.clipped ?: -1.0), "%.2f".format(c.clipped ?: -1.0), k.name, c.name,
                                k.relativePath + k.name, c.relativePath + c.name, kotlin.math.abs(k.taken - c.taken) / 60_000).joinToString("\t")
                        )
                    }
                }
            }
        )
        // Piles without a kept photo (low detail, exposure...), one photo per line.
        File(out.path.removeSuffix(".tsv") + "-singles.tsv").writeText(
            buildString {
                appendLine("kind\tsource\talbum\tdetail\tclipped\taspect\tname\tpath")
                groups.filter { it.keeper == null }.forEach { g ->
                    g.candidates.forEach { c ->
                        appendLine(listOf(g.kind, AlbumSources.classify(c), c.album, "%.5f".format(c.detail ?: -1.0), "%.2f".format(c.clipped ?: -1.0),
                            "%.3f".format(c.aspect), c.name, c.relativePath + c.name).joinToString("\t"))
                    }
                }
            }
        )
        println("CleanupReport:${gallery.size} photos, ready ${gallery.count { it.status == "ready" }}, " +
            groups.groupBy { it.kind }.map { (k, v) -> "$k=${v.sumOf { it.candidates.size }}" }.joinToString() + " -> ${out.absolutePath}")
    }
}
