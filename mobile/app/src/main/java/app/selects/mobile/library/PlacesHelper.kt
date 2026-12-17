package app.selects.mobile.library

import app.selects.mobile.db.Photo
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.OfflinePlaces
import app.selects.mobile.trips.SmartGroup
import app.selects.mobile.AppSettings
import app.selects.mobile.HomeTown

/** Place names from the offline index, and the owner's home towns. */
internal class PlacesHelper(core: LibraryCore) : LibraryPart(core) {
    /** The offline place index, once loaded. */
    var index: OfflinePlaces? = null

    /** The town most everyday (non-trip) photos were taken in. */
    fun detectedHome(index: OfflinePlaces, photos: List<Photo>, groups: List<SmartGroup>): String? {
        val inTrips = groups.filter { it.kind == GroupKind.TRIP }.flatMap { it.photos }.map { it.id }.toHashSet()
        val everyday = photos.filter { it.id !in inTrips && it.latitude != null && it.longitude != null }
        if (everyday.isEmpty()) return null
        val step = (everyday.size / 400).coerceAtLeast(1)
        return everyday
            .filterIndexed { i, _ -> i % step == 0 }
            .mapNotNull { index.lookup(it.latitude!!, it.longitude!!)?.place?.name }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
    }

    /** City-level name for story captions. */
    fun placeOf(photo: Photo): String? {
        val lat = photo.latitude ?: return null
        val lon = photo.longitude ?: return null
        return index?.lookup(lat, lon)?.place?.name
    }

    fun searchPlaces(query: String): List<OfflinePlaces.Place> = index?.search(query).orEmpty()

    fun describePlace(place: OfflinePlaces.Place): String = index?.describe(place) ?: place.name

    fun addHomeTown(place: OfflinePlaces.Place) {
        AppSettings.setHomeTowns(app, AppSettings.homeTowns(app) + HomeTown(place.name, place.latitude, place.longitude, place.country))
        refresh(force = true)
    }

    fun removeHomeTown(town: HomeTown) {
        AppSettings.setHomeTowns(app, AppSettings.homeTowns(app) - town)
        refresh(force = true)
    }
}
