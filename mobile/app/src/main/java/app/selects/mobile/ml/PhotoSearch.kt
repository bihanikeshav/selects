package app.selects.mobile.ml

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Photo embeddings packed for fast scoring: one signed byte per value plus one scale per photo,
 * a quarter of the memory of floats. Scores stay within about 0.002 of the float cosine.
 */
class PhotoIndex private constructor(val ids: LongArray, private val codes: ByteArray, private val scales: FloatArray, val dim: Int) {
    private val rows = HashMap<Long, Int>(ids.size * 2).apply { ids.forEachIndexed { r, id -> put(id, r) } }

    val size: Int
        get() = ids.size

    operator fun contains(id: Long): Boolean = id in rows

    /** Cosine with one photo, or null when it has no embedding. */
    fun cosine(id: Long, query: FloatArray): Float? = rows[id]?.let { cosine(it, query) }

    private fun cosine(row: Int, query: FloatArray): Float {
        val base = row * dim
        var s = 0f
        for (j in 0 until dim) s += codes[base + j] * query[j]
        return s * scales[row]
    }

    internal fun rowOf(id: Long): Int? = rows[id]

    internal fun cosineAt(row: Int, query: FloatArray): Float = cosine(row, query)

    class Builder(private val dim: Int, capacity: Int = 1024) {
        private var ids = LongArray(capacity)
        private var codes = ByteArray(capacity * dim)
        private var scales = FloatArray(capacity)
        private var count = 0

        /** Adds one unit-length embedding; others of the wrong size are skipped. */
        fun add(id: Long, vector: FloatArray): Builder {
            if (vector.size != dim) return this
            if (count == ids.size) grow()
            var max = 0f
            for (x in vector) max = maxOf(max, abs(x))
            val base = count * dim
            if (max > 0f) for (j in 0 until dim) codes[base + j] = (vector[j] / max * 127f).roundToInt().coerceIn(-127, 127).toByte()
            ids[count] = id
            scales[count] = max / 127f
            count++
            return this
        }

        private fun grow() {
            val n = ids.size * 2
            ids = ids.copyOf(n)
            codes = codes.copyOf(n * dim)
            scales = scales.copyOf(n)
        }

        fun build(): PhotoIndex = PhotoIndex(ids.copyOf(count), codes.copyOf(count * dim), scales.copyOf(count), dim)
    }

    companion object {
        fun of(rows: Map<Long, FloatArray>, dim: Int = 768): PhotoIndex =
            Builder(dim, rows.size.coerceAtLeast(1)).apply { rows.forEach { (id, v) -> add(id, v) } }.build()
    }
}

/** One text embedding photos are scored against; [offset] is added to its logit. */
class Probe(val vector: FloatArray, val offset: Float = 0f)

data class Hit(val id: Long, val score: Float)

/** What a typed query asks for: people and places to filter by, and the rest to look for in photos. */
data class ParsedQuery(val people: Set<Long>, val places: Set<String>, val content: String) {
    val filtered: Boolean
        get() = people.isNotEmpty() || places.isNotEmpty()
}

/**
 * Ranking for "find photos of ..." with SigLIP 2. A photo's score is the calibrated logit
 * LOGIT_SCALE * cos + LOGIT_BIAS (plus the probe's offset), best over the query's probes.
 *
 * Only photos at or above max([FLOOR], best - [MARGIN]) are shown, at most [LIMIT]. Calibrated on
 * the owner's 18,956 phone photos (scratchpad search/scripts): with the floor at -5, a query for
 * something absent (giraffe, zebra, ice hockey) returns nothing or one stray photo, and the band
 * just above it is still right (beaches on coasts, sunsets at dusk, snow on the Kazakhstan trip).
 * The margin keeps a query with strong matches tight: "pyramids" tops out near +2, and the 235
 * photos above -3 are all at Giza, where -5 would add 165 from Luxor and elsewhere. -5 is also
 * where the hand-calibrated tag boundaries sit (shifts of 3.5 to 6 in [SmartTags]).
 */
object PhotoSearch {
    const val FLOOR = -5f
    const val MARGIN = 5f
    const val LIMIT = 300

    /** Phrasings averaged into one query vector: the bare words, and the form SigLIP was tuned on. */
    fun texts(content: String): List<String> {
        val q = content.trim()
        if (q.isEmpty()) return emptyList()
        val lower = q.lowercase(Locale.ROOT)
        if (lower.startsWith("a photo of") || lower.startsWith("photo of") || lower.startsWith("a picture of")) return listOf(q)
        return listOf(q, "a photo of $q")
    }

    /** Mean of unit vectors, made unit length again. */
    fun average(vectors: List<FloatArray>): FloatArray {
        require(vectors.isNotEmpty())
        val out = FloatArray(vectors[0].size)
        vectors.forEach { v -> for (i in out.indices) out[i] += v[i] }
        var sum = 0.0
        for (x in out) sum += x * x
        if (sum > 0) {
            val inv = (1 / sqrt(sum)).toFloat()
            for (i in out.indices) out[i] *= inv
        }
        return out
    }

