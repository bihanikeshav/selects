package app.selects.mobile

import android.content.Context
import app.selects.mobile.ml.LearnedTaste
import java.io.File

/**
 * Where the owner's learned taste lives (app files, one per owner, not per trip) and how it is
 * applied to a trip. See [LearnedTaste] for the model and [TastePairs] for the questions.
 */
object TasteTeacher {
    private fun dir(context: Context) = File(context.filesDir, "taste")

    fun modelFile(context: Context) = File(dir(context), "learned.bin")

    fun answersFile(context: Context) = File(dir(context), "answers.tsv")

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
    fun learn(context: Context, answers: List<TasteAnswer>, weak: List<LearnedTaste.Label>, featuresOf: (Long) -> FloatArray?): LearnedTaste.Model? {
        LearnedTaste.appendAnswers(answersFile(context), TastePairs.labels(answers))
        val strong = LearnedTaste.readAnswers(answersFile(context))
        val model = LearnedTaste.train(strong, weak, featuresOf) ?: return model(context)
        LearnedTaste.save(modelFile(context), model)
        cached = null
        return model
    }
}
