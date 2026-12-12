package app.selects.mobile.ml

import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.PriorityQueue

/**
 * SigLIP 2 text tokenizer: SentencePiece BPE over the trimmed Gemma vocab in `tokenizer.json`
 * (the `sentencepiece-bpe-v1` export). A line-by-line port of `reference_tokenizer.py`:
 *
 *  1. tab, CR and LF become spaces; lowercase with [Locale.ROOT].
 *  2. every ' ' becomes '▁' (U+2581).
 *  3. split left to right: the longest user-defined piece starting here is one frozen symbol,
 *     otherwise one Unicode code point.
 *  4. repeatedly merge the adjacent non-frozen pair whose concatenation is a NORMAL or
 *     USER_DEFINED piece with the highest score (leftmost on ties).
 *  5. symbols map to ids; unknown symbols fall back to their UTF-8 bytes as `<0xHH>` pieces.
 *  6. first 63 ids, then eos, then pad to 64.
 *
 * Instances are immutable and thread-safe.
 */
class SiglipTokenizer(json: String) {
    /** NORMAL and USER_DEFINED pieces -> id. */
    private val vocab: HashMap<String, Int>
    /** Score per id (only meaningful for ids in [vocab]). */
    private val scores: FloatArray
    /** User-defined pieces grouped by first char, longest first. */
    private val userDefined: HashMap<Char, Array<String>>
    private val byteIds = IntArray(256) { -1 }

    val padId: Int
    val eosId: Int
    val unkId: Int
    val maxLength: Int
    private val lowercase: Boolean
    private val escapeWhitespace: Boolean
    private val addDummyPrefix: Boolean
    private val whitespaceSymbol: String
    private val byteFallback: Boolean

    init {
        val cfg = Parser(json).parseRoot()
        require(cfg.top["model_type"] == "BPE") { "not a BPE tokenizer" }
        @Suppress("UNCHECKED_CAST")
        val norm = cfg.top["normalizer"] as Map<String, Any?>
        require(norm["name"] == "identity" && norm["remove_extra_whitespaces"] == false) {
            "unsupported normalizer"
        }
        addDummyPrefix = norm["add_dummy_prefix"] == true
        escapeWhitespace = norm["escape_whitespaces"] == true
        whitespaceSymbol = norm["whitespace_symbol"] as String
        byteFallback = cfg.top["byte_fallback"] == true
        @Suppress("UNCHECKED_CAST")
        val special = cfg.top["special_ids"] as Map<String, Any?>
        padId = (special["pad"] as Double).toInt()
        eosId = (special["eos"] as Double).toInt()
        unkId = (special["unk"] as Double).toInt()
        @Suppress("UNCHECKED_CAST")
        val st = cfg.top["siglip_text"] as Map<String, Any?>
        lowercase = st["lowercase"] == true
        maxLength = (st["max_length"] as Double).toInt()

        val pieces = cfg.pieces
        val types = cfg.types
        val n = pieces.size
        scores = cfg.scores
        vocab = HashMap(n * 4 / 3 + 16)
        val ud = HashMap<Char, ArrayList<String>>()
        for (i in 0 until n) {
            val t = types[i]
            if (t == NORMAL || t == USER_DEFINED) {
                vocab[pieces[i]] = i
                if (t == USER_DEFINED) ud.getOrPut(pieces[i][0]) { ArrayList() }.add(pieces[i])
            } else if (t == BYTE) {
                byteIds[pieces[i].substring(3, 5).toInt(16)] = i
            }
        }
        userDefined = HashMap(ud.size * 2)
        for ((c, list) in ud) {
            // Longest first; dedupe so the first regionMatches hit is the longest match.
            userDefined[c] = list.distinct().sortedByDescending { it.length }.toTypedArray()
        }
        require(!byteFallback || byteIds.all { it >= 0 }) { "missing byte pieces" }
    }

    /** Full SigLIP text pipeline: exactly [maxLength] ids (int32 [1, 64] model input). */
    fun encode(text: String): IntArray {
        var t = text
        if (t.indexOf('\t') >= 0 || t.indexOf('\r') >= 0 || t.indexOf('\n') >= 0) {
            t = t.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ')
        }
        if (lowercase) t = t.lowercase(Locale.ROOT)
        val out = IntArray(maxLength) { padId }
        var count = 0
        if (t.isNotEmpty()) count = encodeIds(normalize(t), out, maxLength - 1)
        out[count] = eosId
        return out
    }

