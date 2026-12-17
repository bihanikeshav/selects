package app.selects.mobile.db

data class Photo(
    val id: Long,
    val uri: String,
    val name: String,
    val status: String,
    val preview: String?,
    val score: Int?,
    val reason: String?,
    val decision: String,
    val error: String?,
    val taken: Long = 0,
    val album: String = "",
    val albumId: String = "",
    val bytes: Long = 0,
    val modified: Long = 0,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val imported: Boolean = true,
    val source: String = "picked",
    val collection: String = "",
    val sha: String? = null,
    val visualHash: String? = null,
    val visual: String? = null,
    val detail: Double? = null,
    val clipped: Double? = null,
    val aspect: Double = 0.0,
    val metadataVersion: Int = 0,
    val relativePath: String = "",
    /** Samsung's burst group id from the SEF trailer: frames sharing it are one burst. */
    val burstId: String? = null,
    /** The Samsung camera marked this frame as its burst's best. */
    val burstBest: Boolean = false,
) {
    companion object {
        /** Oldest first; the same moment by id. */
        val BY_TIME: Comparator<Photo> = compareBy<Photo> { it.taken }.thenBy { it.id }
    }
}

data class MediaEntry(
    val uri: String,
    val name: String,
    val taken: Long = 0,
    val album: String = "Gallery",
    val albumId: String = "",
    val bytes: Long = 0,
    val modified: Long = 0,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val metadataRead: Boolean = false,
    val relativePath: String = "",
    val burstId: String? = null,
    val burstBest: Boolean = false,
) {
    companion object {
        /** Oldest first; the same moment by id. */
        val BY_TIME: Comparator<Photo> = compareBy<Photo> { it.taken }.thenBy { it.id }
    }
}

data class JobProgress(
    val key: String,
    val stage: String,
    val done: Int,
    val total: Int,
    val status: String,
) {
    val fraction: Float
        get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
}
