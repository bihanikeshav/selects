package app.selects.mobile.work

import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.WorkInfo
import app.selects.mobile.ui.whenWorked
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JobsTest {
    private val idle = Jobs.Phone(charging = false, low = false, wifi = false, celsius = 31f)
    private val none = Constraints.NONE

    private fun id(key: String) = UUID.nameUUIDFromBytes(key.toByteArray())

    private fun now(vararg infos: Pair<String, Pair<WorkInfo.State, Constraints>>, steps: Map<String, Jobs.Step> = emptyMap(), phone: Jobs.Phone = idle, paused: Boolean = false) =
        Jobs.now(infos.map { (key, i) -> Jobs.Info(key, id(key), i.first, i.second) }, steps.mapKeys { id(it.key) }, phone, paused) { if (it == "faces") 5 else 0 }

    @Test
    fun aRunningJobSaysHowFarItIs() {
        val n = now("faces" to (WorkInfo.State.RUNNING to none), steps = mapOf("faces" to Jobs.Step(1240, 2786, false)))
        assertEquals("Working", n.word)
        assertEquals("%,d of %,d".format(1240, 2786), n.running.single().detail)
        assertEquals(1240f / 2786, n.running.single().fraction!!, .001f)
        assertTrue(n.earlier.isEmpty())
        assertEquals("45%", now("models" to (WorkInfo.State.RUNNING to none), steps = mapOf("models" to Jobs.Step(45, 100, false))).running.single().detail)
    }

    @Test
    fun modelsFetchedTogetherCountTogether() {
        val (a, b) = id("a") to id("b")
        val infos = listOf(a, b).map { Jobs.Info("models", it, WorkInfo.State.RUNNING) }
        val n = Jobs.now(infos, mapOf(a to Jobs.Step(100, 100, false), b to Jobs.Step(20, 100, false)), idle, false) { 0 }
        assertEquals("60%", n.running.single().detail)
    }

    @Test
    fun pausedWorkSaysSo() {
        val n = now("text" to (WorkInfo.State.ENQUEUED to none), paused = true)
        assertEquals("Paused", n.word)
        assertEquals("Paused", n.waiting.single().detail)
    }

    @Test
    fun aHotPhoneWaits() {
        val n = now("smarts" to (WorkInfo.State.RUNNING to none), steps = mapOf("smarts" to Jobs.Step(1, 2, true)))
        assertEquals("Waiting", n.word)
        assertEquals("1 of 2. Waiting for the phone to cool", n.running.single().detail)
    }

    @Test
    fun aWaitingJobSaysForWhat() {
        fun why(c: Constraints, phone: Jobs.Phone = idle) = now("looks" to (WorkInfo.State.ENQUEUED to c), phone = phone).waiting.single().detail
        val charger = Constraints.Builder().setRequiresCharging(true).build()
        assertEquals("Waits for the charger", why(charger))
        assertEquals("Waits for its turn", why(charger, idle.copy(charging = true)))
        assertEquals("Waits until the battery is fuller", why(Constraints.Builder().setRequiresBatteryNotLow(true).build(), idle.copy(low = true)))
        assertEquals("Waits for Wi-Fi", why(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()))
    }

    @Test
    fun withNothingToDoItSaysWhenItLastWorked() {
        assertEquals("Done", now("faces" to (WorkInfo.State.SUCCEEDED to none)).word)
        assertEquals("Paused", now(paused = true).word)
        assertEquals(listOf("faces"), now().earlier.map { it.key })
        val today = LocalDate.of(2026, 12, 14)
        fun at(day: Int) = whenWorked(LocalDateTime.of(2026, 12, day, 2, 14).toInstant(ZoneOffset.UTC).toEpochMilli(), today, ZoneOffset.UTC)
        assertEquals(listOf("02:14", "Yesterday"), listOf(at(14), at(13)))
        assertTrue(at(9).startsWith("9 "))
    }
}
