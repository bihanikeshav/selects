package app.selects.mobile.cleanup

import app.selects.mobile.util.UnionFind
import kotlin.math.abs
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.AlbumSource
import app.selects.mobile.gallery.AlbumSources
import app.selects.mobile.look.Look
import app.selects.mobile.look.LookNotes
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Selection

data class VisualSignature(val hash: String, val colors: String, val aspect: Double)

/** [why]: a short reason per photo, shown on it ("Ticket · travel 14 Mar"), when the pile has one. */
data class CleanupGroup(
    val kind: String,
    val keeper: Photo?,
    val candidates: List<Photo>,
    val why: Map<Long, String> = emptyMap(),
    /**
     * For a trip's extra takes: candidate id to the story (Best) photo it repeats, so the page can
     * stack each repeat behind the photo it repeats. That photo never goes.
     */
    val repeats: Map<Long, Photo> = emptyMap(),
)

object VisualFingerprint {
    fun create(width: Int, height: Int, pixels: IntArray): VisualSignature {
        require(width > 0 && height > 0 && pixels.size == width * height)
        fun pixel(x: Int, y: Int, w: Int, h: Int): Int =
            pixels[
                (y * height / h).coerceAtMost(height - 1) * width +
                    (x * width / w).coerceAtMost(width - 1)]
        fun luma(p: Int): Int =
            ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000
        var hash = 0L
        for (y in 0..7) for (x in 0..7) hash =
            (hash shl 1) or if (luma(pixel(x, y, 9, 8)) > luma(pixel(x + 1, y, 9, 8))) 1L else 0L
        val colors = buildString {
            for (y in 0..7) for (x in 0..7) append("%06x".format(pixel(x, y, 8, 8) and 0xffffff))
        }
        return VisualSignature(
            java.lang.Long.toUnsignedString(hash, 16),
            colors,
            width.toDouble() / height,
        )
    }
}

/**
 * Hamming-distance index. Near matches also need compatible color, aspect, and real image detail.
 */
internal class HashIndex {
    private data class Node(
        val hash: Long,
        val ids: MutableList<Long>,
        val children: MutableMap<Int, Node> = mutableMapOf(),
    )

    private var root: Node? = null

    fun add(hash: Long, id: Long) {
        var node = root
        if (node == null) {
            root = Node(hash, mutableListOf(id))
            return
        }
        while (node != null) {
            val distance = java.lang.Long.bitCount(node.hash xor hash)
            if (distance == 0) {
                node.ids.add(id)
                return
            }
            val next = node.children[distance]
            if (next == null) {
                node.children[distance] = Node(hash, mutableListOf(id))
                return
            }
            node = next
        }
    }

    fun matches(hash: Long, radius: Int): List<Long> {
        val result = mutableListOf<Long>()
        val stack = java.util.ArrayDeque<Node>()
        root?.let { stack.add(it) }
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            val d = java.lang.Long.bitCount(node.hash xor hash)
            if (d <= radius) result.addAll(node.ids)
            for ((edge, child) in node.children) if (edge in d - radius..d + radius)
                stack.add(child)
        }
        return result
    }
}

object Cleanup {
    const val EXACT = "Exact duplicates"
    const val SIMILAR = "Similar photos"
    /** Looks the same, but saved in another folder or long after: WhatsApp re-saves, edits. */
    const val RESAVED = "Saved again elsewhere"
    const val LOW_DETAIL = "Very low detail"
    const val EXPOSURE = "Too dark or bright"
    const val SCREENSHOTS = "Old screenshots"
    const val REJECTED = "Rejected by you"
    const val FORWARDS = "Forwards and memes"
    const val POSTERS = "Posters and ads"
    const val CHATS = "Chat screenshots"

    const val DONE = "Done their job"
    const val SENSITIVE = "IDs and cards"

    /**
     * From the text read in photos: information that has done its job (a past trip's tickets, old
     * codes, receipts, payment screenshots), and IDs and cards anyone holding the phone could read.
     * The other piles give these photos up, so an Aadhaar screenshot is never an "old screenshot".
     */
    fun notes(
        photos: List<Photo>,
        texts: Map<Long, String>,
        tagsOf: (Long) -> Map<String, Float>?,
        now: Long = System.currentTimeMillis(),
        protected: Set<Long> = emptySet(),
    ): List<CleanupGroup> {
        if (texts.isEmpty()) return emptyList()
        val done = ArrayList<Photo>()
        val sensitive = ArrayList<Photo>()
        val why = HashMap<Long, String>()
        for (p in photos) {
            if (p.source != "gallery" || p.decision == "keep" || p.id in protected) continue
            val text = texts[p.id] ?: continue
            val found = PhotoNotes.sensitive(text)
            if (found.isNotEmpty()) {
                sensitive += p
                why[p.id] = found.joinToString(", ")
            } else
                PhotoNotes.useful(text, tagsOf(p.id).orEmpty(), p.taken)?.takeIf { it.until < now }?.let {
                    done += p
                    why[p.id] = it.what + " · " + it.basis
                }
        }
        return listOfNotNull(
            done.takeIf { it.isNotEmpty() }?.let { CleanupGroup(DONE, null, it.sortedByDescending { p -> p.taken }, why) },
            sensitive.takeIf { it.isNotEmpty() }?.let { CleanupGroup(SENSITIVE, null, it.sortedByDescending { p -> p.taken }, why) },
        )
    }

