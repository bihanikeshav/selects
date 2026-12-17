package app.selects.mobile.library

import app.selects.mobile.faces.Faces
import app.selects.mobile.ml.AesHead
import app.selects.mobile.ml.LearnedTaste
import app.selects.mobile.ml.Smarts
import app.selects.mobile.ml.SmartsStore
import app.selects.mobile.ml.Taste
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import app.selects.mobile.db.LookRow
import app.selects.mobile.db.LookStore
import app.selects.mobile.db.Photo
import app.selects.mobile.look.Levels
import app.selects.mobile.look.LookNote
import app.selects.mobile.look.LookNotes
import app.selects.mobile.cull.BestEdits
import app.selects.mobile.cull.BestMarks
import app.selects.mobile.cull.Covers
import app.selects.mobile.cull.Culling
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.TasteRounds
import app.selects.mobile.cull.TasteTeacher
import app.selects.mobile.cull.Verdict
import app.selects.mobile.trips.GroupKind

/** Sorts trips and loose photos into piles, with the model results each photo needs cached. */
internal class TripSorter(core: LibraryCore, private val zone: ZoneId) : LibraryPart(core) {
    private val cullCache = mutableMapOf<String, Pair<Int, TripCull>>()
    private val smartsCache = HashMap<Long, PhotoSignals>()
    /** The smarts table's (row count, latest change) when it was last read; see [refreshSmarts]. */
    private var smartsStamp: Pair<Int, Long>? = null
    private val smartsTried = HashSet<Long>()

    /** Sorts every trip into piles. Unchanged trips reuse their last result. */
    fun culls(albums: List<Album>): Map<String, TripCull> {
        val sort = SortSettings.read(app)
        // A journey is sorted as a whole too: its Best runs across every city with the usual variety caps.
        val trips = albums.filter { it.group.kind == GroupKind.TRIP || it.group.kind == GroupKind.JOURNEY }
        val marks = runCatching { BestEdits.read(app) }.getOrDefault(BestMarks())
        // Journey photos are all in its trips: read each photo once.
        val tripPhotos = trips.filter { it.group.kind == GroupKind.TRIP }.flatMap { it.photos }
        refreshSmarts(tripPhotos + trips.flatMap { it.group.onTheWay })
        val meId = runCatching { Faces.me(app)?.person?.id }.getOrNull()
        // Faces, once found, replace the tag-based guess: real counts, the owner, closed eyes.
        val faces = runCatching { Faces.faceSignals(app, tripPhotos.distinctBy { it.id }) }.getOrDefault(emptyMap())
        val looks = looksOf(tripPhotos + trips.flatMap { it.group.onTheWay })
        cullCache.keys.retainAll(trips.map { it.key }.toSet())
        // The owner's learned taste, once they have taught it enough.
        if (runCatching { TasteTeacher.outdated(app) }.getOrDefault(false)) runCatching { TasteTeacher.refit(app, tasteDecisions(), tasteFeatures()) }
        val learned = runCatching { TasteTeacher.model(app) }.getOrNull()
        val tasteStamp = runCatching { TasteTeacher.stamp(app) }.getOrDefault(0L)
        return trips.associate { album ->
            // Only the owner's own camera: photos received on WhatsApp and the like are never in a trip.
            val photos = album.photos
            val signals =
                smartsFor(photos + album.group.onTheWay).toMutableMap().also { map ->
                    photos.forEach { p ->
                        val f = faces[p.id] ?: return@forEach
                        map[p.id] =
                            (map[p.id] ?: PhotoSignals()).copy(
                                faces = f.faces,
                                hasMe = f.hasMe,
                                eyesClosed = f.eyesClosed,
                                myEyesClosed = f.myEyesClosed,
                                // Every clustered face, so bursts can compare who is in each take.
                                people = f.boxes.mapNotNull { b -> b.personId }.distinct(),
                                faceList = faceSigs(f.boxes, meId),
                            )
                    }
                    addLooks(photos, map, looks)
                    // A shaken photo from the way is no cover.
                    album.group.onTheWay.forEach { p -> looks[p.id]?.look?.let { look -> map[p.id] = (map[p.id] ?: PhotoSignals()).copy(look = look, subjectSharp = look.subjectSharp) } }
                }
            val ids = photos.mapTo(HashSet()) { it.id }
            val tripMarks = BestMarks(marks.added.filterTo(HashSet()) { it in ids }, marks.removed.filterTo(HashSet()) { it in ids })
            val hash = (((photos.hashCode() * 31 + album.group.onTheWay.hashCode() * 17 + sort.key) * 31 + signals.hashCode()) * 31 + tripMarks.hashCode()) * 31 + tasteStamp.hashCode()
            val cached = cullCache[album.key]?.takeIf { it.first == hash }?.second
            val cull =
                cached
                    ?: Culling.trip(photos, signals, sort.strictness, sort.blur, sort.eyes, zone, tripMarks, taste = TasteTeacher.blend(learned, photos, signals))
                        .let { r -> TripCull.of(r.verdicts, signals, r.stacks, r.moments).copy(way = album.group.onTheWay) }
                        .let(::levelled)
            cullCache[album.key] = hash to cull
            album.key to cull
        }
    }

    /** Measures how level the leading photos are until the one in front has been measured itself. */
    private fun levelled(cull: TripCull): TripCull {
        val measured = HashSet<Long>()
        var c = cull
        while (true) {
            val lead = c.covers.take(Covers.MEASURED)
            if (lead.isEmpty() || lead[0].id in measured) return c
            measured += lead.map { it.id }
            c = c.copy(tilt = c.tilt + Levels.of(app, lead))
        }
    }

