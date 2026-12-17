package app.selects.mobile

import androidx.compose.runtime.MutableState
import app.selects.mobile.db.Photo

/** Screens above the three tabs. Stored as strings so they survive rotation. */
internal sealed interface Route {
    data class Album(val key: String) : Route

    data class Viewer(val key: String, val index: Int) : Route

    data object Folders : Route

    data object Models : Route

    data class Photos(val ids: List<Long>, val index: Int) : Route

    data class Review(val key: String) : Route

    data class Story(val key: String) : Route

    data class Rejected(val key: String) : Route

    data class Burst(val key: String, val index: Int) : Route

    data object Settings : Route

    /** Months and folders: everything that is not a trip. */
    data object Everyday : Route


    /** Google Photos, a batch at a time; [GoogleList] is one side of the sort: keep, remove or wait. */
    data object Google : Route

    data class GoogleList(val kind: String) : Route

    data object HomeTowns : Route

    data object Search : Route

    data class Person(val id: Long) : Route

    /** Photos without the people who matter. */
    data object Without : Route

    /** Putting names to faces. */
    data object Who : Route

    data class Flipbook(val id: Long) : Route

    data class OnlyThem(val id: Long) : Route

    data class CleanKind(val kind: String, val deep: Boolean) : Route

    data class Space(val kind: String) : Route

    /** "Tap the ones you like" for one trip, or (empty key) the latest trips. */
    data class Taste(val key: String) : Route

    /** The photos the owner's taste is learned from. */
    data object Liked : Route

    data class Carousel(val key: String) : Route

    data class Friends(val key: String) : Route

    data class Friend(val key: String, val id: Long) : Route
}

internal fun encode(route: Route) =
    when (route) {
        is Route.Album -> "album|${route.key}"
        is Route.Viewer -> "viewer|${route.index}|${route.key}"
        Route.Folders -> "folders"
        Route.Models -> "models"
        is Route.Photos -> "photos|${route.index}|${route.ids.joinToString(",")}"
        is Route.Review -> "review|${route.key}"
        is Route.Story -> "story|${route.key}"
        is Route.Rejected -> "rejected|${route.key}"
        is Route.Burst -> "burst|${route.index}|${route.key}"
        Route.Settings -> "settings"
        Route.Liked -> "liked"
        Route.Google -> "google"
        is Route.GoogleList -> "googlelist|${route.kind}"
        Route.Everyday -> "everyday"
        Route.HomeTowns -> "hometowns"
        Route.Search -> "search"
        is Route.Person -> "person|${route.id}"
        Route.Without -> "without"
        Route.Who -> "who"
        is Route.Flipbook -> "flipbook|${route.id}"
        is Route.OnlyThem -> "only|${route.id}"
        is Route.CleanKind -> "clean|${if (route.deep) 1 else 0}|${route.kind}"
        is Route.Space -> "space|${route.kind}"
        is Route.Taste -> "taste|${route.key}"
        is Route.Carousel -> "carousel|${route.key}"
        is Route.Friends -> "friends|${route.key}"
        is Route.Friend -> "friend|${route.id}|${route.key}"
    }

internal fun decode(value: String): Route? {
    val parts = value.split('|', limit = 3)
    return when (parts[0]) {
        "album" -> Route.Album(parts[1])
        "viewer" -> Route.Viewer(parts[2], parts[1].toInt())
        "folders" -> Route.Folders
        "models" -> Route.Models
        "photos" -> Route.Photos(parts[2].split(',').mapNotNull { it.toLongOrNull() }, parts[1].toInt())
        "review" -> Route.Review(parts[1])
        "story" -> Route.Story(parts[1])
        "rejected" -> Route.Rejected(parts[1])
        "burst" -> Route.Burst(parts[2], parts[1].toInt())
        "settings" -> Route.Settings
        "everyday" -> Route.Everyday
        "hometowns" -> Route.HomeTowns
        "search" -> Route.Search
        // Once a screen of its own; now only the People tab.
        "people" -> null
        "person" -> parts[1].toLongOrNull()?.let { Route.Person(it) }
        "without" -> Route.Without
        "who" -> Route.Who
        "flipbook" -> parts[1].toLongOrNull()?.let { Route.Flipbook(it) }
        "only" -> parts[1].toLongOrNull()?.let { Route.OnlyThem(it) }
        "clean" -> Route.CleanKind(parts[2], parts[1] == "1")
        "space" -> Route.Space(parts[1])
        "liked" -> Route.Liked
        "google" -> Route.Google
        "googlelist" -> Route.GoogleList(parts[1])
        "taste" -> Route.Taste(parts.getOrElse(1) { "" })
        "carousel" -> Route.Carousel(parts[1])
        "friends" -> Route.Friends(parts[1])
        "friend" -> parts[1].toLongOrNull()?.let { Route.Friend(parts[2], it) }
        else -> null
    }
}

/** The screens above the tabs, kept as their saved strings. */
internal class Nav(private val stack: MutableState<List<String>>, private val show: (List<Photo>) -> Unit) {
    fun push(route: Route) {
        stack.value = stack.value + encode(route)
    }

    fun pop() {
        stack.value = stack.value.dropLast(1)
    }

    // The viewer finds photos by id; lists from outside the albums (search words, RAW files)
    // are remembered so it can.
    fun openPhotos(photos: List<Photo>, index: Int) {
        show(photos)
        push(Route.Photos(photos.map { it.id }, index))
    }
}