    /** [groups] plus [notes], with the notes' photos taken out of every other pile. */
    fun withNotes(groups: List<CleanupGroup>, notes: List<CleanupGroup>): List<CleanupGroup> {
        if (notes.isEmpty()) return groups
        val claimed = notes.flatMap { it.candidates }.mapTo(HashSet()) { it.id }
        val rest = groups.mapNotNull { g -> g.candidates.filter { it.id !in claimed }.takeIf { it.isNotEmpty() }?.let { g.copy(candidates = it) } }
        return rest + notes
    }

    /** Photos of only people marked as strangers (from People, not from the Clean up scan). */
    const val STRANGERS = "Only strangers"
    private const val DAY = 86_400_000L

    /**
     * [tagsOf] gives a photo's content tags (people, night, screen...) when it has been read. It is
     * asked only for the few photos a rule is unsure about, so callers can read tags on demand.
     */
    fun suggestions(
        photos: List<Photo>,
        now: Long = System.currentTimeMillis(),
        tagsOf: (Long) -> Map<String, Float>? = { null },
        /** Never suggested: the phone's favourites, photos in a trip's Best, "never suggest this". */
        protected: Set<Long> = emptySet(),
        /** Focus and shake as measured, where it was. */
        looks: Map<Long, Look> = emptyMap(),
    ): List<CleanupGroup> {
        // Old picker/provider URIs can alias a MediaStore original. Conservatively protect matching
        // names
        // and sizes, rather than risk suggesting a previously kept photo through a second URI.
        val legacyKeeps = photos.filter { it.source != "gallery" && it.decision == "keep" }.groupBy { it.name }
        // Protected photos are shown as they are (allowedSelection keeps them safe); a legacy keep stays a keep.
        val original = if (protected.isEmpty()) emptyMap() else photos.filter { it.id in protected && it.decision != "keep" }.associateBy { it.id }
        val eligible =
            photos
                .filter { it.source == "gallery" && it.status == "ready" }
                .map { p ->
                    // A protected photo is treated as kept: it can stay as a set's keeper, never go.
                    if (
                        p.id in protected ||
                        legacyKeeps[p.name]?.any { it.bytes == 0L || it.bytes == p.bytes } == true
                    )
                        p.copy(decision = "keep")
                    else p
                }
                .sortedWith(
                    compareByDescending<Photo> { it.decision == "keep" }
                        // Samsung marks the best frame of a burst: it leads its set.
                        .thenByDescending { it.burstBest }
                        .thenByDescending { it.score ?: 0 }
                        .thenByDescending { it.bytes }
                        .thenBy { it.id }
                )
        // Each pile claims its photos in turn: the order decides which pile a photo is in.
        val result = mutableListOf<CleanupGroup>()
        val assigned = mutableSetOf<Long>()
        result += exactCopies(eligible, assigned)
        result += similarSets(eligible, assigned, tagsOf)
        // One moment, one set: anchors a few seconds apart that the fingerprint index kept apart.
        val merged = mergeMoments(result.toList())
        result.clear()
        result.addAll(merged)
        val keepers = result.mapNotNull { it.keeper?.id }.toSet()
        fun open(p: Photo) = p.id !in assigned && p.id !in keepers && p.decision != "keep"
        fun claim(group: CleanupGroup?) {
            if (group == null) return
            result.add(group)
            assigned.addAll(group.candidates.map { it.id })
        }
        claim(blurPile(eligible, ::open, looks, tagsOf))
        claim(blankPile(eligible, ::open))
        claim(screenshotPile(photos, ::open, protected, now))
        rejectedPile(eligible, ::open)?.let { result.add(it) }
        // Groups carry the photos as they are, not the protected stand-ins made above.
        if (original.isEmpty()) return result
        return result.map { g -> g.copy(keeper = g.keeper?.let { original[it.id] ?: it }, candidates = g.candidates.map { original[it.id] ?: it }) }
    }

