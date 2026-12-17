package app.selects.mobile.work

import androidx.test.core.app.ApplicationProvider
import app.selects.mobile.work.Heat.Level.COOL
import app.selects.mobile.work.Heat.Level.HOT
import app.selects.mobile.work.Heat.Level.WARM
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeatTest {
    private val context: android.content.Context = ApplicationProvider.getApplicationContext()

    @Test
    fun aWarmPhoneWorksLessAndAHotOneWaits() {
        assertEquals(COOL, Heat.level(34f, 0))
        assertEquals(COOL, Heat.level(null, 0))
        assertEquals(WARM, Heat.level(38.5f, 0))
        assertEquals(WARM, Heat.level(34f, 1))
        assertEquals(HOT, Heat.level(41f, 0))
        assertEquals(HOT, Heat.level(30f, 2))
        assertEquals("not started again at once", HOT, Heat.level(39f, 0, waiting = true))
        assertEquals(COOL, Heat.level(37f, 0, waiting = true))
    }

    private var slept = emptyList<Long>()

    private var ended = 0

    private fun rest(worked: Long, vararg levels: Heat.Level, until: Long = Long.MAX_VALUE, stop: () -> Boolean = { Work.paused(context) }): Int = runBlocking {
        val next = ArrayDeque(levels.toList())
        var told = 0
        Heat.rest(context, worked, until, stop, { next.removeFirst() }, { slept = slept + it }) { if (it) told++ else ended++ }
        told
    }

    @Test
    fun workGoesOnOnceThePhoneIsCool() {
        assertEquals("told once", 1, rest(2_000, HOT, HOT, COOL))
        assertEquals(listOf(30_000L, 30_000L), slept)
        assertEquals("and told when it is over", 1, ended)
    }

    @Test
    fun aWarmPhoneRestsAsLongAsItWorked() {
        assertEquals(0, rest(3_000, WARM))
        assertEquals(listOf(3_000L), slept)
        rest(500, COOL)
        assertEquals(1, slept.size)
    }

    @Test
    fun pausingEndsTheWait() {
        context.getSharedPreferences("tasks", 0).edit().putBoolean("paused", true).apply()
        rest(0, HOT, HOT)
        assertEquals(0, slept.size)
        // Shrinking was started by hand: it is not paused with the rest, and still waits.
        rest(0, HOT, HOT, COOL, stop = { false })
        assertEquals(2, slept.size)
        Work.clearPause(context)
    }

    @Test
    fun theWaitEndsWithTheTimeThereIs() {
        rest(9_000, HOT, HOT, until = System.currentTimeMillis() - 1)
        assertEquals(emptyList<Long>(), slept)
        rest(9_000, WARM, until = System.currentTimeMillis() + 2_000)
        assertTrue(slept.single() <= 2_000)
    }
}
