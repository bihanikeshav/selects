package app.selects.mobile.util

/** Dot product; for unit-length embeddings, their cosine. 0 when the sizes differ. */
fun dot(a: FloatArray, b: FloatArray): Double {
    if (a.size != b.size) return 0.0
    var dot = 0.0
    for (i in a.indices) dot += a[i] * b[i]
    return dot
}