    /** Byte-identical files: the first of each set stays. */
    private fun exactCopies(eligible: List<Photo>, assigned: MutableSet<Long>): List<CleanupGroup> {
        val result = ArrayList<CleanupGroup>()
        eligible
            .filter { it.sha != null }
            .groupBy { it.sha }
            .values
            .filter { it.size > 1 }
            .forEach { group ->
                val keeper = group.first()
                val extras = group.drop(1).filter { it.decision != "keep" }
                if (extras.isNotEmpty()) {
                    val where = keeper.album.ifBlank { "another folder" }
                    val why = extras.associate { it.id to if (it.albumId == keeper.albumId) "Identical file, also in $where" else "Identical file to the one in $where" }
                    result.add(CleanupGroup(EXACT, keeper, extras, why))
                    assigned.addAll(extras.map { it.id })
                }
            }
        return result
    }

    /** Lookalikes by fingerprint: retakes (same folder, within the hour) and photos saved again elsewhere. */
    private fun similarSets(eligible: List<Photo>, assigned: MutableSet<Long>, tagsOf: (Long) -> Map<String, Float>?): List<CleanupGroup> {
        val result = ArrayList<CleanupGroup>()
        val index = HashIndex()
        val anchors = mutableMapOf<Long, Photo>()
        val clusters = linkedMapOf<Long, MutableList<Photo>>()
        for (photo in
            eligible.filter {
                it.id !in assigned &&
                    !graphic(it) &&
                    (it.detail ?: 0.0) >= 0.0005 &&
                    it.visualHash != null &&
                    it.visual != null
            }) {
            val hash = photo.visualHash!!.toULongOrNull(16)?.toLong() ?: continue
            val keeper =
                index
                    .matches(hash, 5)
                    .asSequence()
                    .mapNotNull { anchors[it] }
                    .firstOrNull { similar(it, photo, tagsOf) }
            if (keeper != null && photo.decision != "keep") {
                clusters.getOrPut(keeper.id) { mutableListOf() }.add(photo)
                assigned.add(photo.id)
            } else {
                anchors[photo.id] = photo
                index.add(hash, photo.id)
            }
        }
        clusters.forEach { (id, extras) ->
            val keeper = anchors.getValue(id)
            // A burst or retake: same folder, within the hour.
            val (burst, elsewhere) =
                extras.partition {
                    it.albumId == keeper.albumId && abs(it.taken - keeper.taken) <= HOUR
                }
            if (burst.isNotEmpty()) result.add(CleanupGroup(SIMILAR, keeper, burst, burst.associate { it.id to retakeWhy(keeper, it) }))
            // "Saved twice" needs near-certain evidence; a lookalike that is not is left alone.
            val (resaves, unsure) = elsewhere.partition { resaved(keeper, it) }
            if (resaves.isNotEmpty()) result.add(CleanupGroup(RESAVED, keeper, resaves, resaves.associate { it.id to resavedWhy(keeper, it) }))
            assigned.removeAll(unsure.map { it.id }.toSet())
        }
        return result
    }

    /** Blurred or nearly empty camera photos. [open]: not yet in a pile, not a keeper, not kept. */
    private fun blurPile(eligible: List<Photo>, open: (Photo) -> Boolean, looks: Map<Long, Look>, tagsOf: (Long) -> Map<String, Float>?): CleanupGroup? {
        val blur =
            eligible.filter {
                open(it) &&
                    // A blurred face shows only in the measurements; a sharp subject is never blurred, however little else is there.
                    (looks[it.id]?.let { l -> LookNotes.blur(l) != null || (!l.subjectSharp && lowDetail(it)) } ?: lowDetail(it)) &&
                    // Received images (memes, forwards) are soft by nature, not camera blur.
                    AlbumSources.classify(it) == AlbumSource.PERSONAL &&
                    tagsOf(it.id).let { tags ->
                        // Not read yet: only frames with next to nothing in them (fog has a little).
                        if (looks[it.id]?.let { l -> l.mainFace != null && LookNotes.faceBlurred(l) } == true) true
                        else if (tags == null) (it.detail ?: 1.0) < 0.00004 else !smoothOnPurpose(it, tags)
                    }
            }
        if (blur.isEmpty()) return null
        // Detail against this library's own typical photo, so the number means something.
        val typical = typicalDetail(eligible)
        val why = blur.associate { it.id to (looks[it.id]?.let { l -> LookNotes.blur(l) } ?: lowDetailWhy(it.detail ?: 0.0, typical)) }
        return CleanupGroup(LOW_DETAIL, null, blur, why)
    }

