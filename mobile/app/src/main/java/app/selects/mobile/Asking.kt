package app.selects.mobile

import app.selects.mobile.faces.Face

/**
 * A face nobody matched, or the two of someone seen twice: [face] is the clearest, [ids] are all of
 * them. [likely] are the people it resembles, most alike first.
 */
data class NamelessCard(val ids: List<Long>, val face: Face, val photo: Photo, val photoIds: Set<Long>, val likely: List<Pair<Long, Float>>) {
    val id: Long
        get() = ids.first()

    val photos: Int
        get() = photoIds.size
}

/**
 * Which faces to ask about next. Faces that look like the same person are asked about together, so
 * one tap settles a dozen; a face the owner said is not them goes on to the next likeliest person.
 */
data class Asking(
    val answered: Set<Long> = emptySet(),
    val skipped: Set<Long> = emptySet(),
    /** (face, person) pairs the owner said no to. */
    val declined: Set<Pair<Long, Long>> = emptySet(),
    /** (photo, person) pairs answered: they are not asked about a second time in one photo. */
    val placed: Set<Pair<Long, Long>> = emptySet(),
    /** How many faces got a name since the faces were last looked at. */
    val named: Int = 0,
) {
    /** A page of questions: "is this [person]?", or (null) "do you know anyone here?". */
    data class Step(val person: Long?, val faces: List<NamelessCard>, val ticked: Set<Long>, val left: Int)

    fun next(all: List<NamelessCard>, people: Set<Long>): Step? {
        val open = all.filter { n -> n.ids.none { it in answered || it in skipped } }
        if (open.isEmpty()) return null
        fun guess(n: NamelessCard) = n.likely.firstOrNull { (p, s) -> s >= ASK && p in people && n.ids.none { (it to p) in declined } && n.photoIds.none { (it to p) in placed } }
        val by = open.mapNotNull { n -> guess(n)?.let { n to it } }.groupBy({ it.second.first }, { it.first to it.second.second })
        val (person, some) = by.entries.maxByOrNull { it.value.size } ?: return Step(null, open.sortedWith(CLEAREST).take(PAGE), emptySet(), open.size)
        // One person is in a photo once: of two faces in it, only the likelier is asked about.
        val seen = HashSet<Long>()
        val page = some.sortedByDescending { it.second }.filter { (n, _) -> n.photoIds.none { it in seen }.also { if (it) seen += n.photoIds } }.take(PAGE)
        return Step(person, page.map { it.first }, page.filter { it.second >= TICK }.mapTo(HashSet()) { it.first.id }, open.size)
    }

    fun confirm(step: Step, ticked: Set<Long>): Asking {
        val person = step.person ?: return this
        val (yes, no) = step.faces.partition { it.id in ticked }
        return answer(yes, named = true, person = person).let { it.copy(declined = it.declined + no.flatMap { n -> n.ids.map { id -> id to person } }) }
    }

    fun answer(faces: List<NamelessCard>, named: Boolean = false, person: Long? = null) =
        copy(
            answered = answered + faces.flatMap { it.ids },
            placed = if (person == null) placed else placed + faces.flatMap { n -> n.photoIds.map { it to person } },
            named = this.named + if (named) faces.size else 0,
        )

    fun skip(faces: List<NamelessCard>) = copy(skipped = skipped + faces.flatMap { it.ids })

    companion object {
        const val PAGE = 12

        /** This alike, a name is offered as a guess. */
        const val ASK = 0.35f

        /** This alike, the guess starts ticked. */
        const val TICK = 0.45f

        /** In the most photos first, then the biggest. */
        private val CLEAREST = compareByDescending<NamelessCard> { it.photos }.thenByDescending { it.face.px }.thenBy { it.id }
    }
}

/** What the owner can say about faces. */
class WhoAnswers(
    /** These are them, and those (asked about at the same time) are not. */
    val them: (yes: List<NamelessCard>, no: List<NamelessCard>, person: Long) -> Unit,
    val someoneNew: (List<NamelessCard>, String) -> Unit,
    val strangers: (List<NamelessCard>) -> Unit,
    /** Takes the last answer back. */
    val undo: (yes: List<NamelessCard>, no: List<NamelessCard>, person: Long?) -> Unit,
)
