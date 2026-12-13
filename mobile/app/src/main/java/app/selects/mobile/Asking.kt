package app.selects.mobile

import app.selects.mobile.faces.Face

/**
 * A face nobody matched, or the two of someone seen twice: [face] is the clearest, [ids] are all of
 * them. [likely] are the people it resembles, most alike first. [stack]: the id of a whole person on
 * the People page who has no name yet and may be somebody already there.
 */
data class NamelessCard(val ids: List<Long>, val face: Face, val photo: Photo, val photoIds: Set<Long>, val likely: List<Pair<Long, Float>>, val stack: Long? = null, /** Every face with its photo. */ val all: List<Pair<Face, Photo>> = listOf(face to photo), /** Taken out of this stack by the owner. */ val outOf: Long? = null) {
    /** Only the faces in [ids], as a question of their own; null when there are none. */
    internal fun part(ids: Set<Long>): NamelessCard? {
        val here = all.filter { it.first.id in ids }
        return here.firstOrNull()?.let { (f, p) -> copy(ids = here.map { it.first.id }, face = f, photo = p, photoIds = here.mapTo(HashSet()) { it.second.id }, all = here) }
    }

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
    /** How alike a face has to be to ask "is this them?". */
    val ask: Float = ASK,
    /** The owner chose to go through everything, however little it settles. */
    val every: Boolean = false,
) {
    /** A page of questions: "is this [person]?", or (null) "do you know anyone here?". */
    data class Step(val person: Long?, val faces: List<NamelessCard>, val ticked: Set<Long>, val left: Int, /** Single photos that settle little: only asked about when the owner wants to. */ val minor: List<NamelessCard> = emptyList()) {
        /** The ones said not to be them: those the owner unticked ([off]: also those only ticked by the owner before), or all when none is ticked. */
        fun notThem(now: Set<Long>, off: Set<Long> = emptySet()): List<NamelessCard> = if (now.isEmpty()) faces else faces.filter { (it.id in ticked || it.id in off) && it.id !in now }

        /** With the faces in [out] apart from the groups they were in: those are not them, the rest may be. */
        fun apart(out: Set<Long>): Step =
            if (out.isEmpty()) this
            else {
                val now = HashSet(ticked)
                val split =
                    faces.flatMap { n ->
                        val (gone, stay) = n.ids.partition { it in out }
                        val rest = n.part(stay.toSet())
                        if (gone.isEmpty() || rest == null || n.id !in ticked) listOf(n) else listOf(rest, n.part(gone.toSet())!!.copy(stack = null, outOf = n.stack)).also { if (now.remove(n.id)) now += rest.id }
                    }
                copy(faces = split, ticked = now)
            }
    }

    /** [first] is asked about before anyone else (the owner); with [only], nobody else is, and faces more like somebody else are left out. */
    fun next(all: List<NamelessCard>, people: Set<Long>, first: Long? = null, only: Long? = null): Step? {
        // Stacks that were answered are part of someone else by now.
        val gone = all.filter { n -> n.stack != null && n.ids.any { it in answered } }.mapTo(HashSet()) { it.stack!! }
        val open = all.filter { n -> n.ids.none { it in answered || it in skipped } }
        if (open.isEmpty()) return null
        fun guess(n: NamelessCard): Pair<Long, Float>? {
            fun open(p: Long) = n.ids.none { (it to p) in declined } && n.photoIds.none { (it to p) in placed }
            val near = n.likely.filter { (p, s) -> s >= ask && p in people && p !in gone }
            // Not them: going on to the next likeliest has no end. Only when the owner wants to go through everything.
            return (if (every) near.firstOrNull { open(it.first) } else near.firstOrNull()?.takeIf { open(it.first) && n.photos >= WORTH })?.takeIf { only == null || it.first == only }
        }
        val by = open.mapNotNull { n -> guess(n)?.let { n to it } }.groupBy({ it.second.first }, { it.first to it.second.second })
        // A stack that resembles nobody is a person of their own: only single faces are asked about without a guess.
        val rest = if (only != null || !every) emptyList() else open.filter { it.stack == null && guess(it) == null }
        val left = by.values.sumOf { it.size } + rest.size
        val (person, some) =
            by.entries.firstOrNull { it.key == first } ?: by.entries.maxByOrNull { it.value.size }
                ?: return if (rest.isEmpty()) null else Step(null, rest.sortedWith(CLEAREST), emptySet(), left)
        // One person is in a photo once: of two faces in it, only the likelier is asked about.
        val seen = HashSet<Long>()
        val page = some.sortedByDescending { it.second }.filter { (n, _) -> n.photoIds.none { it in seen }.also { if (it) seen += n.photoIds } }
        // What settles the most photos comes first. Single photos only fill up a short page.
        val (many, single) = page.partition { it.first.photos > 1 || it.first.stack != null }
        val asked = many.sortedByDescending { it.first.photos } + single.take((FEW - many.size).coerceAtLeast(0))
        val minor = page.map { it.first } - asked.mapTo(HashSet()) { it.first }
        return Step(person, asked.map { it.first }, page.filter { it.second >= TICK }.mapTo(HashSet()) { it.first.id }, left - minor.size, minor)
    }

    fun confirm(step: Step, ticked: Set<Long>, off: Set<Long> = emptySet()): Asking {
        val person = step.person ?: return this
        val yes = step.faces.filter { it.id in ticked }
        val no = step.notThem(ticked, off)
        // The rest were only looked at, or not even that: nothing is known about them.
        return answer(yes, named = true, person = person).let { it.copy(declined = it.declined + no.flatMap { n -> n.ids.map { id -> id to person } }) }.skip(step.faces - yes.toSet() - no.toSet())
    }

    fun answer(faces: List<NamelessCard>, named: Boolean = false, person: Long? = null) =
        copy(
            answered = answered + faces.flatMap { it.ids },
            placed = if (person == null) placed else placed + faces.flatMap { n -> n.photoIds.map { it to person } },
            named = this.named + if (named) faces.size else 0,
        )

    fun skip(faces: List<NamelessCard>) = copy(skipped = skipped + faces.flatMap { it.ids })

    companion object {
        /** Fewer photos than this are not worth a question. */
        const val WORTH = 3

        /** A page has this many questions, unless more of them settle several photos each. */
        const val FEW = 12

        /** This alike, a name is offered as a guess. */
        const val ASK = 0.35f

        /** This alike, the guess starts ticked. */
        const val TICK = 0.40f

        /** In the most photos first, then the biggest. */
        private val CLEAREST = compareByDescending<NamelessCard> { it.photos }.thenByDescending { it.face.px }.thenBy { it.id }
    }
}

/** What the owner can say about faces. */
class WhoAnswers(
    /** These are them, and those (asked about at the same time) are not. */
    val them: (yes: List<NamelessCard>, no: List<NamelessCard>, person: Long) -> Unit,
    val someoneNew: (List<NamelessCard>, String) -> Unit,
    /** [one]: said about one of them, not about a whole page. */
    val strangers: (List<NamelessCard>, one: Boolean) -> Unit,
    /** Takes the last answer back. */
    val undo: () -> Unit,
)