    /**
     * Frames with nothing in them: pocket and lens-cap shots, or blank white. A dark photo
     * with anything lit in it (the moon, a stage, city lights) is a night photo, not a blank.
     */
    private fun blankPile(eligible: List<Photo>, open: (Photo) -> Boolean): CleanupGroup? {
        val exposure =
            eligible.filter {
                open(it) &&
                    AlbumSources.classify(it) == AlbumSource.PERSONAL &&
                    !graphic(it) &&
                    blank(it)
            }
        if (exposure.isEmpty()) return null
        val why = exposure.associate { p -> p.id to if ((luminance(p)?.max() ?: 0.0) < 12.0) "Almost all black" else "Almost all white" }
        return CleanupGroup(EXPOSURE, null, exposure, why)
    }

    /** Screenshots need no analysis: most are useful for a few days, then forgotten. */
    private fun screenshotPile(photos: List<Photo>, open: (Photo) -> Boolean, protected: Set<Long>, now: Long): CleanupGroup? {
        val screenshots =
            photos
                .filter {
                    it.source == "gallery" &&
                        open(it) &&
                        it.id !in protected &&
                        it.taken in 1 until now - 30 * DAY &&
                        AlbumSources.classify(it) == AlbumSource.SCREENSHOTS
                }
                .sortedBy { it.taken }
        if (screenshots.isEmpty()) return null
        val why = screenshots.associate { it.id to "Screenshot, %,d days old".format((now - it.taken) / DAY) }
        return CleanupGroup(SCREENSHOTS, null, screenshots, why)
    }

    private fun rejectedPile(eligible: List<Photo>, open: (Photo) -> Boolean): CleanupGroup? {
        val rejected = eligible.filter { it.decision == "reject" && open(it) }
        return if (rejected.isEmpty()) null else CleanupGroup(REJECTED, null, rejected, rejected.associate { it.id to "You marked this Reject" })
    }

    /** Two retake sets whose keepers are this close in time can be one moment (Selection's burst span). */
    internal const val MERGE_MS = 45_000L

    /**
     * Retake sets of one moment become one set. The fingerprint index only compares a photo with
     * anchors a few bits away, so one burst can come out as two or three small sets seconds apart.
     * Two sets join when their keepers are in the same folder, within [MERGE_MS], and are the same
     * shot by the burst test culling uses ([Selection.compatible], which also checks the people
     * with [signals]) or by this file's own similar-photo test, or share a Samsung burst id. Two
     * sets whose keepers were both kept by the owner stay apart. The merged set keeps the stronger
     * keeper (kept by you, the camera's pick, the likelier keeper, the sharper); the other keepers
     * become ordinary takes. Other kinds pass through untouched, in order.
     */
    fun mergeMoments(groups: List<CleanupGroup>, signals: (Long) -> PhotoSignals? = { null }): List<CleanupGroup> {
        val sets = groups.indices.filter { groups[it].kind == SIMILAR && groups[it].keeper != null }
        if (sets.size < 2) return groups
        val moments = UnionFind(groups.size)
        val byTime = sets.sortedBy { groups[it].keeper!!.taken }
        for ((n, i) in byTime.withIndex()) {
            val a = groups[i].keeper!!
            for (j in byTime.drop(n + 1)) {
                val b = groups[j].keeper!!
                if (b.taken - a.taken > MERGE_MS) break
                if (sameMoment(a, b, signals)) moments.join(j, i)
            }
        }
        val members = sets.groupBy { moments.root(it) }
        val inSets = sets.toHashSet()
        val out = ArrayList<CleanupGroup>()
        for (i in groups.indices) {
            if (i !in inSets || members[moments.root(i)]?.size == 1) {
                out += groups[i]
                continue
            }
            if (members.getValue(moments.root(i)).first() != i) continue
            val joined = members.getValue(moments.root(i)).map { groups[it] }
            val keeper =
                joined.map { it.keeper!! }.sortedWith(
                    compareByDescending<Photo> { it.decision == "keep" }
                        .thenByDescending { it.burstBest }
                        .thenByDescending { keeperLikeness(it, signals(it.id)) ?: Double.NEGATIVE_INFINITY }
                        .thenByDescending { it.detail ?: 0.0 }
                        .thenBy { it.taken }
                        .thenBy { it.id }
                ).first()
            val others = joined.flatMap { listOf(it.keeper!!) + it.candidates }.distinctBy { it.id }.filter { it.id != keeper.id }.sortedWith(Photo.BY_TIME)
            out += CleanupGroup(SIMILAR, keeper, others, others.associate { it.id to retakeWhy(keeper, it) })
        }
        return out
    }

