package app.selects.mobile

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CrashLogTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun everyErrorIsKeptWithItsStackUpToTwenty() {
        repeat(23) { LastCrash.note(context, IllegalStateException("number $it"), 1_765_000_000_000 + it * 60_000L, "faces-infer") }
        val kept = LastCrash.errors(context)
        assertEquals(20, kept.size)
        assertTrue(kept.first().detail, "number 3" in kept.first().detail && "faces-infer" in kept.first().detail)
        assertTrue(kept.last().trace!!.contains("CrashLogTest"))
        // The one-line summary still shows the newest.
        assertTrue("number 22" in LastCrash.line(context)!!)
    }

    @Test
    fun androidsRecordOfOurCrashTakesOurStack() {
        val ours = listOf(LastCrash.Entry(1_000_000, "Error in the app", "NullPointerException, Faces.kt:12", "at app.selects..."))
        val system =
            listOf(
                LastCrash.Entry(1_002_000, "Error in the app", "on screen", null) to true,
                LastCrash.Entry(900_000, "Closed for memory", "in the background, 822 MB in use", null) to false,
            )
        val merged = LastCrash.merge(ours, system)
        assertEquals(2, merged.size)
        assertEquals("NullPointerException, Faces.kt:12, on screen", merged[0].detail)
        assertEquals("at app.selects...", merged[0].trace)
        assertNull(merged[1].trace)
        // An error Android did not record stays on its own.
        assertEquals(3, LastCrash.merge(ours, system.drop(1) + (LastCrash.Entry(5_000_000, "Error in the app", "", null) to true)).size)
    }

    @Test
    fun twoCrashesCloseTogetherEachGetTheirOwnStack() {
        val ours = listOf(
            LastCrash.Entry(1_000_000, "Error in the app", "first", "stack 1"),
            LastCrash.Entry(1_005_000, "Error in the app", "second", "stack 2"),
        )
        // Newest first, as Android lists them; both are within ten seconds of both errors.
        val system = listOf(
            LastCrash.Entry(1_006_000, "Error in the app", "", null) to true,
            LastCrash.Entry(1_001_000, "Error in the app", "", null) to true,
        )
        val merged = LastCrash.merge(ours, system)
        assertEquals(2, merged.size)
        assertEquals("stack 2", merged.single { it.at == 1_006_000L }.trace)
        assertEquals("stack 1", merged.single { it.at == 1_001_000L }.trace)
    }
}
