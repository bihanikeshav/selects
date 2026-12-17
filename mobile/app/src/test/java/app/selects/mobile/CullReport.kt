package app.selects.mobile

import app.selects.mobile.util.dot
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
import app.selects.mobile.db.Photo
import app.selects.mobile.db.PhotoStore
import app.selects.mobile.gallery.AlbumNaming
import app.selects.mobile.cull.Culling
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Selection
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.OfflinePlaces
import app.selects.mobile.trips.SmartGrouping
import app.selects.mobile.story.StoryPicker

/**
 * Prints how each real trip is culled and which photos its story picks, without a device.
 * Skipped unless SELECTS_DB points to a copy of the app database. Output: build/cull-report.txt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CullReport {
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
        val zone = ZoneId.of(System.getenv("SELECTS_TZ") ?: "Asia/Kolkata")
        val places = GZIPInputStream(File("src/main/assets/places.bin").inputStream()).use(OfflinePlaces::read)
        val store = PhotoStore(context)
        val catalog = store.catalog()
        val tracked = catalog.filter { it.source == "gallery" && it.album == "Camera" }
        val home = places.homeCountry(tracked)
        val trips =
            SmartGrouping.suggest(tracked, zone, countryOf = { lat, lon -> places.lookup(lat, lon)?.place?.country })
                .map { AlbumNaming.name(it) { photos -> places.labelFor(photos, home) } }
                .filter { it.kind == GroupKind.TRIP }
        val placeOf = { p: Photo -> p.latitude?.let { lat -> places.lookup(lat, p.longitude!!)?.place?.name } }
        val out = StringBuilder()
        trips.sortedByDescending { it.end }.take(4).forEach { trip ->
            val started = System.nanoTime()
            val head = app.selects.mobile.ml.AesHead.load(context)
            val signals =
                app.selects.mobile.ml.Smarts.signals(app.selects.mobile.ml.SmartsStore(store).load(trip.photos.map { it.id }))
                    .mapValues { (_, s) -> val e = s.embedding; if (head == null || e == null || System.getenv("SELECTS_NO_HEAD") != null) s else head.score(e).let { r -> s.copy(aes = r.aesthetic, comp = r.composition) } }
                    .mapValues { (_, s) -> val e = s.embedding; val t = app.selects.mobile.ml.Taste.load(context); if (t == null || e == null || System.getenv("SELECTS_NO_TASTE") != null) s else s.copy(taste = app.selects.mobile.ml.Taste.score(t, e)) }
            val result = Culling.trip(trip.photos, signals, zone = zone)
            val verdicts = result.verdicts
            val cullMs = (System.nanoTime() - started) / 1_000_000
            val piles = verdicts.groupBy { it.pile }
            out.appendLine("== ${trip.place ?: trip.title} (${trip.dateLabel}): ${trip.photos.size} photos, ${signals.size} scored, cull $cullMs ms")
            val bestV = verdicts.filter { it.pile == Pile.BEST }
            fun kindOf(id: Long): String { val t = signals[id] ?: return "?"; return when { t.has("people") || t.has("group") || t.has("selfie") -> "people"; t.has("landscape") || t.has("city") -> "view"; t.tags.isEmpty() -> "?"; else -> "other" } }
            out.appendLine("  BEST KINDS: " + bestV.groupingBy { kindOf(it.photo.id) }.eachCount())
            out.appendLine("  DOCS/SCREENS kept out: " + trip.photos.count { signals[it.id]?.notATripPhoto == true })
            out.appendLine("  BEST FILES: " + bestV.joinToString(",") { it.photo.relativePath + it.photo.name })
            Pile.values().forEach { pile ->
                val list = piles[pile].orEmpty()
                out.appendLine("  $pile ${list.size}")
                if (pile != Pile.KEPT)
                    list.groupingBy { it.reason.replace(Regex("Frame \\d+"), "Frame N").replace(Regex("\\d+"), "N") }.eachCount()
                        .entries.sortedByDescending { it.value }.take(6)
                        .forEach { out.appendLine("      ${it.value}x ${it.key}") }
            }
            if (System.getenv("SELECTS_DIAG") != null) {
                // Consecutive frames close in time: why they are or are not one shot.
                val sorted = trip.photos.sortedWith(Photo.BY_TIME)
                sorted.zipWithNext().filter { (a, b) -> b.taken - a.taken in 0..30_000 }.forEach { (a, b) ->
                    val ea = signals[a.id]?.embedding
                    val eb = signals[b.id]?.embedding
                    val cos = if (ea != null && eb != null) "%.3f".format(dot(ea, eb)) else "-"
                    out.appendLine(
                        "  PAIR dt=${(b.taken - a.taken) / 1000}s cos=$cos hash=${Cleanup.hashDistance(a, b)} color=${Cleanup.colorError(a, b)?.let { "%.4f".format(it) }} " +
                            "aspect=${"%.2f".format(a.aspect)}/${"%.2f".format(b.aspect)} ok=${Selection.compatible(a, b, signals[a.id], signals[b.id])} ${a.name} ${b.name}"
                    )
                }
            }
            val stacks = Culling.stacks(trip.photos, signals)
            out.appendLine(
                "  STACKS: ${stacks.size} holding ${stacks.sumOf { it.photos.size }} photos; sizes " +
                    stacks.groupingBy { it.photos.size }.eachCount().toSortedMap() +
                    "; badges " + stacks.flatMap { st -> st.why.values.flatten() }.groupingBy { it }.eachCount()
            )
            out.appendLine("  CLOSE CALLS: ${verdicts.count { it.closeCall }}; MOMENTS ${result.moments.size}, without a pick ${result.moments.count { it.best.isEmpty() }}")
            out.appendLine("  WHY MISSED: " + verdicts.mapNotNull { it.missed?.replace(Regex("\\d+"), "N") }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(8).joinToString(", ") { "${it.value}x ${it.key}" })
            out.appendLine("  BEST HIGHLIGHTS: " + verdicts.mapNotNull { it.highlight?.replace(Regex("\\d+"), "N") }.groupingBy { it }.eachCount())
            out.appendLine("  ROLES ALL: " + verdicts.groupingBy { it.role }.eachCount())
            out.appendLine("  BEST ROLES: " + bestV.groupingBy { it.role }.eachCount())
            if (System.getenv("SELECTS_DIAG") != null)
                bestV.forEach { v ->
                    val tags = signals[v.photo.id]?.tags.orEmpty().entries.sortedByDescending { it.value }.take(3).joinToString(" ") { "${it.key}=${"%.2f".format(it.value)}" }
                    out.appendLine("    BEST ${v.photo.name} ${v.role} $tags aes=${signals[v.photo.id]?.aesthetic}")
                }
            val byPlace = trip.photos.groupingBy { placeOf(it) ?: "?" }.eachCount()
            val bestByPlace = piles[Pile.BEST].orEmpty().groupingBy { placeOf(it.photo) ?: "?" }.eachCount()
            val big = byPlace.filter { it.value >= 15 }
            out.appendLine("  PLACES 15+ COVERED: ${big.count { (bestByPlace[it.key] ?: 0) > 0 }}/${big.size}; max Best per place x kind " +
                (bestV.groupingBy { (placeOf(it.photo) ?: "?") + "|" + kindOf(it.photo.id) }.eachCount().values.maxOrNull() ?: 0))
            out.appendLine(
                "  BEST BY PLACE: " +
                    byPlace.entries.sortedByDescending { it.value }.take(14)
                        .joinToString(", ") { "${it.key} ${bestByPlace[it.key] ?: 0}/${it.value}" }
            )
            // Selection's own places (5 km clusters), the unit its per-place cap works on.
            val sortedTrip = trip.photos.distinctBy { it.id }.sortedWith(Photo.BY_TIME)
            val cluster = Selection.locations(sortedTrip, zone).let { l -> sortedTrip.indices.associate { sortedTrip[it].id to l[it] } }
            val byCluster = sortedTrip.groupingBy { cluster.getValue(it.id) }.eachCount()
            val bestByCluster = bestV.groupingBy { cluster.getValue(it.photo.id) }.eachCount()
            out.appendLine(
                "  BEST BY CLUSTER: " +
                    byCluster.entries.sortedByDescending { it.value }.take(14).joinToString(", ") { "${it.key} ${bestByCluster[it.key] ?: 0}/${it.value}" }
            )
            val story = StoryPicker.pick(trip.photos, 10, signals, verdicts = verdicts, placeOf = placeOf, tripStart = trip.photos.first().taken, zone = zone)
            out.appendLine("  STORY 10: " + story.joinToString(" | ") { "${it.caption} [${it.role}] ${it.photo.name}" })
            val story3 = StoryPicker.pick(trip.photos, 3, signals, verdicts = verdicts, placeOf = placeOf, tripStart = trip.photos.first().taken, zone = zone)
            out.appendLine("  STORY 3: " + story3.joinToString(" | ") { "${it.caption} ${it.photo.name}" })
            out.appendLine("  STORY 10 ROLES: " + story.groupingBy { verdicts.first { v -> v.photo.id == it.photo.id }.role }.eachCount())
            // Every photo with its verdict and scores, for looking at picks next to the rest.
            System.getenv("SELECTS_DUMP")?.let { dir ->
                val storyIds = story.map { it.photo.id }
                val score = Culling.scores(trip.photos, signals)
                val name = (trip.place ?: trip.title).replace(Regex("[^A-Za-z0-9]+"), "_")
                File(dir, "trip_$name.tsv").apply { parentFile?.mkdirs() }.writeText(
                    buildString {
                        appendLine("path\tpile\treason\tstory\taesthetic\taes\tcomp\tquality\tscore\trole\ttaken\ttags")
                        verdicts.sortedBy { it.photo.taken }.forEach { v ->
                            val s = signals[v.photo.id]
                            appendLine(listOf(v.photo.relativePath + v.photo.name, v.pile, v.reason, storyIds.indexOf(v.photo.id),
                                s?.aesthetic, s?.aes, s?.comp, s?.quality, score[v.photo.id]?.let { "%.3f".format(it) }, v.role, v.photo.taken,
                                s?.tags.orEmpty().entries.sortedByDescending { it.value }.take(3).joinToString(" ") { "${it.key}=${"%.2f".format(it.value)}" }).joinToString("\t"))
                        }
                    }
                )
            }
        }
        File(System.getenv("SELECTS_REPORT") ?: "build/cull-report.txt").apply { parentFile?.mkdirs() }.writeText(out.toString())
        println(out)
    }
}