    /** Raw SentencePiece ids (no lowercasing, eos or padding), for debugging and tests. */
    fun encodeRaw(text: String): IntArray {
        if (text.isEmpty()) return IntArray(0)
        val buf = IntArray(text.length * 4 + 4)
        val n = encodeIds(normalize(text), buf, buf.size)
        return buf.copyOf(n)
    }

    private fun normalize(text: String): String {
        var s = if (escapeWhitespace) text.replace(" ", whitespaceSymbol) else text
        if (addDummyPrefix && s.isNotEmpty()) s = whitespaceSymbol + s
        return s
    }

    /** BPE-encodes [s] into [out], stopping after [limit] ids; returns the number written. */
    private fun encodeIds(s: String, out: IntArray, limit: Int): Int {
        val len = s.length
        // Symbols are always contiguous slices [start, end) of s; merging keeps the left index.
        val start = IntArray(len)
        val end = IntArray(len)
        val frozen = BooleanArray(len)
        var n = 0
        var i = 0
        while (i < len) {
            val c = s[i]
            var matched = 0
            val cands = userDefined[c]
            if (cands != null) {
                for (p in cands) {
                    if (p.length <= len - i && s.regionMatches(i, p, 0, p.length)) {
                        matched = p.length
                        break
                    }
                }
            }
            start[n] = i
            if (matched > 0) {
                frozen[n] = true
                i += matched
            } else {
                i += if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(s[i + 1])) 2 else 1
            }
            end[n] = i
            n++
        }

        val prev = IntArray(n) { it - 1 }
        val next = IntArray(n) { if (it + 1 < n) it + 1 else -1 }
        val alive = BooleanArray(n) { true }
        val heap = PriorityQueue<Candidate>(maxOf(16, n * 2))

        fun push(l: Int, r: Int) {
            if (l < 0 || r < 0 || frozen[l] || frozen[r]) return
            val id = vocab[s.substring(start[l], end[r])] ?: return
            heap.add(Candidate(scores[id], l, r, end[r]))
        }

        for (k in 0 until n - 1) push(k, k + 1)
        while (true) {
            val c = heap.poll() ?: break
            val l = c.left
            val r = c.right
            // Stale: a side was consumed, they are no longer neighbours, or r has grown.
            if (!alive[l] || !alive[r] || next[l] != r || end[r] != c.end) continue
            end[l] = end[r]
            alive[r] = false
            next[l] = next[r]
            if (next[r] >= 0) prev[next[r]] = l
            push(prev[l], l)
            push(l, next[l])
        }