    /**
     * [groups] with the bursts and retakes a trip's page finds added to the sets found by
     * fingerprint, which alone miss a shot retaken with the camera a little moved. One set per
     * moment: sets that share a photo become one. Only the owner's own camera folders are looked at.
     * A [protected] photo can be what a set keeps, and never goes.
     */
    fun withBursts(groups: List<CleanupGroup>, photos: List<Photo>, signals: Map<Long, PhotoSignals>, protected: Set<Long> = emptySet()): List<CleanupGroup> {
        // Copies of a file are in their own piles.
        val copies = groups.filter { it.kind == EXACT || it.kind == RESAVED }.flatMapTo(HashSet()) { g -> g.candidates.map { it.id } }
        val found =
            photos
                .filter { it.source == "gallery" && it.status == "ready" && it.id !in copies && it.decision != "reject" && AlbumSources.camera(it) }
                .groupBy { it.albumId }
                .values
                .flatMap { folder -> Selection.groups(folder.sortedWith(Photo.BY_TIME), signals).filter { it.size >= 2 } }
        val (sets, others) = groups.partition { it.kind == SIMILAR && it.keeper != null }
        val all = (sets.map { listOf(it.keeper!!) + it.candidates } + found).map { set -> set.map { if (it.id in protected) it.copy(decision = "keep") else it } }
        // Joined by the photos they share.
        val shared = UnionFind(all.size)
        val home = HashMap<Long, Int>()
        all.forEachIndexed { i, set -> set.forEach { p -> home.put(p.id, i)?.let { shared.join(it, i) } } }
        val joined =
            all.indices.groupBy(shared::root).values.mapNotNull { members ->
                val takes = members.flatMap { all[it] }.sortedByDescending { it.decision == "keep" }.distinctBy { it.id }
                val keeper =
                    takes.sortedWith(
                        compareByDescending<Photo> { it.decision == "keep" }
                            // What the owner rejected is never what a set keeps.
                            .thenBy { it.decision == "reject" }
                            .thenByDescending { it.burstBest }
                            .thenByDescending { keeperLikeness(it, signals[it.id]) ?: Double.NEGATIVE_INFINITY }
                            .thenByDescending { it.detail ?: 0.0 }
                            .thenBy { it.taken }
                            .thenBy { it.id }
                    ).first()
                val rest = takes.filter { it.id != keeper.id && it.decision != "keep" }.sortedWith(Photo.BY_TIME)
                if (rest.isEmpty()) null else CleanupGroup(SIMILAR, keeper, rest, rest.associate { it.id to retakeWhy(keeper, it) })
            }
        // A photo in a set is judged there, next to its other takes, and not as a soft or dark one too.
        val taken = joined.flatMapTo(HashSet()) { g -> g.candidates.map { it.id } + g.keeper!!.id }
        return joined + others.mapNotNull { g -> if (g.keeper != null) g else g.candidates.filter { it.id !in taken }.takeIf { it.isNotEmpty() }?.let { g.copy(candidates = it) } }
    }

    private fun sameMoment(a: Photo, b: Photo, signals: (Long) -> PhotoSignals?): Boolean {
        if (a.albumId != b.albumId || abs(a.taken - b.taken) > MERGE_MS || a.taken <= 0 || b.taken <= 0) return false
        if (a.decision == "keep" && b.decision == "keep") return false
        if (a.burstId != null && a.burstId == b.burstId) return true
        val sa = signals(a.id)
        val sb = signals(b.id)
        if (!Selection.samePeople(sa, sb)) return false
        return Selection.compatible(a, b, sa, sb) || similar(a, b)
    }

    private const val HOUR = 3_600_000L

    /**
     * "2 s later": short enough for two caption lines under a third-width tile. Why the keeper
     * stays is said once, on the keeper ([keeperReasons]), not repeated under every other photo.
     */
    internal fun retakeWhy(keeper: Photo, p: Photo): String {
        val gap = if (keeper.taken > 0 && p.taken > 0) abs(p.taken - keeper.taken) else -1L
        return when {
            gap < 0 -> "Same shot"
            gap < 1_000 -> "Same second"
            else -> span(gap) + if (p.taken > keeper.taken) " later" else " earlier"
        }
    }

    /** "Also in Camera · 3 months later". */
    internal fun resavedWhy(keeper: Photo, p: Photo): String {
        val where = keeper.album.ifBlank { "another folder" }
        val gap = abs(p.taken - keeper.taken)
        val time = if (keeper.taken <= 0 || p.taken <= 0 || gap < DAY) "" else " · " + span(gap) + if (p.taken > keeper.taken) " later" else " earlier"
        return "Also in $where$time"
    }

