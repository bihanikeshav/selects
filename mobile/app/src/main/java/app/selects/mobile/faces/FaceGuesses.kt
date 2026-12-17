package app.selects.mobile.faces

import app.selects.mobile.faces.FaceStore.Companion.CLEAR_FACE_PX
import app.selects.mobile.faces.FaceStore.Companion.NOBODY

/** Clear faces that belong to nobody on the People page: alone, or the few of someone seen once or twice. */
internal fun FaceStore.unplaced(): List<Face> {
    val all = people(all = true).associateBy { it.id }
    val shown = people().mapTo(HashSet()) { it.id }
    val faces = clusterFaces()
    val readable = FaceWorker.clusterInput(faces)
    return faces.filterIndexed { i, f ->
        val p = f.personId?.let(all::get)
        readable[i].usable && f.px >= CLEAR_FACE_PX && (p == null || (p.id !in shown && !p.hidden && p.kind == null))
    }
}

/** Photos with a face nobody could be found for: worth reading again from a sharper picture. */
internal fun FaceStore.unsurePhotos(): List<Long> {
    val all = people(all = true).associateBy { it.id }
    val shown = people().mapTo(HashSet()) { it.id }
    return clusterFaces().filter { f ->
        val p = f.personId?.let(all::get)
        p == null || (p.id !in shown && !p.hidden && p.kind == null)
    }.map { it.photoId }.distinct()
}

/**
 * Clear faces nobody got that are somewhat like somebody photographed within the hour, the likeliest first.
 * A face the owner said anything about is never asked about again.
 */
fun FaceStore.guesses(): List<FaceStore.Guess> {
    val times = taken()
    if (times.isEmpty()) return emptyList()
    val all = people(all = true).associateBy { it.id }
    val shown = people().mapTo(HashSet()) { it.id }
    val faces = clusterFaces()
    val told = refused().mapTo(HashSet()) { it.first }
    val here = present()
    val around = SameDay(FaceMatch.showing(faces.filter { it.personId in shown }), times)
    val no = NotFace.get(context)
    return faces
        .filter { f ->
            val p = f.personId?.let(all::get)
            !f.locked && f.px >= CLEAR_FACE_PX && f.id !in told && (p == null || (p.id !in shown && !p.hidden && p.kind == null)) && no.of(f) >= NotFace.LEAST
        }
        .mapNotNull { f -> around.moment(f, here[f.photoId].orEmpty())?.takeIf { it.alike >= SameDay.ASK && it.lead >= SameDay.ASK_LEAD }?.let { f to it } }
        .sortedByDescending { it.second.alike }
        // One person is in a photo once.
        .distinctBy { (f, g) -> f.photoId to g.person }
        .map { (f, g) -> FaceStore.Guess(f, g.person) }
}

/** A face [sameDay] may place: who it cannot be, and whom it is like from that day, if anyone. */
private data class Open(val face: Face, val not: Set<Long>, val day: SameDay.Guess?)

/**
 * Faces nobody got in the grouping that are clearly someone from the photos of that day
 * ([SameDay]) or from any other photo ([Everywhere]): face to person. What the owner said stays as it is, except for strangers: those
 * are often marked a page at a time, with somebody they know among them.
 */
internal fun FaceStore.sameDay(): Map<Long, Long> {
    val times = taken()
    if (times.isEmpty()) return emptyMap()
    val all = people(all = true).associateBy { it.id }
    val shown = people().mapTo(HashSet()) { it.id }
    val faces = clusterFaces()
    val readable = FaceWorker.clusterInput(faces)
    val refused = refused()
    val strangers = strangers()
    val known = FaceMatch.showing(faces.filter { it.personId in shown })
    val around = SameDay(known, times)
    val here = present()
    val open =
        faces.indices.mapNotNull { i ->
            val f = faces[i]
            val p = f.personId?.let(all::get)
            val stranger = p != null && p.id == strangers
            if ((f.id to NOBODY) in refused || (!stranger && (f.locked || (p != null && (p.id in shown || p.hidden || p.kind != null))))) return@mapNotNull null
            val not = here[f.photoId].orEmpty() + shown.filter { (f.id to it) in refused }
            val day = if (readable[i].usable) around.of(f, not)?.takeIf { it.alike >= SameDay.SURE && it.lead >= SameDay.SURE_LEAD } else null
            // What the owner called a stranger takes more than a loose likeness.
            Open(f, not, day ?: if (stranger) null else around.moment(f, not)?.takeIf { it.alike >= SameDay.MOMENT_SURE && it.lead >= SameDay.MOMENT_LEAD })
        }
    // Not clear from that day: another photo of theirs may show them just like this.
    val every = Everywhere(known)
    val ruled = open.associate { it.face.id to it.not }
    val found =
        open.mapNotNull { (f, _, day) -> day?.let { f to it } } +
            every.all(open.filter { it.day == null }.map { it.face }) { f, like ->
                val likes = like(ruled.getValue(f.id))
                val lead = Everywhere.lead(likes)
                likes.firstOrNull()?.takeIf { it.sure && it.alike >= Everywhere.SURE && lead >= Everywhere.SURE_LEAD }?.let { f to SameDay.Guess(it.person, it.alike, lead) }
            }.filterNotNull()
    val out = HashMap<Long, Long>()
    val no = NotFace.get(context)
    // One person is in a photo once: the face most like them.
    for ((f, guess) in found.sortedByDescending { it.second.alike }) if (!no.doubtful(f, guess.alike) && here.getOrPut(f.photoId) { HashSet() }.add(guess.person)) out[f.id] = guess.person
    return out
}

internal fun FaceStore.applySameDay() {
    val found = sameDay()
    if (found.isEmpty()) return
    val strangers = strangers()
    // Their place among the strangers was the owner's word, so it is locked.
    if (strangers != null) tx { found.keys.forEach { execSQL("UPDATE faces SET locked=0 WHERE id=? AND person_id=? AND NOT EXISTS(SELECT 1 FROM not_them WHERE face_id=faces.id AND person_id=$NOBODY)", arrayOf<Any>(it, strangers)) } }
    apply(ClusterResult(found, emptyList(), emptyList()))
}
