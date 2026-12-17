package app.selects.mobile.faces

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The photo models that stood aside for a face pass are started once by it, even after the app was closed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmartsWaitingTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun fresh() {
        context.getSharedPreferences("tasks", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun theWordIsSavedAndTakenOnce() {
        assertFalse(Faces.takeSmartsWaiting(context))
        Faces.smartsWait(context)
        // Saved: a new process reads it from the file.
        assertTrue(context.getSharedPreferences("tasks", Context.MODE_PRIVATE).getBoolean("smarts_waiting", false))
        assertTrue(Faces.takeSmartsWaiting(context))
        assertFalse(Faces.takeSmartsWaiting(context))
    }
}
