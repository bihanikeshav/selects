package app.selects.mobile.faces

import app.selects.mobile.faces.FaceStore.Companion.CLEAR_FACE_PX
import app.selects.mobile.faces.FaceStore.Companion.MERGE_HINT

/**
 * Pairs of shown people who look like one person split in two (by angle, light, glasses or
 * years), most alike first: their average faces are at least [MERGE_HINT] alike, they never
 * appear in the same photo, and the owner has not said they are different.
 */
fun FaceStore.mergeSuggestions(limit: Int = 30): List<Triple<Long, Long, Float>> {
    val shown = people()
    if (shown.size < 2) return emptyList()
    val centroids = centroids()
    val ids = shown.map { it.id }.filter { it in centroids }
    val photos = HashMap<Long, HashSet<Long>>()
    inChunks(ids) { chunk ->
        readableDatabase.rawQuery("SELECT DISTINCT person_id,photo_id FROM faces WHERE person_id IN ($chunk)", null).use { c ->
            while (c.moveToNext()) photos.getOrPut(c.getLong(0)) { HashSet() } += c.getLong(1)
        }
    }
    val rejected = notSamePairs(readableDatabase)
    val named = shown.filter { it.named || it.isMe }.map { it.id }.toHashSet()
    val out = ArrayList<Triple<Long, Long, Float>>()
    for (i in ids.indices) for (j in i + 1 until ids.size) {
        val a = ids[i]
        val b = ids[j]
        val s = FaceClustering.dot(centroids.getValue(a), centroids.getValue(b))
        if (s < MERGE_HINT) continue
        if ((minOf(a, b) to maxOf(a, b)) in rejected) continue
        if (a in named && b in named) continue
        val pa = photos[a] ?: continue
        val pb = photos[b] ?: continue
        if (pa.any { it in pb }) continue
        out += Triple(a, b, s)
    }
    // And strays next to the person they resemble most: nowhere else could they be put together.
    strays(null).forEach { s -> s.likely.firstOrNull()?.takeIf { it.second >= MERGE_HINT }?.let { out += Triple(it.first, s.person.id, it.second) } }
    return out.sortedByDescending { it.third }.take(limit)
}

/** The strays clearly seen in [photoIds] (null: in any photo), those most like someone known first. */
fun FaceStore.strays(photoIds: Collection<Long>?): List<Stray> {
    val within = photoIds?.toHashSet()
    val shown = people().map { it.id }.toHashSet()
    val few = people(all = true).filter { it.id !in shown && !it.hidden && it.kind == null && it.faces in 1 until FaceClustering.MIN_FACES }.associateBy { it.id }
    if (few.isEmpty()) return emptyList()
    val faces = HashMap<Long, ArrayList<Face>>()
    inChunks(few.keys) { chunk ->
        readableDatabase.rawQuery("SELECT $faceColumns,embedding FROM faces WHERE embedding IS NOT NULL AND person_id IN ($chunk)", null).use { c ->
            while (c.moveToNext()) face(c, true).let { faces.getOrPut(it.personId!!) { ArrayList() } += it }
        }
    }
    val seen = faces.filterValues { list -> list.any { it.px >= CLEAR_FACE_PX && (within == null || it.photoId in within) } }
    if (seen.isEmpty()) return emptyList()
    val known = centroids().filterKeys { it in shown }
    // Who else is in the strays' photos: one person is never in a photo twice.
    val beside = HashMap<Long, HashSet<Long>>()
    inChunks(seen.values.flatten().map { it.photoId }.distinct()) { chunk ->
        readableDatabase.rawQuery("SELECT photo_id,person_id FROM faces WHERE person_id IS NOT NULL AND photo_id IN ($chunk)", null).use { c ->
            while (c.moveToNext()) beside.getOrPut(c.getLong(0)) { HashSet() } += c.getLong(1)
        }
    }
    val rejected = notSamePairs(readableDatabase)
    return seen
        .map { (id, list) ->
            val first = list.first().embedding!!
            val look = FaceClustering.unit(FloatArray(first.size) { i -> list.sumOf { it.embedding!![i].toDouble() }.toFloat() })
            val others = list.flatMapTo(HashSet()) { beside[it.photoId].orEmpty() }
            val likely =
                known.filter { (p, c) -> c.size == look.size && p !in others && (minOf(p, id) to maxOf(p, id)) !in rejected }
                    .map { (p, c) -> p to FaceClustering.dot(look, c) }
                    .sortedByDescending { it.second }
            Stray(few.getValue(id), list.map { it.photoId }.distinct().filter { within == null || it in within }, likely)
        }
        .sortedByDescending { it.likely.firstOrNull()?.second ?: -1f }
}

/**
 * Shown people who look like [personId], most alike first: used right after a merge, when the
 * merged face is clearer. Looser than [mergeSuggestions] because the owner picks from them.
 * People in the same photo as them, and pairs the owner called different, are left out.
 */
fun FaceStore.similarTo(personId: Long, limit: Int = 8, floor: Float = MERGE_HINT - 0.1f): List<Pair<Long, Float>> {
    val centroids = centroids()
    val target = centroids[personId] ?: return emptyList()
    val shown = people().map { it.id }.filter { it != personId && it in centroids }
    val mine = HashSet<Long>()
    readableDatabase.rawQuery("SELECT DISTINCT photo_id FROM faces WHERE person_id=?", arrayOf(personId.toString())).use { c ->
        while (c.moveToNext()) mine += c.getLong(0)
    }
    val rejected = HashSet<Long>()
    readableDatabase.rawQuery("SELECT a,b FROM not_same WHERE a=? OR b=?", arrayOf(personId.toString(), personId.toString())).use { c ->
        while (c.moveToNext()) rejected += if (c.getLong(0) == personId) c.getLong(1) else c.getLong(0)
    }
    val alike =
        shown.filter { it !in rejected }
            .map { it to FaceClustering.dot(target, centroids.getValue(it)) }
            .filter { it.second >= floor }
            .sortedByDescending { it.second }
    if (alike.isEmpty()) return emptyList()
    val together = HashSet<Long>()
    inChunks(alike.map { it.first }) { chunk ->
        readableDatabase.rawQuery("SELECT DISTINCT person_id,photo_id FROM faces WHERE person_id IN ($chunk)", null).use { c ->
            while (c.moveToNext()) if (c.getLong(1) in mine) together += c.getLong(0)
        }
    }
    return alike.filter { it.first !in together }.take(limit)
}

/**
 * Photos where everyone in them is someone the owner marked a stranger: at least one stranger,
 * nobody else they know, and no clear face that was never grouped (it may be someone seen once).
 */
fun FaceStore.strangerPhotos(): List<Long> =
    readableDatabase.longs(
        """SELECT f.photo_id FROM faces f LEFT JOIN people p ON p.id=f.person_id GROUP BY f.photo_id
        HAVING SUM(CASE WHEN p.kind='${Person.STRANGER}' THEN 1 ELSE 0 END) > 0
        AND SUM(CASE WHEN f.person_id IS NOT NULL AND (p.kind IS NULL OR p.kind<>'${Person.STRANGER}') THEN 1 ELSE 0 END) = 0
        AND SUM(CASE WHEN f.person_id IS NULL AND f.px >= $CLEAR_FACE_PX THEN 1 ELSE 0 END) = 0""",
    )
