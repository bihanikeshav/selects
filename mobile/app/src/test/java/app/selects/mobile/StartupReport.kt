package app.selects.mobile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.ZoneId
import java.util.zip.GZIPInputStream
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.gallery.AlbumNaming
import app.selects.mobile.cull.Culling
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.OfflinePlaces
import app.selects.mobile.trips.SmartGrouping

/** Times each step the library screen runs at startup, on a real database copy (SELECTS_DB). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StartupReport {
    @Test
    fun report() {
        val source = System.getenv("SELECTS_DB")?.let(::File)
        assumeTrue(source?.isFile == true)
        val context: Context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("selects.db")
        val target = context.getDatabasePath("selects.db").apply { parentFile?.mkdirs() }
        listOf("", "-wal", "-shm").forEach { s -> File(source!!.path + s).takeIf { it.isFile }?.copyTo(File(target.path + s), true) }
        val out = StringBuilder()
        var t = System.nanoTime()
        fun step(name: String) {
            val now = System.nanoTime()
            out.appendLine("%-28s %6d ms".format(name, (now - t) / 1_000_000))
            t = now
        }
        val zone = ZoneId.of("Asia/Kolkata")
        val store = PhotoStore(context)
        step("open db")
        val catalog = store.catalog()
        step("catalog (${catalog.size})")
        store.jobs(); store.albumNames()
        step("jobs + names")
        val gallery = catalog.filter { it.source == "gallery" }
        val tracked = gallery.filter { it.album == "Camera" }
        step("filter")
        val places = GZIPInputStream(File("src/main/assets/places.bin").inputStream()).use(OfflinePlaces::read)
        step("places load")
        val home = places.homeCountry(tracked)
        step("home country")
        val groups =
            SmartGrouping.suggest(tracked, zone, countryOf = { lat, lon -> places.lookup(lat, lon)?.place?.country })
        step("grouping (${groups.size})")
        val named = groups.map { AlbumNaming.name(it) { p -> places.labelFor(p, home) } }
        step("naming")
        named.filter { it.kind == GroupKind.TRIP }.forEach { Culling.cull(it.photos, zone = zone) }
        step("culls")
        Cleanup.suggestions(tracked)
        step("cleanup tracked")
        Cleanup.suggestions(gallery)
        step("cleanup gallery (${gallery.size})")
        File(System.getenv("SELECTS_REPORT") ?: "build/startup-report.txt").writeText(out.toString())
        println(out)
    }
}