    private fun span(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            s < 86_400 -> "${s / 3600} h"
            s < 60 * 86_400 -> "${s / 86_400} days"
            s < 730 * 86_400 -> "${s / (30 * 86_400)} months"
            else -> "${s / (365 * 86_400)} years"
        }
    }

    /**
     * A re-save (WhatsApp, a download, an export) is the same pixels saved again, so it must be the
     * same shape, nearly the same fingerprint, and, when saved long after, nearly the same colours.
     * A lookalike that is only similar (the same view on another day) is not one.
     */
    internal fun resaved(keeper: Photo, p: Photo): Boolean {
        if (keeper.aspect <= 0 || p.aspect <= 0 || abs(keeper.aspect - p.aspect) / keeper.aspect > 0.01) return false
        if ((hashDistance(keeper, p) ?: 64) > 2) return false
        if (keeper.taken <= 0 || p.taken <= 0 || abs(p.taken - keeper.taken) > HOUR) {
            val error = colorError(keeper, p) ?: return false
            if (error >= 0.0015) return false
        }
        return true
    }

    private fun lowDetail(p: Photo) = p.detail != null && p.detail < 0.00015 && (p.clipped ?: 1.0) < 0.4

    /** The median detail of the library's own camera photos: what "typical" means here. */
    internal fun typicalDetail(photos: List<Photo>): Double {
        val values = photos.mapNotNull { p -> p.detail?.takeIf { it > 0 && AlbumSources.classify(p) == AlbumSource.PERSONAL } }.sorted()
        return if (values.isEmpty()) 0.002 else values[values.size / 2]
    }

    /** "4% detail" (of a typical photo here; the page title already says low detail). */
    internal fun lowDetailWhy(detail: Double, typical: Double): String {
        val pct = if (typical > 0) detail / typical * 100 else 0.0
        return if (pct < 1) "Under 1% detail" else "%d%% detail".format(pct.toInt())
    }

    /**
     * Why the kept photo of a set is the one kept: "Camera's pick", "Eyes open", "Sharpest". Face
     * and eye readings come from [signals] when the photo has been read.
     */
    fun keeperReasons(keeper: Photo, others: List<Photo>, signals: (Long) -> PhotoSignals? = { null }): List<String> {
        val out = ArrayList<String>()
        if (keeper.decision == "keep") out += "You kept this"
        if (keeper.burstBest) out += "Camera's pick"
        val ks = signals(keeper.id)
        if (ks != null && (ks.faces ?: 0) > 0 && ks.eyesClosed == 0 && others.any { (signals(it.id)?.eyesClosed ?: 0) > 0 }) out += "Eyes open"
        val kd = keeper.detail
        if (kd != null && others.isNotEmpty() && others.all { (it.detail ?: 0.0) < kd }) out += "Sharpest"
        val ksc = keeper.score
        if (ksc != null && others.isNotEmpty() && others.all { (it.score ?: -1) < ksc }) out += "Highest rated"
        if (out.isEmpty()) out += "Best overall"
        return out.take(3)
    }

    /** How much a photo looks like one worth keeping, or null with nothing to go on. */
    internal fun keeperLikeness(p: Photo, s: PhotoSignals?): Double? {
        if (p.score == null && s == null && !p.burstBest) return null
        var v = (p.score ?: 50).toDouble()
        s?.aes?.let { v += it * 10 }
        if ((s?.faces ?: 0) > 0) v += 15
        if (s?.hasMe == true) v += 10
        if ((s?.eyesClosed ?: 0) > 0) v -= 10
        if (p.burstBest) v += 10
        return v
    }

    /**
     * The regret check: of the photos about to be cleared, the [n] that look most like keepers
     * (score, aesthetics, people in them), so the owner looks at those once more before they go.
     */
    fun regretPicks(selected: List<Photo>, n: Int = 6, signals: (Long) -> PhotoSignals? = { null }): List<Photo> =
        selected
            .mapNotNull { p -> keeperLikeness(p, signals(p.id))?.let { p to it } }
            .sortedWith(compareByDescending<Pair<Photo, Double>> { it.second }.thenBy { it.first.id })
            .take(n)
            .map { it.first }

    /**
     * Junk that arrives from elsewhere, read from the image tags: forwards and memes, posters and
     * ads, chat screenshots. Never from camera or personal folders. Calibrated on the owner's own
     * WhatsApp images (Oct 2026): nothing worth keeping landed in a pile in 2,178 labelled images.
     */
    fun junk(photos: List<Photo>, tags: Map<Long, Map<String, Float>>, protected: Set<Long> = emptySet()): List<CleanupGroup> {
        val forwards = ArrayList<Photo>()
        val posters = ArrayList<Photo>()
        val chats = ArrayList<Photo>()
        for (photo in photos) {
            if (photo.source != "gallery" || photo.decision == "keep" || photo.id in protected) continue
            val t = tags[photo.id] ?: continue
            val source = AlbumSources.classify(photo)
            if (source == AlbumSource.PERSONAL) continue
            // Phone-screen shapes are screenshots, which the meme and poster prompts also like.
            val phoneShaped = photo.aspect in 0.40..0.50 || photo.aspect in 2.0..2.5
            val person = maxOf(t["people"] ?: 0f, t["selfie"] ?: 0f, t["group"] ?: 0f) >= 0.8f
            fun on(key: String) = (t[key] ?: 0f) >= 0.5f
            when {
                (on("greeting") || on("meme")) && !phoneShaped && !person -> forwards += photo
                on("poster") && !phoneShaped -> posters += photo
                on("chatshot") && !person && (source == AlbumSource.MESSAGING || source == AlbumSource.SOCIAL) -> chats += photo
            }
        }
        fun why(list: List<Photo>, what: String) = list.associate { p -> p.id to listOf(what, p.album).filter { it.isNotBlank() }.joinToString(" · ") }
        return listOfNotNull(
            forwards.takeIf { it.isNotEmpty() }?.let { CleanupGroup(FORWARDS, null, it.sortedByDescending { p -> p.taken }, why(it, "Looks like a forward")) },
            posters.takeIf { it.isNotEmpty() }?.let { CleanupGroup(POSTERS, null, it.sortedByDescending { p -> p.taken }, why(it, "Looks like a poster or ad")) },
            chats.takeIf { it.isNotEmpty() }?.let { CleanupGroup(CHATS, null, it.sortedByDescending { p -> p.taken }, why(it, "Chat screenshot")) },
        )
    }

    /** Content where a soft, low-detail picture is the point: faces, animals, art, fog, the moon. */
    internal fun smoothOnPurpose(photo: Photo, tags: Map<String, Float>?): Boolean {
        if (tags == null) return false
        fun t(key: String) = tags[key] ?: 0f
        if (t("accidental") >= 0.5f) return false
        if (t("people") >= 0.5f || t("selfie") >= 0.5f || t("animal") >= 0.7f || t("art") >= 0.5f) return true
        // Fog and haze: a landscape with a little detail; an empty grey sky has almost none.
        if (t("landscape") >= 0.5f && (photo.detail ?: 0.0) >= 0.00006) return true
        return t("night") >= 0.7f && t("accidental") < 0.1f
    }

    /** Nothing in frame: even its brightest patch is near black, or it is flat white. */
    internal fun blank(photo: Photo): Boolean {
        val cells = luminance(photo) ?: return false
        return cells.max() < 12.0 || (cells.min() >= 230.0 && (photo.detail ?: 1.0) < 0.002)
    }

    /** Brightness (0-255) of each cell of the 8x8 colour grid. */
    internal fun luminance(photo: Photo): DoubleArray? {
        val v = photo.visual ?: return null
        if (v.length != 384) return null
        val out = DoubleArray(64)
        for (i in 0 until 64) {
            val r = byteAt(v, i * 6)
            val g = byteAt(v, i * 6 + 2)
            val b = byteAt(v, i * 6 + 4)
            if (r < 0 || g < 0 || b < 0) return null
            out[i] = 0.3 * r + 0.59 * g + 0.11 * b
        }
        return out
    }

    /** Text on screens and paper: same layout, different words. Only exact copies count. */
    private val textual = listOf("screen", "chatshot", "payment", "receipt", "ticket", "document", "idcard", "qr", "map", "menu", "whiteboard")

    private val copySuffix = Regex("(\\s*\\(\\d+\\)|-\\d{2})$")

    /** The edit or RAW twin of one shot: the same file name, from an editor or as another format. */
    internal fun version(a: Photo, b: Photo): Boolean {
        fun stem(p: Photo) = p.name.substringBeforeLast('.').lowercase().replace(copySuffix, "")
        fun ext(p: Photo) = p.name.substringAfterLast('.').lowercase().let { if (it == "jpeg") "jpg" else it }
        val x = stem(a)
        val y = stem(b)
        if (x.length < 8 || y.length < 8 || !(x.startsWith(y) || y.startsWith(x))) return false
        return ext(a) != ext(b) || editor(a) || editor(b)
    }

    private fun editor(p: Photo): Boolean {
        val where = (p.relativePath + " " + p.album).lowercase()
        return listOf("lightroom", "snapseed", "expert raw", "/raw/", "enhance", "photoshop", "picsart", "vsco", "editor", "edited").any { it in where }
    }

    private fun similar(a: Photo, b: Photo, tagsOf: (Long) -> Map<String, Float>? = { null }): Boolean {
        if (a.sha != null && a.sha == b.sha) return false // Already represented by the exact group.
        if (a.aspect <= 0 || b.aspect <= 0 || abs(a.aspect - b.aspect) / a.aspect > 0.03)
            return false
        val error = colorError(a, b) ?: return false
        if (error >= 0.009) return false
        if (version(a, b)) return false
        // The colour grid cannot read text, and dark frames all look alike to it.
        val la = luminance(a)
        val lb = luminance(b)
        if (la != null && lb != null) {
            if (la.average() < 35 && lb.average() < 35) return false
            val sa = spread(la)
            val sb = spread(lb)
            if (maxOf(sa, sb) > 10 && abs(sa - sb) / maxOf(sa, sb) > 0.3) return false
        }
        if (listOf(a, b).any { p -> tagsOf(p.id)?.let { t -> textual.any { (t[it] ?: 0f) >= 0.5f } } == true }) return false
        // Mostly flat white or black images (documents, memes) leave the fingerprint little to
        // compare, so they must match almost exactly.
        if (maxOf(a.clipped ?: 0.0, b.clipped ?: 0.0) > 0.5)
            return error < 0.001 && (hashDistance(a, b) ?: 64) <= 1
        // Chats repeat templates (greetings, posters) with different text. A real re-forward
        // of the same image is nearly identical.
        val chat = setOf(AlbumSource.MESSAGING, AlbumSource.SOCIAL)
        if (AlbumSources.classify(a) in chat && AlbumSources.classify(b) in chat)
            return error < 0.002 && (hashDistance(a, b) ?: 64) <= 1
        return error < 0.009
    }

    /**
     * Screenshots, app graphics and screen-shaped images. At fingerprint resolution every chat
     * or app screen looks alike, so these are only ever matched as exact copies.
     */
    fun graphic(photo: Photo): Boolean {
        val name = photo.name.lowercase()
        return AlbumSources.classify(photo) == AlbumSource.SCREENSHOTS ||
            name.endsWith(".png") ||
            name.endsWith(".gif") ||
            name.endsWith(".webp") ||
            (photo.aspect in 0.01..0.5) ||
            photo.aspect >= 2.6 && name.startsWith("screenshot")
    }

    /** Mean squared difference of the 8x8 colour grids, 0 (same) to 1. */
    internal fun colorError(a: Photo, b: Photo): Double? {
        val x = a.visual ?: return null
        val y = b.visual ?: return null
        if (x.length != 384 || y.length != 384) return null
        var error = 0.0
        // Read the hex pairs in place: this runs for every candidate pair on the whole library.
        for (i in x.indices step 2) {
            val p = byteAt(x, i)
            val q = byteAt(y, i)
            if (p < 0 || q < 0) return null
            val d = p - q
            error += d * d
        }
        return error / (192 * 255.0 * 255.0)
    }

    private fun spread(cells: DoubleArray): Double {
        val mean = cells.average()
        return kotlin.math.sqrt(cells.sumOf { (it - mean) * (it - mean) } / cells.size)
    }

    /** The byte written as two hex digits at [i], or -1 when they are not hex. */
    private fun byteAt(s: String, i: Int): Int {
        val hi = Character.digit(s[i], 16)
        val lo = Character.digit(s[i + 1], 16)
        return if (hi < 0 || lo < 0) -1 else hi * 16 + lo
    }

    internal fun hashDistance(a: Photo, b: Photo): Int? {
        val x = a.visualHash?.toULongOrNull(16)?.toLong() ?: return null
        val y = b.visualHash?.toULongOrNull(16)?.toLong() ?: return null
        return java.lang.Long.bitCount(x xor y)
    }

    /**
     * What may actually go of [selected]: never a kept or [protected] photo, and never a whole set.
     * A set's keeper goes only when the owner chose another photo of the set to keep instead.
     */
    fun allowedSelection(groups: List<CleanupGroup>, selected: Set<Long>, protected: Set<Long> = emptySet()): List<Photo> {
        fun can(p: Photo) = p.id in selected && p.id !in protected && p.decision != "keep" && p.source == "gallery"
        val going = LinkedHashMap<Long, Photo>()
        for (g in groups) for (p in listOfNotNull(g.keeper) + g.candidates) if (can(p)) going[p.id] = p
        // Every set keeps at least one photo: its keeper, unless the owner kept another one of it.
        for (g in groups) {
            val keeper = g.keeper ?: continue
            val members = listOf(keeper) + g.candidates
            if (members.all { it.id in going }) going.remove(keeper.id)
        }
        // A keeper nobody chose to give up stays, wherever else it shows up.
        val stays = groups.mapNotNull { it.keeper }.filter { it.id !in selected }.map { it.id }.toSet()
        return going.values.filter { it.id !in stays }.distinctBy { it.uri }
    }
}
