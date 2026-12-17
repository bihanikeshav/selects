package app.selects.mobile.google

import app.selects.mobile.util.writeWhole
import app.selects.mobile.util.localDate
import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import app.selects.mobile.db.MediaEntry
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.Folders
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Verdict
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.SmartGroup
import app.selects.mobile.video.Video

/**
 * Google Photos, sorted a batch at a time. The owner downloads photos in Google Photos itself (the
 * only way that keeps the place), which puts them in the phone's "Restored" folder. Selects sorts
 * what arrived, moves the chosen ones to DCIM/Selects and takes the rest off the phone again.
 * Videos come along: they are not judged, so they go unless the owner keeps them.
 *
 * Only files that came into Restored during the batch are ever touched: what was there before, and
 * every other folder, is never moved or removed.
 */
object GoogleBatches {
    const val PACKAGE = "com.google.android.apps.photos"

    /** Google Photos' own address for a search. */
    fun searchLink(query: String): android.net.Uri = android.net.Uri.parse("https://photos.google.com/search").buildUpon().appendPath(query).build()
    /** Where the chosen photos go. Not Pictures/Selects, which holds stories and other things Selects made. */
    const val KEPT_FOLDER = "DCIM/Selects/"
    /** A trip may have this many quiet days, so one that ends this close to the batch's edge may go on. */
    private const val GAP_DAYS = 3L

    fun restored(relativePath: String) = relativePath.trimEnd('/').substringAfterLast('/').equals("Restored", ignoreCase = true)

    fun kept(relativePath: String) = relativePath.trimEnd('/').equals(KEPT_FOLDER.trimEnd('/'), ignoreCase = true)

    /** One download session. [before]: what Restored already held, never touched. [carried]: photos an earlier batch left waiting. */
    data class Batch(
        val id: Long,
        /** Set when the batch is one whole month: only then can a trip be cut off at its edge. */
        val month: YearMonth? = null,
        val before: Set<String> = emptySet(),
        val carried: Set<String> = emptySet(),
        /** Keep only each trip's best, or everything that is not weak. */
        val onlyBest: Boolean = true,
        /** The owner's own choices, by uri: true keeps, false removes. */
        val choices: Map<String, Boolean> = emptyMap(),
        /** Sort the trips at the edges too, without waiting for the next batch. */
        val noWaiting: Boolean = false,
        /** What was searched for in Google Photos: "Germany June 2024". Null for photos that were here already. */
        val query: String? = null,
        /** Videos could be read when the batch began, so [before] knows the older ones and new ones may be touched. */
        val videos: Boolean = false,
    )

    /** The search for a [place] (a country or city, or blank) and a time, as it is typed in Google Photos. Null when both are open. */
    fun query(place: String, year: Int?, month: YearMonth?): String? =
        listOfNotNull(place.trim().ifEmpty { null }, month?.let(::label) ?: year?.toString()).joinToString(" ").ifEmpty { null }

