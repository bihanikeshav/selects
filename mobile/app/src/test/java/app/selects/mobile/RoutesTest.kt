package app.selects.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Routes are saved as strings across rotation and process death: the strings must never change. */
class RoutesTest {
    private val key = "trip:2025-03-01:Goa"

    private val all: Map<Route, String> =
        mapOf(
            Route.Album(key) to "album|$key",
            Route.Viewer(key, 3) to "viewer|3|$key",
            Route.Folders to "folders",
            Route.Models to "models",
            Route.Photos(listOf(4L, 5L, 6L), 1) to "photos|1|4,5,6",
            Route.Review(key) to "review|$key",
            Route.Story(key) to "story|$key",
            Route.Rejected(key) to "rejected|$key",
            Route.Burst(key, 2) to "burst|2|$key",
            Route.Settings to "settings",
            Route.Everyday to "everyday",
            Route.Google to "google",
            Route.GoogleList("keep") to "googlelist|keep",
            Route.HomeTowns to "hometowns",
            Route.Search to "search",
            Route.Person(7) to "person|7",
            Route.Without to "without",
            Route.Who to "who",
            Route.Flipbook(8) to "flipbook|8",
            Route.OnlyThem(9) to "only|9",
            Route.CleanKind("blurry", true) to "clean|1|blurry",
            Route.CleanKind("blurry", false) to "clean|0|blurry",
            Route.Space("videos") to "space|videos",
            Route.Taste(key) to "taste|$key",
            Route.Taste("") to "taste|",
            Route.Liked to "liked",
            Route.Carousel(key) to "carousel|$key",
            Route.Friends(key) to "friends|$key",
            Route.Friend(key, 10) to "friend|10|$key",
        )

    @Test
    fun everyRouteKeepsItsString() {
        all.forEach { (route, text) -> assertEquals(text, encode(route)) }
    }

    @Test
    fun everyRouteComesBack() {
        all.keys.forEach { route -> assertEquals(route, decode(encode(route))) }
    }

    @Test
    fun aKeyWithBarsSurvivesWhereItIsLast() {
        assertEquals(Route.Viewer("a|b", 0), decode(encode(Route.Viewer("a|b", 0))))
        assertEquals(Route.Friend("a|b", 1), decode(encode(Route.Friend("a|b", 1))))
    }

    @Test
    fun oldAndUnknownStringsAreNull() {
        assertNull(decode("people"))
        assertNull(decode("nothing"))
        assertNull(decode("person|x"))
    }
}
