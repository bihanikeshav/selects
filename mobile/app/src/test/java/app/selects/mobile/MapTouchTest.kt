package app.selects.mobile

import android.content.Context
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.selects.mobile.ui.SelectsTheme
import app.selects.mobile.ui.TripMapView
import java.io.File
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.selects.mobile.db.Photo
import app.selects.mobile.trips.GroupKind
import app.selects.mobile.trips.SmartGroup
import app.selects.mobile.trips.Visited
import app.selects.mobile.trips.WorldMap
import app.selects.mobile.library.Album

/** A finger on the map: a country that is not lit yet offers to be marked, and stays marked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapTouchTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun trip(id: Long, title: String, lat: Double, lon: Double): Album {
        val photos = (0 until 5L).map { Photo(id * 100 + it, "u$id-$it", "p", "ready", null, null, null, "unreviewed", null, taken = 1, latitude = lat, longitude = lon) }
        return Album(SmartGroup("trip:$id", GroupKind.TRIP, photos, "May", "May"), title, "", "", photos.take(1), 2025, false)
    }

    @Test
    fun aTapMarksACountryAndAnotherTakesItOff() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val map = WorldMap.read(GZIPInputStream(File("src/main/assets/map.bin").inputStream()))
        val trips = listOf(trip(1, "Luxor", 25.69, 32.64), trip(2, "Delhi", 28.6, 77.2))
        compose.setContent {
            SelectsTheme { TripMapView(trips, trips, emptyList(), { null }, PaddingValues(top = 80.dp, bottom = 100.dp), {}, {}, preloaded = map) }
        }
        compose.waitForIdle()
        compose.onNodeWithText("2 trips · 2 countries · 2 states").assertExists()

        // A tap, then one year and back, must not leave the map deaf to the next tap.
        fun tap(down: Float) {
            compose.onNodeWithContentDescription("Map of 2 trips").performTouchInput { click(Offset(width * 0.5f, height * down)) }
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        tap(0.4f)
        tap(0.4f)
        compose.onNodeWithText("2025").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("All years").performClick()
        compose.waitForIdle()

        // Down the line between Egypt and India: Kazakhstan, Uzbekistan, Turkmenistan, Iran, Saudi Arabia, Oman.
        val canvas = compose.onNodeWithContentDescription("Map of 2 trips")
        for (down in listOf(0.40f, 0.45f, 0.5f, 0.55f, 0.6f)) {
            canvas.performTouchInput { click(Offset(width * 0.5f, height * down)) }
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            if (compose.onAllNodesWithText("Mark as visited").fetchSemanticsNodes().isNotEmpty()) break
        }
        compose.onNodeWithText("Mark as visited").performClick()
        compose.waitForIdle()
        val marked = Visited.marked(context)
        assertEquals(1, marked.size)
        assertTrue("$marked", marked.single().country in setOf("KZ", "UZ", "TM", "IR", "SA", "OM"))
        compose.onNodeWithText("On your travel record").assertExists()
        compose.onNodeWithText("Remove").performClick()
        compose.waitForIdle()
        assertTrue(Visited.marked(context).isEmpty())
    }
}
