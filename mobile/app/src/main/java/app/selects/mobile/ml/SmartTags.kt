package app.selects.mobile.ml

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.exp

/**
 * Zero-shot content tags from SigLIP 2: p = sigmoid(scale * cos + bias + shift), where cos is the
 * best cosine between the photo and any of the tag's prompts (max ensemble). [LOGIT_SCALE] and
 * [LOGIT_BIAS] are google/siglip2-base-patch16-224's own; [TagSpec.shift] is calibrated per tag on
 * real trip photos and photographed documents and screens. The prompt text embeddings are made on
 * the phone with the downloaded text model, so prompts can change without a new download.
 */
object SmartTags {
    /** exp(logit_scale) and logit_bias of google/siglip2-base-patch16-224 (our exported models). */
    const val LOGIT_SCALE = 112.66890f
    const val LOGIT_BIAS = -16.771725f

    /** The tags, their prompts and shifts: see [TAG_SPECS]. */
    val SPECS: List<TagSpec> = TAG_SPECS

    val KEYS: List<String>
        get() = SPECS.map { it.key }

    fun threshold(key: String): Float = SPECS.firstOrNull { it.key == key }?.threshold ?: 0.5f

    fun sigmoid(x: Float): Float = (1 / (1 + exp(-x.toDouble()))).toFloat()

    fun probability(cosine: Float, shift: Float = 0f, scale: Float = LOGIT_SCALE, bias: Float = LOGIT_BIAS): Float =
        sigmoid(scale * cosine + bias + shift)

    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in 0 until minOf(a.size, b.size)) s += a[i] * b[i]
        return s
    }

    /** Max-ensemble probability of one tag for one image embedding. */
    fun probability(image: FloatArray, prompts: List<FloatArray>, shift: Float): Float {
        if (prompts.isEmpty()) return 0f
        var best = Float.NEGATIVE_INFINITY
        for (p in prompts) best = maxOf(best, dot(image, p))
        return probability(best, shift)
    }

    /** Calibrated logit scale * best cosine + bias + shift; -infinity without prompts. */
    fun logit(image: FloatArray, prompts: List<FloatArray>, shift: Float): Float {
        if (prompts.isEmpty()) return Float.NEGATIVE_INFINITY
        var best = Float.NEGATIVE_INFINITY
        for (p in prompts) best = maxOf(best, dot(image, p))
        return LOGIT_SCALE * best + LOGIT_BIAS + shift
    }

    /**
     * Every tag's probability. [prompts] holds the text embeddings of each tag's prompts, in order.
     * Contrastive step for [TagSpec.exclusive] tags: when the best of them is on (logit m > 0), every
     * other one becomes sigmoid(logit - m), below 0.5, so only the winner stays on. Utility and junk
     * share the group, so the strongest non-memory value is unchanged while labels stop overlapping.
     */
    fun tags(image: FloatArray, prompts: Map<String, List<FloatArray>>, specs: List<TagSpec> = SPECS): Map<String, Float> {
        val logits = specs.associate { spec -> spec.key to logit(image, prompts[spec.key].orEmpty(), spec.shift) }
        val top = specs.filter { it.exclusive }.maxOfOrNull { logits.getValue(it.key) } ?: Float.NEGATIVE_INFINITY
        return specs.associate { spec ->
            val z = logits.getValue(spec.key)
            val p =
                when {
                    z == Float.NEGATIVE_INFINITY -> 0f
                    spec.exclusive && top > 0f && z < top -> sigmoid(z - top)
                    else -> sigmoid(z)
                }
            spec.key to p
        }
    }

    /** Identifies a prompt set and text model, so stored tags are redone when either changes. */
    fun key(textModelVersion: String, specs: List<TagSpec> = SPECS): String {
        val text = specs.joinToString("|") { s -> s.key + ":" + s.shift + (if (s.exclusive) ":x" else "") + ":" + s.prompts.joinToString(";") }
        return textModelVersion + "#" + Integer.toHexString((text + LOGIT_SCALE + LOGIT_BIAS).hashCode())
    }

    /**
     * Text embeddings for every prompt, cached in files/smarts/ per text model version and prompt
     * set. Computing them takes the text model a few milliseconds per prompt.
     */
    fun promptEmbeddings(context: Context, textModelVersion: String, text: Engine?, tokenizer: SiglipTokenizer?): Map<String, List<FloatArray>>? {
        val key = key(textModelVersion)
        val dir = File(context.filesDir, "smarts").apply { mkdirs() }
        val file = File(dir, "prompts.bin")
        read(file, key)?.let { return it }
        if (text == null || tokenizer == null) return null
        val result = SPECS.associate { spec -> spec.key to spec.prompts.map { SmartsStore.unit(text.runTokens(tokenizer.encode(it)).copyOf()) } }
        runCatching { write(file, key, result) }
        return result
    }

    private fun read(file: File, key: String): Map<String, List<FloatArray>>? =
        runCatching {
                DataInputStream(file.inputStream().buffered()).use { input ->
                    if (input.readUTF() != key) return null
                    val tags = input.readInt()
                    buildMap {
                        repeat(tags) {
                            val tag = input.readUTF()
                            val count = input.readInt()
                            put(tag, List(count) { FloatArray(input.readInt()) { input.readFloat() } })
                        }
                    }
                }
            }
            .getOrNull()
            ?.takeIf { cached -> SPECS.all { cached[it.key]?.size == it.prompts.size } }

    private fun write(file: File, key: String, data: Map<String, List<FloatArray>>) {
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { out ->
            out.writeUTF(key)
            out.writeInt(data.size)
            data.forEach { (tag, list) ->
                out.writeUTF(tag)
                out.writeInt(list.size)
                list.forEach { v ->
                    out.writeInt(v.size)
                    v.forEach { out.writeFloat(it) }
                }
            }
        }
        tmp.renameTo(file)
    }
}
