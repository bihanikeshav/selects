package app.selects.mobile.cleanup

import android.content.Context
import app.selects.mobile.db.Photo

/**
 * Photos the owner told Clean up to leave alone ("keep photos like this"), and the example each
 * choice was made from. Separate from a photo's keep/reject decision, which feeds the trips: sparing
 * a drawing from Clean up does not make it a trip pick.
 */
object CleanupSpared {
    /** A later photo this close to a kept example (cosine of image embeddings) stays out too. */
    const val LIKE = 0.8f

    /**
     * [ids] and [shas]: photos never to suggest again (a file's content hash still matches after
     * the photo is re-indexed under a new id). [examples]: "keep photos like this" choices.
     */
    data class Spared(val ids: Set<Long>, val examples: Map<String, Set<Long>>, val shas: Set<String> = emptySet()) {
        val exampleIds: Set<Long>
            get() = examples.values.flatten().toSet()

        fun has(p: Photo) = p.id in ids || (p.sha != null && p.sha in shas)
    }

    /** Of [photos], the ones never to suggest. */
    fun protectedIn(spared: Spared, photos: List<Photo>): List<Photo> = if (spared.ids.isEmpty() && spared.shas.isEmpty()) emptyList() else photos.filter { spared.has(it) }

    private fun prefs(context: Context) = context.getSharedPreferences("cleanup_spared", Context.MODE_PRIVATE)

    fun read(context: Context): Spared {
        val p = prefs(context)
        val ids = p.getStringSet("ids", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
        val examples =
            p.getStringSet("examples", emptySet()).orEmpty()
                .mapNotNull { e -> e.substringAfterLast('|').toLongOrNull()?.let { e.substringBeforeLast('|') to it } }
                .groupBy({ it.first }, { it.second })
                .mapValues { it.value.toSet() }
        return Spared(ids, examples, p.getStringSet("shas", emptySet()).orEmpty().toSet())
    }

    /** "Never suggest this": remembered by id and by content, until the owner takes it back. */
    @Synchronized
    fun protect(context: Context, photos: Collection<Photo>) {
        if (photos.isEmpty()) return
        val p = prefs(context)
        val ids = p.getStringSet("ids", emptySet()).orEmpty() + photos.map { it.id.toString() }
        val shas = p.getStringSet("shas", emptySet()).orEmpty() + photos.mapNotNull { it.sha }
        p.edit().putStringSet("ids", ids).putStringSet("shas", shas).apply()
    }

    /** Takes photos off the never-suggest list, and any "photos like this" example they were. */
    @Synchronized
    fun unprotect(context: Context, photos: Collection<Photo>) {
        if (photos.isEmpty()) return
        val p = prefs(context)
        val gone = photos.map { it.id.toString() }.toSet()
        val hashes = photos.mapNotNull { it.sha }.toSet()
        val ids = p.getStringSet("ids", emptySet()).orEmpty() - gone
        val shas = p.getStringSet("shas", emptySet()).orEmpty() - hashes
        val examples = p.getStringSet("examples", emptySet()).orEmpty().filterNot { it.substringAfterLast('|') in gone }.toSet()
        p.edit().putStringSet("ids", ids).putStringSet("shas", shas).putStringSet("examples", examples).apply()
    }

    fun add(context: Context, kind: String, example: Long, ids: Set<Long>) {
        val p = prefs(context)
        val all = p.getStringSet("ids", emptySet()).orEmpty() + ids.map { it.toString() } + example.toString()
        val examples = p.getStringSet("examples", emptySet()).orEmpty() + "$kind|$example"
        p.edit().putStringSet("ids", all).putStringSet("examples", examples).apply()
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in 0 until minOf(a.size, b.size)) dot += a[i] * b[i]
        return dot
    }

    /** The photos of [pile] ordered by how much they look like [example] (unit embeddings). */
    fun like(example: FloatArray, pile: List<Photo>, embeddings: Map<Long, FloatArray>): List<Pair<Photo, Float>> =
        pile.mapNotNull { p -> embeddings[p.id]?.let { p to cosine(example, it) } }.sortedByDescending { it.second }

    /**
     * [groups] without spared photos, and without photos that look like an example kept from the
     * same pile. [embeddings] needs the pile photos' and the examples' unit vectors.
     */
    fun apply(groups: List<CleanupGroup>, spared: Spared, embeddings: Map<Long, FloatArray>): List<CleanupGroup> {
        if (spared.ids.isEmpty() && spared.shas.isEmpty()) return groups
        return groups.mapNotNull { g ->
            // Likeness counts only within the pile the example was kept from.
            val examples = if (g.keeper != null) emptyList() else spared.examples[g.kind].orEmpty().mapNotNull { embeddings[it] }
            fun like(p: Photo) = embeddings[p.id]?.let { e -> examples.any { cosine(it, e) >= LIKE } } == true
            // Only what would go is spared; a set's kept photo stays its kept photo.
            g.candidates.filter { !spared.has(it) && !like(it) }.takeIf { it.isNotEmpty() }?.let { g.copy(candidates = it) }
        }
    }
}