        var count = 0
        var k = if (n > 0) 0 else -1
        while (k != -1 && count < limit) {
            val piece = s.substring(start[k], end[k])
            val id = vocab[piece]
            if (id != null) {
                out[count++] = id
            } else if (byteFallback) {
                for (b in piece.toByteArray(Charsets.UTF_8)) {
                    if (count >= limit) break
                    out[count++] = byteIds[b.toInt() and 0xFF]
                }
            } else {
                out[count++] = unkId
            }
            k = next[k]
        }
        return count
    }

    private class Candidate(val score: Float, val left: Int, val right: Int, val end: Int) :
        Comparable<Candidate> {
        override fun compareTo(other: Candidate): Int {
            if (score != other.score) return if (score > other.score) -1 else 1
            if (left != other.left) return left.compareTo(other.left)
            return right.compareTo(other.right)
        }
    }

    // --- minimal JSON reader; the `pieces` array is decoded straight into flat arrays --------

    private class Parsed(
        val top: Map<String, Any?>,
        val pieces: Array<String>,
        val scores: FloatArray,
        val types: IntArray,
    )

    private class Parser(private val s: String) {
        private var p = 0

        fun parseRoot(): Parsed {
            val top = HashMap<String, Any?>()
            var pieces: Array<String>? = null
            var scores = FloatArray(0)
            var types = IntArray(0)
            ws(); expect('{'); ws()
            if (peek() != '}') {
                while (true) {
                    ws()
                    val key = string()
                    ws(); expect(':'); ws()
                    if (key == "pieces") {
                        val names = ArrayList<String>(1 shl 17)
                        var sc = FloatArray(1 shl 17)
                        var ty = IntArray(1 shl 17)
                        expect('['); ws()
                        if (peek() != ']') {
                            while (true) {
                                ws(); expect('['); ws()
                                val name = string()
                                ws(); expect(','); ws()
                                val score = number()
                                ws(); expect(','); ws()
                                val type = number()
                                ws(); expect(']'); ws()
                                val idx = names.size
                                if (idx == sc.size) {
                                    sc = sc.copyOf(idx * 2); ty = ty.copyOf(idx * 2)
                                }
                                names.add(name); sc[idx] = score.toFloat(); ty[idx] = type.toInt()
                                if (peek() == ',') { p++; continue }
                                break
                            }
                        }
                        expect(']')
                        pieces = names.toTypedArray()
                        scores = sc.copyOf(names.size)
                        types = ty.copyOf(names.size)
                    } else {
                        top[key] = value()
                    }
                    ws()
                    if (peek() == ',') { p++; continue }
                    break
                }
            }
            expect('}')
            return Parsed(top, pieces ?: error("tokenizer.json has no pieces"), scores, types)
        }

        private fun value(): Any? {
            ws()
            return when (val c = peek()) {
                '{' -> obj()
                '[' -> arr()
                '"' -> string()
                't' -> { literal("true"); true }
                'f' -> { literal("false"); false }
                'n' -> { literal("null"); null }
                else -> if (c == '-' || c in '0'..'9') number() else fail("unexpected '$c'")
            }
        }

        private fun obj(): Map<String, Any?> {
            expect('{')
            val m = HashMap<String, Any?>()
            ws()
            if (peek() == '}') { p++; return m }
            while (true) {
                ws(); val k = string(); ws(); expect(':')
                m[k] = value(); ws()
                if (peek() == ',') { p++; continue }
                break
            }
            expect('}')
            return m
        }

        private fun arr(): List<Any?> {
            expect('[')
            val l = ArrayList<Any?>()
            ws()
            if (peek() == ']') { p++; return l }
            while (true) {
                l.add(value()); ws()
                if (peek() == ',') { p++; continue }
                break
            }
            expect(']')
            return l
        }

        private fun string(): String {
            expect('"')
            val from = p
            // Fast path: no escapes.
            while (p < s.length) {
                val c = s[p]
                if (c == '"') return s.substring(from, p++)
                if (c == '\\') break
                p++
            }
            val sb = StringBuilder().append(s, from, p)
            while (p < s.length) {
                val c = s[p++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        when (val e = s[p++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> { sb.append(s.substring(p, p + 4).toInt(16).toChar()); p += 4 }
                            else -> fail("bad escape '\\$e'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            fail("unterminated string")
        }

        private fun number(): Double {
            val from = p
            // Fast path for the integer-valued scores/types that make up the pieces array:
            // -?digits(.0+)? with no exponent; anything else falls through to toDouble().
            var q = p
            val neg = q < s.length && s[q] == '-'
            if (neg) q++
            var v = 0L
            var digits = 0
            while (q < s.length && s[q] in '0'..'9' && digits < 15) { v = v * 10 + (s[q] - '0'); q++; digits++ }
            if (digits > 0) {
                if (q < s.length && s[q] == '.') {
                    var z = q + 1
                    while (z < s.length && s[z] == '0') z++
                    if (z > q + 1) q = z
                }
                if (q >= s.length || s[q].let { it != '.' && it != 'e' && it != 'E' && it !in '0'..'9' }) {
                    p = q
                    return if (neg) -v.toDouble() else v.toDouble()
                }
            }
            while (p < s.length) {
                val c = s[p]
                if (c in '0'..'9' || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') p++ else break
            }
            if (from == p) fail("expected number")
            return s.substring(from, p).toDouble()
        }

        private fun literal(word: String) {
            if (!s.startsWith(word, p)) fail("expected $word")
            p += word.length
        }

        private fun ws() {
            while (p < s.length && s[p].let { it == ' ' || it == '\n' || it == '\r' || it == '\t' }) p++
        }

        private fun peek(): Char = if (p < s.length) s[p] else fail("unexpected end of JSON")

        private fun expect(c: Char) {
            if (peek() != c) fail("expected '$c'")
            p++
        }

        private fun fail(msg: String): Nothing = throw IllegalArgumentException("tokenizer.json: $msg at $p")
    }

    companion object {
        private const val NORMAL = 1
        private const val USER_DEFINED = 4
        private const val BYTE = 6

        fun fromStream(input: InputStream): SiglipTokenizer =
            SiglipTokenizer(input.readBytes().toString(Charsets.UTF_8))

        fun fromFile(file: File): SiglipTokenizer = SiglipTokenizer(file.readText(Charsets.UTF_8))
    }
}
