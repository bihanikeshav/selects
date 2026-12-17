package app.selects.mobile.cull

import app.selects.mobile.util.writeWhole
import android.content.Context
import app.selects.mobile.ml.LearnedTaste
import java.io.File
import app.selects.mobile.db.Photo

/**
 * Where the owner's learned taste lives (app files, one per owner, not per trip) and how it is
 * applied to a trip. See [LearnedTaste] for the model and [TasteRounds] for the questions.
 * The photos behind it are a plain list the owner can see and edit; taking one off refits without it.
 */
object TasteTeacher {
    private fun dir(context: Context) = File(context.filesDir, "taste")

    fun modelFile(context: Context) = File(dir(context), "learned.bin")

    fun answersFile(context: Context) = File(dir(context), "answers.tsv")

    /** Photos tapped as liked, one id per line, oldest first. */
    private fun likedFile(context: Context) = File(dir(context), "liked.txt")

    /** Photos taken off the list, so an "Add to Best" no longer counts as taste either. */
    private fun notFile(context: Context) = File(dir(context), "not.txt")

    /** Photos shown on a screen that was answered, also when none of them was liked. */
    private fun seenFile(context: Context) = File(dir(context), "seen.txt")

    private fun ids(file: File): List<Long> = if (file.isFile) file.readLines().mapNotNull { it.trim().toLongOrNull() }.distinct() else emptyList()

    private fun write(file: File, ids: Collection<Long>) {
        if (ids.isEmpty()) file.delete()
        else {
            file.parentFile?.mkdirs()
            writeWhole(file, ids.joinToString("\n"))
        }
    }

    fun not(context: Context): Set<Long> = ids(notFile(context)).toSet()

    /** Every photo the taste is learned from, newest first: tapped as liked, preferred in an older session, or added to Best. */
    fun liked(context: Context): List<Long> {
        val won = LearnedTaste.readAnswers(answersFile(context)).filter { !it.tie }.map { it.winner }
        val off = not(context)
        return (won + ids(likedFile(context)) + BestEdits.read(context).added.sorted()).asReversed().distinct().filter { it !in off }
    }

    /** Photos already answered about, liked or passed over. */
    fun seen(context: Context): Set<Long> = (LearnedTaste.readAnswers(answersFile(context)).flatMap { listOf(it.winner, it.loser) } + ids(likedFile(context)) + ids(seenFile(context))).toSet()

    /** Takes photos off the list. Call [refit] after. */
    fun unlike(context: Context, gone: Set<Long>) {
        LearnedTaste.writeAnswers(answersFile(context), LearnedTaste.readAnswers(answersFile(context)).filter { it.winner !in gone && !(it.tie && it.loser in gone) })
        write(likedFile(context), ids(likedFile(context)) - gone)
        write(notFile(context), not(context) + gone)
    }

    /** Puts everything back as it was, for an undo of [unlike]. */
    fun snapshot(context: Context): Map<String, ByteArray> = listOf(answersFile(context), likedFile(context), notFile(context), seenFile(context), modelFile(context)).filter { it.isFile }.associate { it.name to it.readBytes() }

    fun restore(context: Context, files: Map<String, ByteArray>) {
        dir(context).mkdirs()
        listOf(answersFile(context), likedFile(context), notFile(context), seenFile(context), modelFile(context)).forEach { f -> files[f.name]?.let(f::writeBytes) ?: f.delete() }
        cached = null
    }

    /** Forgets everything. What is in Best stays there, but no longer teaches. */
    fun clear(context: Context) {
        listOf(answersFile(context), likedFile(context), seenFile(context), modelFile(context)).forEach { it.delete() }
        write(notFile(context), BestEdits.read(context).added)
        cached = null
    }

    @Volatile private var cached: Triple<String, Long, LearnedTaste.Model?>? = null

    /** The saved model, read once per change of the file. */
    fun model(context: Context): LearnedTaste.Model? {
        val file = modelFile(context)
        val stamp = if (file.isFile) file.lastModified() xor file.length() else 0L
        cached?.let { (path, s, m) -> if (path == file.path && s == stamp) return m }
        val model = if (file.isFile) LearnedTaste.load(file) else null
        cached = Triple(file.path, stamp, model)
        return model
    }

    /** Whether there are answers but no model that can be read: one from an older version of the app. */
    fun outdated(context: Context) = modelFile(context).isFile && model(context) == null

    /** Changes whenever the model does, for cache keys. */
    fun stamp(context: Context): Long = modelFile(context).let { if (it.isFile) it.lastModified() xor it.length() else 0L }

    /** The blend for one trip: null (no change) until the owner has answered enough. */
    fun blend(model: LearnedTaste.Model?, photos: List<Photo>, signals: Map<Long, PhotoSignals>): TasteBlend? {
        if (model == null || model.weight <= 0.0) return null
        val score = HashMap<Long, Double>(photos.size * 2)
        photos.forEach { p -> model.score(signals[p.id])?.let { score[p.id] = it } }
        return TasteBlend(score, model.weight).takeIf { it.active }
    }

    /** Saves [answers] and refits on every answer so far plus the owner's decisions ([weak]). */
    fun learn(context: Context, answers: List<TasteAnswer>, weak: List<LearnedTaste.Label>, features: () -> (Long) -> FloatArray?): LearnedTaste.Model? {
        val liked = answers.flatMap { it.liked }
        LearnedTaste.appendAnswers(answersFile(context), TasteRounds.labels(answers))
        write(seenFile(context), ids(seenFile(context)) + (answers.flatMap { a -> a.round.photos.map { it.id } } - ids(seenFile(context)).toSet()))
        if (liked.isNotEmpty()) {
            write(likedFile(context), (ids(likedFile(context)) - liked.toSet()) + liked)
            // Liked again: whatever was taken off before counts once more.
            write(notFile(context), not(context) - liked.toSet())
        }
        return refit(context, weak, features())
    }

    /**
     * Learns again from what is on file. With nothing left to learn from, the taste is gone; so it is
     * when photos were taken off ([forget]) and the rest cannot teach: the old model still knew them.
     */
    fun refit(context: Context, weak: List<LearnedTaste.Label>, featuresOf: (Long) -> FloatArray?, forget: Boolean = false): LearnedTaste.Model? {
        val strong = LearnedTaste.readAnswers(answersFile(context))
        val model = LearnedTaste.train(strong, weak, featuresOf)
        if (model == null) {
            if (strong.isEmpty() || forget) modelFile(context).delete()
            cached = null
            return model(context)
        }
        LearnedTaste.save(modelFile(context), model)
        cached = null
        return model
    }
}
