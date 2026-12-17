package app.selects.mobile.library

import java.time.ZoneId
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.AlbumNaming
import app.selects.mobile.cleanup.CleanupGroup
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.JourneyNaming
import app.selects.mobile.trips.OfflinePlaces
import app.selects.mobile.trips.SmartGroup
import app.selects.mobile.trips.SmartGrouping
import app.selects.mobile.story.StoryBudget
import app.selects.mobile.HomeTown

/**
 * Groups [photos] into trips, journeys and months, named from the offline [index] (null before it
 * has loaded); also whether the owner's home is known.
 */
internal fun groupTrips(photos: List<Photo>, zone: ZoneId, index: OfflinePlaces?, towns: List<HomeTown>, byCity: Boolean): Pair<List<SmartGroup>, Boolean> {
    val plan =
        SmartGrouping.plan(
            photos,
            zone,
            { lat, lon -> index?.lookup(lat, lon)?.place?.country },
            towns.map { it.latitude to it.longitude },
            { lat, lon -> index?.lookup(lat, lon)?.place?.name },
            byCity,
        )
    val home = plan.homeCountries.firstOrNull() ?: index?.homeCountry(photos)
    val named =
        plan.groups.map { group ->
            if (index == null) group
            else AlbumNaming.name(group) { index.labelFor(it, home) }
        }
    // A journey is named from its trips: their state, part of India, or part of the world.
    val byKey = named.associateBy { it.key }
    val groups =
        named.map { group ->
            if (group.kind != GroupKind.JOURNEY) group
            else {
                val stops = group.chapters.mapNotNull(byKey::get).map { trip -> JourneyNaming.stop(trip) { lat, lon -> index?.lookup(lat, lon)?.place } }
                group.copy(place = JourneyNaming.title(stops, plan.homeCountries))
            }
        }
    return groups to plan.homeKnown
}

/** Per trip: photos that repeat one of its best ("beyond the story"). */
internal fun storyPiles(albums: List<Album>, culls: Map<String, TripCull>): List<CleanupGroup> =
    StoryBudget.piles(
        albums.filter { it.group.kind == GroupKind.TRIP }.mapNotNull { a ->
            val c = culls[a.key] ?: return@mapNotNull null
            StoryBudget.Trip(a.key, a.title, a.photos, c.best.map { it.photo.id }.toSet(), c.review.map { it.photo.id }.toSet())
        },
        embedding = { id -> culls.values.firstNotNullOfOrNull { it.signals[id]?.embedding } },
        people = { id -> culls.signalsOf(id)?.let { sig -> sig.people?.toSet() ?: if (sig.faces == 0) emptySet() else null } },
    )
