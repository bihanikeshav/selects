package app.selects.mobile.faces

import android.database.Cursor
import app.selects.mobile.faces.FaceStore.Companion.BACKGROUND_PX
import app.selects.mobile.faces.FaceStore.Companion.CLEAR_FACE_PX
import app.selects.mobile.faces.FaceStore.Companion.NOT_THEM

/**
 * Photos of people in which none of [chosen] was found. In [Without.sure] every face is someone
 * else the owner can see on the People page (or hid, or called a stranger). One face that matched
 * nobody, or someone who looks like a chosen person, is enough for [Without.unsure], unless it
 * clearly looks like none of them, or is only a small face in the background that does not
 * resemble them either.
 */
fun FaceStore.without(chosen: Set<Long>): Without {
    if (chosen.isEmpty()) return Without(emptyList(), emptyList())
    val all = people(all = true).associateBy { it.id }
    val shown = people().map { it.id }.toHashSet()
    fun settled(p: Person?) = p != null && (p.named || p.isMe)
    // Two people the owner named are two people, however alike.
    val alike = chosen.flatMap { c -> similarTo(c, Int.MAX_VALUE).filterNot { settled(all[c]) && settled(all[it.first]) } }.mapTo(HashSet()) { it.first }
    val told = all.values.filter { it.hidden || it.kind != null || it.id in shown }.mapTo(HashSet()) { it.id }
    val others = surelyOthers(chosen, told)
    class Seen(var clear: Boolean = false, var chosen: Boolean = false, val doubts: ArrayList<Long> = ArrayList())
    val photos = LinkedHashMap<Long, Seen>()
    readableDatabase.rawQuery("SELECT photo_id,person_id,px,id FROM faces", null).use { c ->
        while (c.moveToNext()) {
            val id = if (c.isNull(1)) null else c.getLong(1)
            val person = id?.let(all::get)
            // A statue is nobody.
            if (person?.art == true) continue
            val seen = photos.getOrPut(c.getLong(0)) { Seen() }
            if (c.getInt(2) >= CLEAR_FACE_PX) seen.clear = true
            if (id != null && id in chosen) seen.chosen = true
            if (id in alike || (id !in told && c.getLong(3) !in others)) seen.doubts += c.getLong(3)
        }
    }
    // A sign, a statue, the back of a head: looking at it tells nobody more. A photo with nothing
    // else in doubt is neither sure nor worth a question, so it is in no list.
    val doubtful = photos.values.filter { !it.chosen }.flatMapTo(HashSet()) { it.doubts }
    val no = NotFace.get(context)
    val vain = if (doubtful.isEmpty()) emptySet() else clusterFaces().filter { it.id in doubtful && it.personId !in shown && no.of(it) < NotFace.LEAST }.mapTo(HashSet()) { it.id }
    val without = photos.entries.filter { (_, s) -> s.clear && !s.chosen && (s.doubts.isEmpty() || s.doubts.any { it !in vain }) }
    val (unsure, sure) = without.partition { it.value.doubts.isNotEmpty() }
    return Without(sure.map { it.key }, unsure.map { it.key }, unsure.flatMap { it.value.doubts })
}

/** Changes whenever the faces, the people or what the owner said about them change. */
fun FaceStore.state(): String {
    var sum = FaceWorker.CLUSTER_VERSION.toLong()
    fun add(sql: String) =
        readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) for (i in 0 until c.columnCount) {
                val v = when (c.getType(i)) { Cursor.FIELD_TYPE_NULL -> -7L; Cursor.FIELD_TYPE_INTEGER -> c.getLong(i); Cursor.FIELD_TYPE_BLOB -> c.getBlob(i).contentHashCode().toLong(); else -> c.getString(i).hashCode().toLong() }
                sum = sum * 1_000_003L + v
            }
            sum = sum * 31 + c.count
        }
    add("SELECT id,person_id,locked FROM faces ORDER BY id")
    add("SELECT face_id,person_id FROM not_them ORDER BY face_id,person_id")
    add("SELECT a,b FROM not_same ORDER BY a,b")
    add("SELECT id,number,is_me,hidden,kind,name IS NOT NULL,centroid FROM people ORDER BY id")
    return sum.toString()
}

/**
 * Of the faces without a person in [told]: those that are none of [chosen]. A clear face has to
 * be a good look at someone, unlike all of them ([NOT_THEM]). A small one in the background
 * ([CLEAR_FACE_PX]) only has to bear no likeness, since nobody can tell who it is; so does a blurred one that
 * is small beside somebody else in the photo ([BACKGROUND_PX]). Faces of one
 * unnamed person stand or fall together: when one of them resembles someone chosen, all do.
 */
private fun FaceStore.surelyOthers(chosen: Set<Long>, told: Set<Long>): Set<Long> {
    val looks = centroids().filterKeys { it in chosen }
    // Without knowing what a chosen person looks like, nothing is sure.
    if (looks.size < chosen.size) return emptySet()
    val faces = clusterFaces()
    val readable = FaceWorker.clusterInput(faces)
    val refused = refused()
    val likeness =
        faces.map { f ->
            looks.maxOf { (p, look) -> if ((f.id to p) in refused) -1f else if (look.size == f.embedding!!.size) FaceClustering.dot(look, f.embedding) else 1f }
        }
    val biggest = HashMap<Long, Int>()
    readableDatabase.rawQuery("SELECT photo_id,MAX(px) FROM faces GROUP BY photo_id", null).use { c -> while (c.moveToNext()) biggest[c.getLong(0)] = c.getInt(1) }
    fun behind(photo: Long, px: Int) = px < CLEAR_FACE_PX || (px < BACKGROUND_PX && px * 2 <= (biggest[photo] ?: 0))
    val most = HashMap<Long, Float>()
    faces.forEachIndexed { i, f -> f.personId?.let { most[it] = maxOf(most[it] ?: -1f, likeness[i]) } }
    val out = HashSet<Long>()
    faces.forEachIndexed { i, f ->
        if (f.personId != null && f.personId in told) return@forEachIndexed
        val toldNot = looks.keys.all { (f.id to it) in refused }
        if (toldNot || (maxOf(likeness[i], f.personId?.let(most::get) ?: -1f) < NOT_THEM && (readable[i].good || behind(f.photoId, f.px)))) out += f.id
    }
    val every = Everywhere(faces.filter { it.personId in chosen })
    if (chosen.all(every::wellKnown)) {
        val open = faces.filter { f -> f.id !in out && (f.personId == null || f.personId !in told) }
        val unlike = every.all(open) { f, like -> f.px < Everywhere.CLOSE_PX && like(chosen.filterTo(HashSet()) { (f.id to it) in refused }).all { it.alike < Everywhere.NOT_THEM } }
        // Here too, faces of one unnamed person stand or fall together.
        open.indices.groupBy { open[it].personId ?: -open[it].id }.values.forEach { same -> if (same.all { unlike[it] }) same.forEach { out += open[it].id } }
    }
    // Too small to have been looked at any closer.
    readableDatabase.rawQuery("SELECT id,photo_id,px FROM faces WHERE embedding IS NULL AND px<$BACKGROUND_PX", null).use { c ->
        while (c.moveToNext()) if (behind(c.getLong(1), c.getInt(2))) out += c.getLong(0)
    }
    return out
}