    fun label(month: YearMonth): String = month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH))

    /** The whole months a finished batch leaves done. A place's photos are only part of a month. */
    fun covered(batch: Batch): Set<YearMonth> =
        batch.month?.let(::setOf) ?: batch.query?.takeIf { it.matches(Regex("[0-9]{4}")) }?.let { y -> (1..12).mapTo(LinkedHashSet()) { YearMonth.of(y.toInt(), it) } }.orEmpty()

    /** The batch's videos, shown and chosen like its photos. Their ids are negative: a photo may have the same number. */
    fun films(batch: Batch, videos: List<Video>): List<Photo> =
        if (!batch.videos) emptyList()
        else
            videos
                .filter { restored(it.relativePath) && it.uri !in batch.before }
                .map { v -> Photo(id = -v.id, uri = v.uri, name = v.name, status = "ready", preview = null, score = null, reason = null, decision = "unreviewed", error = null, taken = v.taken, source = VIDEO, relativePath = v.relativePath, bytes = v.bytes, modified = v.modified) }

    const val VIDEO = "video"

    data class Saved(val batch: Batch? = null, val waiting: Set<String> = emptySet(), val months: Set<YearMonth> = emptySet())

    // ---- The sort ------------------------------------------------------------------------------

    /** What happens to each photo of a batch when it is finished. */
    data class Plan(val keep: List<Photo> = emptyList(), val remove: List<Photo> = emptyList(), val waiting: List<Photo> = emptyList()) {
        val photos: Int
            get() = keep.size + remove.size + waiting.size
        val freed: Long
            get() = remove.sumOf { it.bytes }
    }

    /** The batch's photos among [photos]. */
    fun members(batch: Batch, photos: List<Photo>): List<Photo> = photos.filter { it.source == "gallery" && restored(it.relativePath) && it.uri !in batch.before }

    /**
     * Photos that wait for the next batch: trips that reach an edge of this one and may go on past
     * it, and loose photos right at that edge. A side whose month is already done has no edge. A
     * trip waits once: if nothing new joined it this time, it is sorted as it is.
     */
    fun waiting(batch: Batch, members: List<Photo>, trips: List<SmartGroup>, done: Set<YearMonth>, zone: ZoneId, today: LocalDate): Set<Long> {
        // A place or a year was asked for as a whole: nothing more of it is coming.
        if (batch.noWaiting || (batch.query != null && batch.month == null)) return emptySet()
        fun day(p: Photo) = localDate(p.taken, zone)
        val dated = members.filter { it.taken > 0 }
        val fresh = dated.filter { it.uri !in batch.carried }
        if (fresh.isEmpty()) return emptySet()
        val from = batch.month?.atDay(1) ?: fresh.minOf(::day)
        val to = batch.month?.atEndOfMonth() ?: fresh.maxOf(::day)
        val openBefore = YearMonth.from(from.minusDays(1)) !in done
        // Nothing has been photographed after today.
        val openAfter = to.isBefore(today) && YearMonth.from(to.plusDays(1)) !in done
        fun atEdge(first: LocalDate, last: LocalDate) =
            (openBefore && !first.isAfter(from.plusDays(GAP_DAYS))) || (openAfter && !last.isBefore(to.minusDays(GAP_DAYS)))
        val ids = dated.mapTo(HashSet()) { it.id }
        val inTrips = HashSet<Long>()
        val out = HashSet<Long>()
        for (trip in trips.filter { it.kind == GroupKind.TRIP }) {
            val mine = trip.photos.filter { it.id in ids }
            if (mine.isEmpty()) continue
            mine.forEach { inTrips += it.id }
            if (mine.none { it.uri !in batch.carried }) continue
            if (atEdge(trip.photos.filter { it.taken > 0 }.minOf(::day), trip.photos.maxOf(::day))) mine.forEach { out += it.id }
        }
        fresh.filter { it.id !in inTrips }.forEach { p -> if (atEdge(day(p), day(p))) out += p.id }
        return out
    }

    /** [verdicts] for every member, from its trip's sort or from sorting the loose photos together. */
    fun plan(batch: Batch, members: List<Photo>, verdicts: Map<Long, Verdict>, waiting: Set<Long>): Plan {
        val keep = ArrayList<Photo>()
        val remove = ArrayList<Photo>()
        val wait = ArrayList<Photo>()
        for (p in members.sortedWith(Photo.BY_TIME)) {
            val v = verdicts[p.id]
            val chosen = batch.choices[p.uri]
            when {
                chosen != null -> if (chosen) keep += p else remove += p
                p.source == VIDEO -> remove += p
                p.id in waiting -> wait += p
                // Not judged (no reading yet, or a file that cannot be read): it stays.
                v == null || p.status != "ready" -> keep += p
                p.decision == "keep" || v.pile == Pile.BEST -> keep += p
                v.pile == Pile.REJECTED -> remove += p
                else -> if (batch.onlyBest) remove += p else keep += p
            }
        }
        return Plan(keep, remove, wait)
    }

    /** A file as it is in the gallery right now. */
    data class Seen(val folder: String, val bytes: Long, val modified: Long)

    /**
     * The last check before anything leaves the phone, against the files as they are right now
     * ([present], by uri): still in Restored, the same file, not there before the
     * batch, and not one to keep or to wait.
     */
    fun removable(batch: Batch, plan: Plan, present: Map<String, Seen>): List<Photo> {
        val stay = (plan.keep + plan.waiting).mapTo(HashSet()) { it.uri }
        return plan.remove.filter { p ->
            val now = present[p.uri] ?: return@filter false
            // An edit can keep the size: the time it was changed must match as well.
            restored(now.folder) && now.bytes == p.bytes && now.modified == p.modified && p.uri !in batch.before && p.uri !in stay
        }
    }

    /** The month to offer next: the one before the earliest done in a row from the latest, else last month. */
    fun suggest(done: Set<YearMonth>, today: LocalDate): YearMonth {
        var month = done.maxOrNull() ?: return YearMonth.from(today).minusMonths(1)
        while (month in done) month = month.minusMonths(1)
        return month
    }

    /** How a photo did, for the list that will clean up Google Photos later. Only [weak] ones are candidates. */
    fun mark(p: Photo, v: Verdict?, kept: Boolean): String =
        when {
            kept -> "picked"
            v?.pile == Pile.REJECTED -> "weak"
            else -> "fine"
        }

    // ---- On file -------------------------------------------------------------------------------

    private fun dir(context: Context) = File(context.filesDir, "google").apply { mkdirs() }

    private fun file(context: Context) = File(dir(context), "state.json")

    /** Every photo sorted so far: batch, name, time taken, bytes, mark, latitude, longitude. */
    fun ledger(context: Context) = File(dir(context), "sorted.tsv")

    @Volatile private var cached: Pair<String, Saved>? = null

    fun read(context: Context): Saved {
        val file = file(context)
        cached?.let { if (it.first == file.path) return it.second }
        val saved = runCatching { if (file.isFile) decode(JSONObject(file.readText())) else Saved() }.getOrDefault(Saved())
        cached = file.path to saved
        return saved
    }

    @Synchronized
    fun write(context: Context, saved: Saved) {
        val file = file(context)
        writeWhole(file, encode(saved).toString())
        cached = file.path to saved
    }

    /** Photos kept out of the trips until their trip is whole. The ones an open batch took on are in the trips again. */
    fun hidden(context: Context): Set<String> = read(context).waiting

    /** Written as each group is moved or removed, so a batch stopped half way is still on the list. */
    fun record(context: Context, batch: Batch, photos: List<Photo>, kept: Boolean, verdicts: Map<Long, Verdict>) {
        val text =
            photos.joinToString("") { p ->
                listOf(batch.id, p.name.replace('\t', ' '), p.taken, p.bytes, mark(p, verdicts[p.id], kept), p.latitude ?: "", p.longitude ?: "").joinToString("\t") + "\n"
            }
        ledger(context).appendText(text)
    }

    /** How many sorted photos have each mark; a photo sorted twice counts once, as it was last. */
    fun marks(context: Context): Map<String, Int> =
        runCatching {
            val last = HashMap<String, String>()
            ledger(context).takeIf { it.isFile }?.forEachLine { l -> l.split('\t').let { if (it.size >= 5) last[it[1] + "|" + it[2] + "|" + it[3]] = it[4] } }
            last.values.groupingBy { it }.eachCount()
        }.getOrDefault(emptyMap())

    internal fun encode(s: Saved): JSONObject =
        JSONObject().apply {
            put("waiting", JSONArray(s.waiting.toList()))
            put("months", JSONArray(s.months.sorted().map { it.toString() }))
            s.batch?.let { b ->
                put(
                    "batch",
                    JSONObject().apply {
                        put("id", b.id)
                        b.month?.let { put("month", it.toString()) }
                        put("before", JSONArray(b.before.toList()))
                        put("carried", JSONArray(b.carried.toList()))
                        put("best", b.onlyBest)
                        put("noWaiting", b.noWaiting)
                        b.query?.let { put("query", it) }
                        put("videos", b.videos)
                        put("choices", JSONObject().apply { b.choices.forEach { (k, v) -> put(k, v) } })
                    },
                )
            }
        }

    internal fun decode(o: JSONObject): Saved {
        fun strings(a: JSONArray) = (0 until a.length()).mapTo(LinkedHashSet()) { a.getString(it) }
        val b = o.optJSONObject("batch")
        return Saved(
            b?.let {
                val choices = it.getJSONObject("choices")
                Batch(
                    it.getLong("id"),
                    if (it.has("month")) YearMonth.parse(it.getString("month")) else null,
                    strings(it.getJSONArray("before")),
                    strings(it.getJSONArray("carried")),
                    it.getBoolean("best"),
                    choices.keys().asSequence().associateWith { k -> choices.getBoolean(k) },
                    it.optBoolean("noWaiting"),
                    if (it.has("query")) it.getString("query") else null,
                    it.optBoolean("videos"),
                )
            },
            strings(o.getJSONArray("waiting")),
            strings(o.getJSONArray("months")).mapTo(LinkedHashSet()) { YearMonth.parse(it) },
        )
    }

    // ---- Folders -------------------------------------------------------------------------------

    private fun prefs(context: Context) = context.getSharedPreferences("google", Context.MODE_PRIVATE)

    /** The Restored folders, while a batch is open: read like the folders the owner chose, without changing that choice. */
    fun lent(context: Context): Set<String> = if (read(context).batch == null) emptySet() else prefs(context).getStringSet("restored", emptySet()).orEmpty()

    /**
     * The folders to read: the [chosen] ones and, while a batch is open, Restored. DCIM/Selects joins
     * the chosen ones once: turning it off in Folders lasts.
     */
    fun track(context: Context, entries: List<MediaEntry>, chosen: Set<String>): Set<String> {
        val prefs = prefs(context)
        val known = prefs.getStringSet("folders", emptySet()).orEmpty()
        val fresh = entries.filter { kept(it.relativePath) }.mapTo(HashSet()) { it.albumId } - known
        prefs.edit().putStringSet("folders", known + fresh).putStringSet("restored", entries.filter { restored(it.relativePath) }.mapTo(HashSet()) { it.albumId }).apply()
        // Read again: the owner may have changed the folders since.
        if (fresh.isNotEmpty()) Folders.setTracked(context, (Folders.chosen(context) ?: chosen) + fresh)
        return chosen + fresh + lent(context)
    }
}
