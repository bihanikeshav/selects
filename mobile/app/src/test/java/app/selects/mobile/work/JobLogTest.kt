package app.selects.mobile.work

import app.selects.mobile.util.writeWhole
import android.net.Uri
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import app.selects.mobile.video.Replacements

/** A new [JobLog] stands for the app started again after it was closed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JobLogTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun log(job: String = "a") = JobLog(context, "test", job)

    @Before
    fun clean() {
        File(context.filesDir, "job-test.json").delete()
        File(context.filesDir, "replacements.json").delete()
    }

    @Test
    fun goesOnAfterWhatIsDone() {
        log().apply {
            assertTrue(begin(1))
            end(1)
            assertTrue(begin(2))
        }
        log().apply {
            assertTrue(finished(1))
            assertFalse(finished(2))
            assertTrue(begin(2))
            end(2)
            close()
        }
        assertFalse(log().finished(1))
    }

    @Test
    fun anotherJobStartsFresh() {
        log().apply {
            begin(1)
            end(1)
        }
        assertFalse(log("b").finished(1))
    }

    @Test
    fun aCopyThatWasNotedIsNotMadeAgain() {
        val copy = Uri.parse("content://media/external/video/media/90")
        log().apply {
            begin(1)
            saving(copy)
        }
        Replacements.record(context, 1, "o", copy, 10, Replacements.VIDEO)
        assertTrue(log().finished(1))
        // Not noted: made again.
        log().apply {
            begin(2)
            saving(Uri.parse("content://media/external/video/media/91"))
        }
        assertFalse(log().finished(2))
    }

    @Test
    fun givesUpOnWhatStopsTheAppEveryTime() {
        repeat(JobLog.TRIES) { assertTrue(log().begin(1)) }
        assertFalse(log().begin(1))
        // Stopped in an orderly way, however often, is nothing against it.
        repeat(JobLog.TRIES * 2) { log("b").apply { assertTrue(begin(1)); paused() } }
    }

    @Test
    fun aFileIsWholeOrAsItWas() {
        val file = File(context.filesDir, "whole.json").apply { writeText("old") }
        writeWhole(file, "new")
        assertEquals("new", file.readText())
        assertFalse(File(file.path + ".tmp").exists())
    }

    @Test
    fun theOutcomesSoFarAreNotForgotten() {
        log().apply {
            begin(1)
            end(1, "kept")
            begin(2)
        }
        log().apply {
            assertEquals(1, count("kept"))
            begin(2)
            end(2, "kept")
            assertEquals(2, count("kept"))
            assertEquals(0, count("failed"))
        }
        assertEquals(0, log("b").count("kept"))
    }
}
