package app.selects.mobile.gallery

import app.selects.mobile.db.Photo
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.SmartGroup

/** Adds an offline place name to automatic albums. Folders keep the name the person gave them. */
object AlbumNaming {
    /** Trips the grouping already named (a city, or a country abroad) keep that name. */
    fun name(group: SmartGroup, lookup: (List<Photo>) -> String?): SmartGroup {
        if (group.kind !in setOf(GroupKind.TRIP, GroupKind.MONTH, GroupKind.RUN)) return group
        if (group.kind == GroupKind.TRIP && group.place != null) return group
        val place = lookup(group.photos)?.trim()?.takeIf { it.isNotEmpty() } ?: return group
        return group.copy(place = place)
    }

    /** "trip:2025-03-16:udaipur" -> "2025-03-16"; null for other keys. */
    private fun tripDate(key: String): String? =
        key.takeIf { it.startsWith("trip:") }?.removePrefix("trip:")?.substringBefore(':')?.takeIf { it.isNotEmpty() }

    /**
     * Other saved keys that name the same trip: the old "trip:<firstDate>" key, and keys from the
     * other abroad setting ("trip:<firstDate>:thailand" vs "trip:<firstDate>:bangkok"). Trips never
     * share a first day, so the first day identifies the trip.
     */
    fun aliases(key: String, saved: Collection<String>): List<String> {
        val date = tripDate(key) ?: return emptyList()
        return saved.filter { it != key && tripDate(it) == date }.sortedWith(compareBy<String> { it.count { c -> c == ':' } }.thenBy { it })
    }

    /** The owner's name for [group]: its own key first, then a name saved under an older key. */
    fun customName(group: SmartGroup, names: Map<String, String>): String? =
        names[group.key] ?: if (group.kind != GroupKind.TRIP) null else aliases(group.key, names.keys).firstNotNullOfOrNull { names[it] }
}