    /**
     * Photos matching [probes], best first. [within] limits the search to those photos (a person or
     * a place); null searches everything in [index].
     */
    fun rank(
        index: PhotoIndex,
        probes: List<Probe>,
        within: Collection<Long>? = null,
        limit: Int = LIMIT,
        floor: Float = FLOOR,
        margin: Float = MARGIN,
    ): List<Hit> {
        if (probes.isEmpty() || index.size == 0) return emptyList()
        val rows: IntArray =
            if (within == null) IntArray(index.size) { it } else within.mapNotNull { index.rowOf(it) }.distinct().toIntArray()
        if (rows.isEmpty()) return emptyList()
        val scores = FloatArray(rows.size) { Float.NEGATIVE_INFINITY }
        for (probe in probes) {
            for (k in rows.indices) {
                val z = SmartTags.LOGIT_SCALE * index.cosineAt(rows[k], probe.vector) + SmartTags.LOGIT_BIAS + probe.offset
                if (z > scores[k]) scores[k] = z
            }
        }
        val best = scores.max()
        val cut = maxOf(floor, best - margin)
        return rows.indices
            .filter { scores[it] >= cut }
            .sortedByDescending { scores[it] }
            .take(limit)
            .map { Hit(index.ids[rows[it]], scores[it]) }
    }

    /** Offset for a tag's own prompts, so the tag's calibrated boundary lands on [FLOOR]. */
    fun tagOffset(shift: Float): Float = shift + FLOOR

    private val TAG_WORDS: Map<String, String> =
        listOf(
                "people", "selfie", "group", "landscape", "city", "food", "document", "screen", "animal", "night", "receipt",
                "ticket", "menu", "sign", "qr", "map", "idcard", "whiteboard", "greeting", "meme", "poster", "silhouette",
                "bokeh", "macro", "pet", "art",
            )
            .associateWith { it } +
            mapOf(
                "screenshot" to "screen",
                "group photo" to "group",
                "qr code" to "qr",
                "id card" to "idcard",
                "long exposure" to "longexposure",
                "documents" to "document",
                "selfies" to "selfie",
                "screenshots" to "screen",
                "pets" to "pet",
                "animals" to "animal",
                "landscapes" to "landscape",
                "statue" to "art",
                "statues" to "art",
                "sculpture" to "art",
                "sculptures" to "art",
                "idol" to "art",
                "idols" to "art",
                "painting" to "art",
                "paintings" to "art",
            )

    /**
     * The [SmartTags] key a query names outright ("food", "selfies", "screenshots"), whose own
     * hand-tuned prompts then join the search. Null for anything else.
     */
    fun tagFor(content: String): String? {
        val q = words(content).joinToString(" ")
        if (q.isEmpty()) return null
        return TAG_WORDS[q] ?: TAG_WORDS[q.removeSuffix("s")]
    }

    /** Words that only frame a query ("photos of", "with", "in"); alone they are not worth searching. */
    private val FILLER =
        setOf(
            "a", "an", "the", "of", "with", "and", "in", "at", "on", "from", "my", "our", "s", "me",
            "photo", "photos", "pic", "pics", "picture", "pictures", "image", "images", "shot", "shots",
        )

    fun words(text: String): List<String> = WORD.findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()

    private val WORD = Regex("[\\p{L}\\p{N}]+")

    /**
     * Splits a query into people, places and content. [people] maps a lowercase name or first name
     * (and "me") to person ids; [places] are lowercase place names, one or more words. Longer
     * matches win ("new delhi" before "delhi"). Matching is on whole words, so typing "be" never
     * filters to "Bengaluru". What is left is the content query, empty when only filler is left.
     */
    fun parse(query: String, people: Map<String, Set<Long>>, places: Set<String>): ParsedQuery {
        val words = words(query)
        val used = BooleanArray(words.size)
        val who = LinkedHashSet<Long>()
        val where = LinkedHashSet<String>()
        for (n in minOf(4, words.size) downTo 1) {
            var i = 0
            while (i + n <= words.size) {
                if ((i until i + n).any { used[it] }) {
                    i++
                    continue
                }
                val span = words.subList(i, i + n).joinToString(" ")
                val person = people[span]
                val matched =
                    when {
                        person != null -> {
                            who += person
                            true
                        }
                        span in places -> {
                            where += span
                            true
                        }
                        else -> false
                    }
                if (matched) {
                    for (k in i until i + n) used[k] = true
                    i += n
                } else i++
            }
        }
        // Filler at the edges is what joined the names to the rest ("Asha at the beach").
        val rest = words.filterIndexed { i, _ -> !used[i] }.dropWhile { it in FILLER }.dropLastWhile { it in FILLER }
        return ParsedQuery(who, where, rest.joinToString(" "))
    }

    /** Lowercase lookup keys for one person: the full name and, when it has several words, the first. */
    fun nameKeys(name: String): List<String> {
        val w = words(name)
        if (w.isEmpty()) return emptyList()
        return listOfNotNull(w.joinToString(" "), w.first().takeIf { w.size > 1 })
    }
}