    /** Sorts photos that are in no trip, all together, by the same rules as a trip. */
    suspend fun sortLoose(photos: List<Photo>): List<Verdict> =
        if (photos.isEmpty()) emptyList()
        else
            lock.withLock {
                withContext(Dispatchers.Default) {
                    refreshSmarts(photos)
                    val signals = smartsFor(photos).toMutableMap().also { addLooks(photos, it, looksOf(photos)) }
                    val sort = SortSettings.read(app)
                    val marks = runCatching { BestEdits.read(app) }.getOrDefault(BestMarks())
                    val learned = runCatching { TasteTeacher.model(app) }.getOrNull()
                    Culling.trip(photos, signals, sort.strictness, sort.blur, sort.eyes, zone, marks, TasteTeacher.blend(learned, photos, signals)).verdicts
                }
            }

    /**
     * Loads model results for photos not read yet, and again for rows that changed since the last
     * look (new rows, REPLACE gap-fills, retags), found by the table's change stamp. Everything
     * else stays cached.
     */
    private fun refreshSmarts(photos: List<Photo>) = refreshSmarts(photos.mapTo(LinkedHashSet()) { it.id })

    private fun refreshSmarts(ids: Set<Long>) {
        runCatching {
            val smarts = SmartsStore(store)
            val stamp = smarts.stamp()
            val last = smartsStamp
            val stale = HashSet<Long>()
            if (last != null && stamp != last) {
                // Rows went away (files changed): read everything again rather than keep old scores.
                if (stamp.first < last.first) {
                    smartsCache.clear()
                    smartsTried.clear()
                } else stale += smarts.changedSince(last.second - 1)
            }
            // Also those nobody asks for now: the stamp moves on, so this is the only time they show as changed.
            smartsTried -= stale
            val want = ids.filter { it !in smartsTried }
            if (want.isNotEmpty()) {
                val head = AesHead.load(app)
                val taste = Taste.load(app)
                val loaded =
                    Smarts.signals(smarts.load(want)).mapValues { (_, s) ->
                        val e = s.embedding
                        val withHead = if (head == null || e == null) s else head.score(e).let { r -> s.copy(aes = r.aesthetic, comp = r.composition) }
                        if (taste == null || e == null) withHead else withHead.copy(taste = Taste.score(taste, e))
                    }
                want.forEach { id -> loaded[id]?.let { smartsCache[id] = it } ?: smartsCache.remove(id) }
                smartsTried += want
            }
            smartsStamp = stamp
        }
    }

    fun looksOf(photos: List<Photo>): Map<Long, LookRow> = runCatching { LookStore(store).load(photos.map { it.id }) }.getOrDefault(emptyMap())

    /** Only whole sets: a trip measured in part would rank by which photos were reached first. */
    private fun addLooks(photos: List<Photo>, signals: MutableMap<Long, PhotoSignals>, looks: Map<Long, LookRow>) {
        if (photos.count { it.id in looks } < photos.size * 0.95) return
        for (p in photos) {
            val look = looks[p.id]?.look ?: continue
            signals[p.id] = (signals[p.id] ?: PhotoSignals()).copy(look = look, subjectSharp = look.subjectSharp)
        }
    }

    /** What the photo viewer says about a photo. */
    suspend fun notes(photo: Photo): List<LookNote> =
        withContext(Dispatchers.IO) {
            runCatching {
                val row = LookStore(store).load(listOf(photo.id))[photo.id]
                val me = Faces.me(app)?.person?.id
                val faces = Faces.faceSignals(app, listOf(photo))[photo.id]
                val smart = Smarts.signals(SmartsStore(store).load(listOf(photo.id)))[photo.id]
                if (row == null && smart == null && faces == null) emptyList()
                else LookNotes.of(
                    (smart ?: PhotoSignals()).copy(faces = faces?.faces, faceList = faces?.boxes?.let { faceSigs(it, me) }),
                    row?.look,
                    row?.tilt,
                )
            }.getOrDefault(emptyList())
        }

    private fun smartsFor(photos: List<Photo>): Map<Long, PhotoSignals> {
        val out = HashMap<Long, PhotoSignals>(photos.size * 2)
        photos.forEach { p -> smartsCache[p.id]?.let { out[p.id] = it } }
        return out
    }

    /** What the taste is learned from, per photo id: also for photos that are no longer on the phone. */
    fun tasteFeatures(): (Long) -> FloatArray? {
        val culls = state.value.culls
        val ids = LearnedTaste.readAnswers(TasteTeacher.answersFile(app)).flatMap { listOf(it.winner, it.loser) }.toSet()
        refreshSmarts(ids)
        return { id -> (smartsCache[id] ?: culls.signalsOf(id))?.let { s -> LearnedTaste.features(s) } }
    }

    fun tasteDecisions(): List<LearnedTaste.Label> {
        val marks = runCatching { BestEdits.read(app) }.getOrDefault(BestMarks())
        val not = TasteTeacher.not(app)
        return state.value.albums.filter { it.group.kind == GroupKind.TRIP }.flatMap { TasteRounds.decisionLabels(it.photos, marks, not) }
    }

    /** People changed: every trip is sorted again. */
    fun forget() = cullCache.clear()
}
