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

/**
 * Prints the albums the app would make for a real library, without a device.
 * Skipped unless SELECTS_DB points to a copy of the app database (see scripts/grouping_report.sh).
 * SELECTS_FOLDERS lists tracked folder names, comma separated (default: Camera).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GroupingReport {
    @Test
    fun report() {
        val source = System.getenv("SELECTS_DB")?.let(::File)
        assumeTrue(source?.isFile == true)
        val context: Context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("selects.db")
        val target = context.getDatabasePath("selects.db").apply { parentFile?.mkdirs() }
        // Bring the write-ahead log along so recent, uncheckpointed rows are included.
        listOf("", "-wal", "-shm").forEach { suffix ->
            val file = File(source!!.path + suffix)
            if (file.isFile) file.copyTo(File(target.path + suffix), overwrite = true)
        }
        val zone = ZoneId.of(System.getenv("SELECTS_TZ") ?: "Asia/Kolkata")
        val folders = (System.getenv("SELECTS_FOLDERS") ?: "Camera").split(',').map { it.trim() }.toSet()
        val places =
            GZIPInputStream(File("src/main/assets/places.bin").inputStream())
                .use(OfflinePlaces::read)
        val catalog = PhotoStore(context).use { it.catalog() }
        val tracked = catalog.filter { it.source == "gallery" && it.album in folders }
        val started = System.nanoTime()
        // SELECTS_HOMES: owner-set home towns as "lat,lon;lat,lon". SELECTS_ABROAD=city splits trips abroad per city.
        val homes =
            System.getenv("SELECTS_HOMES").orEmpty().split(';').mapNotNull { pair ->
                pair.split(',').takeIf { it.size == 2 }?.let { (a, b) -> a.trim().toDouble() to b.trim().toDouble() }
            }
        val plan =
            SmartGrouping.plan(
                tracked,
                zone,
                countryOf = { lat, lon -> places.lookup(lat, lon)?.place?.country },
                homes = homes,
                cityOf = { lat, lon -> places.lookup(lat, lon)?.place?.name },
                abroadByCity = System.getenv("SELECTS_ABROAD") == "city",
            )
        val home = plan.homeCountries.firstOrNull() ?: places.homeCountry(tracked)
        val trips = plan.groups.map { AlbumNaming.name(it) { photos -> places.labelFor(photos, home) } }
        val byKey = trips.associateBy { it.key }
        val groups =
            trips.map { g ->
                if (g.kind != GroupKind.JOURNEY) g
                else g.copy(place = JourneyNaming.title(g.chapters.mapNotNull(byKey::get).map { JourneyNaming.stop(it) { lat, lon -> places.lookup(lat, lon)?.place } }, plan.homeCountries))
            }
        val millis = (System.nanoTime() - started) / 1_000_000
        val out = File(System.getenv("SELECTS_REPORT") ?: "build/grouping-report.tsv")
        out.parentFile?.mkdirs()
        out.writeText(
            buildString {
                appendLine("# homes=${plan.homes.joinToString { "%.2f,%.2f".format(it.first, it.second) }} homeCountries=${plan.homeCountries}")
                appendLine("kind\tkey\tplace\tdates\tphotos\tlocated\tnaming")
                groups.forEach { group ->
                    val located = group.photos.count { it.latitude != null && it.longitude != null }
                    val naming =
                        if (group.kind == GroupKind.JOURNEY) "${group.stops}: " + group.chapters.joinToString(" > ") { byKey[it]?.place ?: it }
                        else if (group.automatic) places.explain(group.photos, home).second
                        else ""
                    appendLine(
                        "${group.kind}\t${group.key}\t${group.place ?: ""}\t${group.dateLabel}\t${group.photos.size}\t$located\t$naming\tway=${group.onTheWay.size}"
                    )
                }
            }
        )
        println(
            "GroupingReport: ${tracked.size} tracked photos in ${folders.joinToString()}, " +
                "${groups.size} albums in ${millis}ms -> ${out.absolutePath}"
        )
    }
}
