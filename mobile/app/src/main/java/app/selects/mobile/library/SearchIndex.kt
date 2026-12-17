package app.selects.mobile.library

import app.selects.mobile.ml.PhotoSearch
import java.util.Locale
import app.selects.mobile.db.Photo

/** Photos taken in one place, as search shows it. */
internal class PlaceHit(val name: String, val photos: List<Photo>)

/** Town name to the photos taken there (newest first), from GPS and from trip place names. */
internal fun placeIndex(corpus: List<Photo>, albums: List<Album>, placeOf: (Photo) -> String?): Map<String, PlaceHit> {
    val names = HashMap<Long, String?>()
    val byPlace = LinkedHashMap<String, Pair<String, LinkedHashSet<Photo>>>()
    fun add(name: String, photos: Collection<Photo>) {
        val clean = name.removePrefix("Near ").trim()
        if (clean.length < 2) return
        byPlace.getOrPut(clean.lowercase(Locale.ROOT)) { clean to LinkedHashSet() }.second.addAll(photos)
    }
    corpus.forEach { photo ->
        val lat = photo.latitude ?: return@forEach
        val lon = photo.longitude ?: return@forEach
        // Lookups are shared by photos within about a kilometre.
        val cell = (Math.round(lat * 100) shl 32) xor (Math.round(lon * 100) and 0xffffffffL)
        val name = if (cell in names) names[cell] else runCatching { placeOf(photo) }.getOrNull().also { names[cell] = it }
        name?.let { add(it, listOf(photo)) }
    }
    albums.forEach { album -> album.group.place?.split(',', '&', '·')?.forEach { add(it, album.photos) } }
    return byPlace.mapValues { (_, v) -> PlaceHit(v.first, v.second.sortedByDescending { it.taken }) }
}

/** Lowercase names, first names and "me" to person ids. */
internal fun nameIndex(people: List<PersonCard>, meId: Long?): Map<String, Set<Long>> {
    val out = HashMap<String, MutableSet<Long>>()
    people.forEach { card -> if (card.person.named) PhotoSearch.nameKeys(card.person.name).forEach { out.getOrPut(it) { LinkedHashSet() } += card.person.id } }
    if (meId != null) out.getOrPut("me") { LinkedHashSet() } += meId
    return out
}
