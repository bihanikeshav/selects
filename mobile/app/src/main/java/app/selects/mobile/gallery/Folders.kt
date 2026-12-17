package app.selects.mobile.gallery

import android.content.Context
import java.util.Locale
import app.selects.mobile.db.MediaEntry
import app.selects.mobile.db.Photo
import app.selects.mobile.google.GoogleBatches

data class FolderInfo(
    /** MediaStore bucket id. */
    val id: String,
    val name: String,
    val path: String,
    val count: Int,
    /** Newest photos first, for the folder's cover. */
    val covers: List<Photo>,
    val tracked: Boolean,
)

/**
 * Albums come from folders the person chooses. The camera folder is on by default; app media,
 * screenshots and messaging folders stay out unless added. Cleanup can still cover everything.
 */
object Folders {
    private const val PREFS = "folders"
    private const val TRACKED = "tracked"

    /** The folders read into trips: the chosen ones, and Google Photos' downloads while a batch is open. */
    fun tracked(context: Context): Set<String>? = chosen(context)?.plus(GoogleBatches.lent(context))

    /** What the owner chose, as [setTracked] saved it. */
    fun chosen(context: Context): Set<String>? =
        context.getSharedPreferences(PREFS, 0).getStringSet(TRACKED, null)?.toSet()

    fun setTracked(context: Context, ids: Set<String>) {
        context.getSharedPreferences(PREFS, 0).edit().putStringSet(TRACKED, ids).apply()
    }

    /**
     * Every folder outside the trips: WhatsApp and other messengers, social apps, downloads,
     * screenshots, and personal folders the owner did not pick (drawings, edits). Clean up reads
     * these for forwards and posters, and to tell drawings, fog and night skies from junk.
     */
    fun received(paths: Map<String, Pair<String, String>>, tracked: Set<String>): Set<String> =
        paths.filter { (id, _) -> id.isNotBlank() && id !in tracked }.keys

    /** The phone's camera folder: DCIM/Camera on almost every Android phone. */
    fun defaultsFor(entries: List<MediaEntry>): Set<String> =
        cameraBuckets(entries.map { Triple(it.albumId, it.album, it.relativePath) })

    fun defaults(photos: List<Photo>): Set<String> =
        cameraBuckets(
            photos.filter { it.source == "gallery" }.map { Triple(it.albumId, it.album, it.relativePath) }
        )

    private fun cameraBuckets(buckets: List<Triple<String, String, String>>): Set<String> {
        val named = buckets.filter { it.first.isNotBlank() }.distinctBy { it.first }
        val camera =
            named.filter { (_, album, path) ->
                album.equals("Camera", ignoreCase = true) ||
                    path.trimEnd('/').equals("DCIM/Camera", ignoreCase = true)
            }
        return camera
            .ifEmpty {
                named.filter { (_, album, path) ->
                    path.startsWith("DCIM", ignoreCase = true) &&
                        AlbumSources.classify(album, path) == AlbumSource.PERSONAL
                }
            }
            .map { it.first }
            .toSet()
    }

    fun list(photos: List<Photo>, tracked: Set<String>): List<FolderInfo> =
        photos
            .filter { it.source == "gallery" && it.albumId.isNotBlank() }
            .groupBy { it.albumId }
            .map { (id, items) ->
                val newest = items.sortedByDescending { it.taken }
                FolderInfo(
                    id,
                    items.first().album.ifBlank { "Untitled folder" },
                    items.first().relativePath.trimEnd('/'),
                    items.size,
                    newest.take(4),
                    id in tracked,
                )
            }
            .sortedWith(
                compareByDescending<FolderInfo> { it.tracked }
                    .thenByDescending { it.count }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )
}
