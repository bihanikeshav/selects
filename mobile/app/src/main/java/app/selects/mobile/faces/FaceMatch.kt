package app.selects.mobile.faces

/** Pure face comparisons [FaceStore] uses: no database. */
internal object FaceMatch {
    /** See [showing]. */
    const val SHOWS = 0.30f

    /** Which old face is which new one in the same photo, by looks or by place: (old, new) positions. */
    fun same(old: List<Face>, now: List<NewFace>): List<Pair<Int, Int>> {
        val pairs = ArrayList<Triple<Int, Int, Float>>()
        for (i in old.indices) for (j in now.indices) {
            val a = old[i]
            val b = now[j]
            val x = minOf(a.x + a.w, b.x + b.w) - maxOf(a.x, b.x)
            val y = minOf(a.y + a.h, b.y + b.h) - maxOf(a.y, b.y)
            val shared = if (x <= 0 || y <= 0) 0f else x * y / (a.w * a.h + b.w * b.h - x * y)
            val ea = a.embedding
            val eb = b.embedding
            val alike = if (ea != null && eb != null && ea.size == eb.size) FaceClustering.dot(ea, eb) else null
            // Straightened or cropped, a face is elsewhere but looks the same.
            if (shared >= 0.5f && (alike == null || alike >= 0.2f) || alike != null && alike >= FaceClustering.TIGHT) pairs += Triple(i, j, shared + (alike ?: 0f))
        }
        val usedOld = HashSet<Int>()
        val usedNew = HashSet<Int>()
        return pairs.sortedByDescending { it.third }.filter { (i, j, _) -> i !in usedOld && j !in usedNew && usedOld.add(i) && usedNew.add(j) }.map { it.first to it.second }
    }

    /**
     * Of [faces], those that show what their person looks like: at least [SHOWS] like the clear ones. A
     * group also holds backs of heads, blurs and slips; whatever is like those must not get their name.
     */
    fun showing(faces: List<Face>): List<Face> =
        faces.filter { it.embedding != null }.groupBy { it.personId }.values.flatMap { own ->
            val clear = own.filter { it.px >= FaceWorker.CLEAR_PX && FaceWorker.good(it) }
            if (clear.size < FaceClustering.MIN_FACES) own
            else {
                val look = FaceClustering.unit(FloatArray(clear[0].embedding!!.size).also { sum -> clear.forEach { f -> f.embedding!!.let { e -> if (e.size == sum.size) for (i in sum.indices) sum[i] += e[i] } } })
                own.filter { it.embedding!!.size == look.size && FaceClustering.dot(it.embedding, look) >= SHOWS }
            }
        }
}
