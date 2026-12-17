package app.selects.mobile.cull

import app.selects.mobile.db.Photo
import app.selects.mobile.cleanup.Cleanup
import app.selects.mobile.cleanup.CleanupGroup

/**
 * One moment's takes as a stack: the best on top, the other takes behind it. Keeping the best
 * clears the rest. [locked] photos never go whatever is chosen: the trip's Best photo that extra
 * takes repeat, and anything the owner kept.
 */
data class TakeStack(
    val key: String,
    /** Best first, then the other takes in the order they were taken. */
    val takes: List<Photo>,
    val locked: Set<Long> = emptySet(),
    val why: Map<Long, String> = emptyMap(),
) {
    /** The suggested best. */
    val best: Photo
        get() = takes.first()

    /** The best the owner chose ([chosen]), or the suggestion. */
    fun bestOf(chosen: Long?): Photo = takes.firstOrNull { it.id == chosen } ?: best

    /** What keeping [best] clears: every other take that may go. */
    fun clears(best: Photo, protected: Set<Long> = emptySet()): List<Photo> =
        takes.filter { it.id != best.id && it.id !in locked && it.id !in protected && it.decision != "keep" }
}

/**
 * Extra takes and bursts as stacks with keep-the-best. Built from Clean up's sets (bursts and
 * retakes, already one set per moment, see [Cleanup.mergeMoments]) or from a trip's extra takes
 * (each stacked behind the Best photo it repeats, see [StoryBudget]).
 */
object TakeStacks {
    fun of(groups: List<CleanupGroup>): List<TakeStack> =
        groups.flatMap { g ->
            when {
                g.repeats.isNotEmpty() -> repeats(g)
                g.keeper != null -> listOf(set(g, g.keeper))
                else -> loose(g)
            }
        }.filter { it.takes.size >= 2 }.sortedWith(compareBy<TakeStack> { it.best.taken }.thenBy { it.best.id })

    private fun set(g: CleanupGroup, keeper: Photo): TakeStack {
        val others = g.candidates.filter { it.id != keeper.id }.sortedWith(Photo.BY_TIME)
        return TakeStack("s" + keeper.id, listOf(keeper) + others, if (keeper.decision == "keep") setOf(keeper.id) else emptySet(), g.why)
    }

    /** A trip's extra takes, each behind the Best photo it repeats (which never goes). */
    private fun repeats(g: CleanupGroup): List<TakeStack> {
        val (anchored, rest) = g.candidates.partition { it.id in g.repeats }
        val stacks =
            anchored.groupBy { g.repeats.getValue(it.id).id }.map { (_, takes) ->
                val anchor = g.repeats.getValue(takes.first().id)
                TakeStack("r" + anchor.id, listOf(anchor) + takes.filter { it.id != anchor.id }.sortedWith(Photo.BY_TIME), setOf(anchor.id), g.why)
            }
        return stacks + loose(g.copy(candidates = rest, repeats = emptyMap()))
    }

    /** No keeper known: the same shot taken again, stacked by culling's burst test, the likeliest keeper on top. */
    private fun loose(g: CleanupGroup): List<TakeStack> =
        Selection.groups(g.candidates.sortedWith(Photo.BY_TIME), emptyMap()).filter { it.size >= 2 }.map { takes ->
            val best =
                takes.sortedWith(
                    compareByDescending<Photo> { it.burstBest }
                        .thenByDescending { Cleanup.keeperLikeness(it, null) ?: Double.NEGATIVE_INFINITY }
                        .thenByDescending { it.detail ?: 0.0 }
                        .thenBy { it.id }
                ).first()
            TakeStack("l" + best.id, listOf(best) + takes.filter { it.id != best.id }, emptySet(), g.why)
        }

    /**
     * What "keep the best" clears across [stacks]: exactly the takes that are not each stack's best
     * ([chosen] holds the owner's picks by stack key), never a locked or [protected] photo or one
     * the owner kept. Stacks in [skip] (kept whole) clear nothing.
     */
    fun clearing(
        stacks: List<TakeStack>,
        chosen: Map<String, Long> = emptyMap(),
        skip: Set<String> = emptySet(),
        protected: Set<Long> = emptySet(),
    ): List<Photo> {
        // A photo that is some stack's best stays, even if another stack lists it as a take.
        val bests = stacks.filter { it.key !in skip }.map { it.bestOf(chosen[it.key]).id }.toSet()
        return stacks
            .filter { it.key !in skip }
            .flatMap { s -> s.clears(s.bestOf(chosen[s.key]), protected) }
            .filter { it.id !in bests }
            .distinctBy { it.id }
    }
}

/** The owner's answer for one stack in the walkthrough. */
enum class StackChoice { KEEP_BEST, KEEP_ALL }

/**
 * "Go one by one": one stack per screen. Keep best queues the other takes, Keep all skips the stack
 * (nothing of it goes), tapping a take makes it the best; each answer moves on. Nothing is cleared
 * until the owner confirms at the end; [back] leaves with nothing queued.
 */
data class StackWalk(
    val stacks: List<TakeStack>,
    val index: Int = 0,
    val chosen: Map<String, Long> = emptyMap(),
    val choices: Map<String, StackChoice> = emptyMap(),
    val exited: Boolean = false,
) {
    val current: TakeStack?
        get() = if (exited) null else stacks.getOrNull(index)

    val done: Boolean
        get() = !exited && index >= stacks.size

    /** The best shown for the current stack. */
    val best: Photo?
        get() = current?.let { it.bestOf(chosen[it.key]) }

    fun changeBest(id: Long): StackWalk {
        val stack = current ?: return this
        if (stack.takes.none { it.id == id }) return this
        return copy(chosen = chosen + (stack.key to id))
    }

    fun keepBest(): StackWalk = answer(StackChoice.KEEP_BEST)

    fun keepAll(): StackWalk = answer(StackChoice.KEEP_ALL)

    private fun answer(choice: StackChoice): StackWalk {
        val stack = current ?: return this
        return copy(choices = choices + (stack.key to choice), index = index + 1)
    }

    /** Back: leaves the walkthrough; nothing that was only queued is cleared. */
    fun back(): StackWalk = copy(exited = true)

    /** The stacks kept whole. */
    val keptAll: List<TakeStack>
        get() = stacks.filter { choices[it.key] == StackChoice.KEEP_ALL }

    /** What confirming will clear: the other takes of every stack answered Keep best. */
    val queued: List<Photo>
        get() =
            if (exited) emptyList()
            else TakeStacks.clearing(stacks.filter { choices[it.key] == StackChoice.KEEP_BEST }, chosen)
}
