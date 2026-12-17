package app.selects.mobile.gallery

import kotlin.math.abs
import app.selects.mobile.db.Photo

/**
 * Photos without a location take it from the nearest photo in time that has one, when the owner's
 * phone took both within [NEAR_MS]. The other photo may be in a camera folder that is not read into
 * trips (Expert RAW): it still tells where the phone was. Nothing is written to any file.
 */
object BorrowedPlaces {
    private const val NEAR_MS = 60 * 60_000L

    /** Two photos this close to the moment, before and after, must agree on the place. */
    private const val APART_DEGREES = 1.0

    fun fill(photos: List<Photo>, gallery: List<Photo>): List<Photo> {
        if (photos.none { needs(it) }) return photos
        val known = gallery.filter { located(it) && it.taken > 0 && AlbumSources.camera(it) }.sortedWith(Photo.BY_TIME)
        if (known.isEmpty()) return photos
        val times = LongArray(known.size) { known[it].taken }
        return photos.map { p ->
            if (!needs(p)) return@map p
            val at = times.binarySearch(p.taken).let { if (it >= 0) it else -it - 1 }
            val after = known.getOrNull(at)?.takeIf { it.taken - p.taken <= NEAR_MS }
            val before = known.getOrNull(at - 1)?.takeIf { p.taken - it.taken <= NEAR_MS }
            val from =
                when {
                    before == null -> after
                    after == null -> before
                    // A flight between the two: no telling which side this one is on.
                    abs(before.latitude!! - after.latitude!!) > APART_DEGREES || abs(before.longitude!! - after.longitude!!) > APART_DEGREES -> null
                    p.taken - before.taken <= after.taken - p.taken -> before
                    else -> after
                } ?: return@map p
            p.copy(latitude = from.latitude, longitude = from.longitude)
        }
    }

    private fun needs(p: Photo) = !located(p) && p.taken > 0 && AlbumSources.camera(p)

    private fun located(p: Photo) = p.latitude?.let { it.isFinite() && it in -90.0..90.0 } == true && p.longitude?.let { it.isFinite() && it in -180.0..180.0 } == true
}
