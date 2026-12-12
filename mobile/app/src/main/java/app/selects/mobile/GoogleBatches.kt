package app.selects.mobile

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

/**
 * Google Photos, sorted a batch at a time. The owner downloads photos in Google Photos itself (the
 * only way that keeps the place), which puts them in the phone's "Restored" folder. Selects sorts
 * what arrived, moves the chosen ones to DCIM/Selects and takes the rest off the phone again.
 *
 * Only files that came into Restored during the batch are ever touched: what was there before, and
 * every other folder, is never moved or removed.
 */
object GoogleBatches {
    const val PACKAGE = "com.google.android.apps.photos"
    /** Where the chosen photos go. Not Pictures/Selects, which holds stories and other things Selects made. */
    const val KEPT_FOLDER = "DCIM/Selects/"
    /** A trip may have this many quiet days, so one that ends this close to the batch's edge may go on. */
    private const val GAP_DAYS = 3L

    fun restored(relativePath: String) = relativePath.trimEnd('/').substringAfterLast('/').equals("Restored", ignoreCase = true)

    fun kept(relativePath: String) = relativePath.trimEnd('/').equals(KEPT_FOLDER.trimEnd('/'), ignoreCase = true)

    /** One download session. [before]: what Restored already held, never touched. [carried]: photos an earlier batch left waiting. */
    data class Batch(
        val id: Long,
        val month: YearMonth? = null,
        val before: Set<String> = emptySet(),
        val carried: Set<String> = emptySet(),
        /** Keep only each trip's best, or everything that is not weak. */
        val onlyBest: Boolean = true,
        /** The owner's own choices, by uri: true keeps, false removes. */
        val choices: Map<String, Boolean> = emptyMap(),
        /** Sort the trips at the edges too, without waiting for the next batch. */
        val noWaiting: Boolean = false,
    )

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
        if (batch.noWaiting) return emptySet()
        fun day(p: Photo) = Instant.ofEpochMilli(p.taken).atZone(zone).toLocalDate()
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
        for (p in members.sortedWith(Culling.ORDER)) {
            val v = verdicts[p.id]
            val chosen = batch.choices[p.uri]
            when {
                chosen != null -> if (chosen) keep += p else remove += p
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

    /**
     * The last check before anything leaves the phone, against the files as they are right now
     * ([present]: uri to folder and size): still in Restored, the same file, not there before the
     * batch, and not one to keep or to wait.
     */
    fun removable(batch: Batch, plan: Plan, present: Map<String, Pair<String, Long>>): List<Photo> {
        val stay = (plan.keep + plan.waiting).mapTo(HashSet()) { it.uri }
        return plan.remove.filter { p ->
            val (folder, bytes) = present[p.uri] ?: return@filter false
            restored(folder) && bytes == p.bytes && p.uri !in batch.before && p.uri !in stay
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
        val tmp = File(file.path + ".tmp")
        tmp.writeText(encode(saved).toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        cached = file.path to saved
    }

    /** Photos kept out of the trips until their trip is whole. While a batch is open everything shows. */
    fun hidden(context: Context): Set<String> = read(context).let { if (it.batch == null) it.waiting else emptySet() }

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
            ledger(context).takeIf { it.isFile }?.forEachLine { l -> l.split('\t').let { if (it.size >= 5) last[it[1] + "|" + it[2]] = it[4] } }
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
                )
            },
            strings(o.getJSONArray("waiting")),
            strings(o.getJSONArray("months")).mapTo(LinkedHashSet()) { YearMonth.parse(it) },
        )
    }

    // ---- Folders -------------------------------------------------------------------------------

    /** Restored joins the albums while a batch is open. DCIM/Selects joins once: turning it off in Folders lasts. */
    fun track(context: Context, entries: List<MediaEntry>, tracked: Set<String>): Set<String> {
        val open = read(context).batch != null
        val prefs = context.getSharedPreferences("google", Context.MODE_PRIVATE)
        val known = prefs.getStringSet("folders", emptySet()).orEmpty()
        val selects = entries.filter { kept(it.relativePath) }.mapTo(HashSet()) { it.albumId } - known
        // An open batch cannot be sorted without Restored, whatever was chosen before.
        val fresh = selects + (if (open) entries.filter { restored(it.relativePath) }.mapTo(HashSet()) { it.albumId } - tracked else emptySet())
        if (fresh.isEmpty()) return tracked
        prefs.edit().putStringSet("folders", known + selects).apply()
        return (tracked + fresh).also { Folders.setTracked(context, it) }
    }
}
