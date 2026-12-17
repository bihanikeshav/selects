package app.selects.mobile.ml

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The NPU can't be piled on, and a model that died mid-compile never gets the NPU again by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NpuGuardTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun fresh() {
        context.getSharedPreferences("npu_guard", Context.MODE_PRIVATE).edit().clear().commit()
        NpuGuard.newProcess()
    }

    @Test
    fun gateSerialisesCompiles() {
        val inside = AtomicInteger(0)
        val most = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(6)
        val start = CountDownLatch(1)
        repeat(6) { i ->
            pool.execute {
                start.await()
                NpuGuard.compile(context, "model$i") {
                    most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                    Thread.sleep(20)
                    inside.decrementAndGet()
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(1, most.get())
    }

    @Test
    fun cleanCompileLeavesNoMarker() {
        NpuGuard.compile(context, "clip") { }
        runCatching { NpuGuard.compile(context, "faces") { error("QNN said no") } }
        NpuGuard.newProcess()
        assertFalse(NpuGuard.unsafe(context, "clip"))
        assertFalse(NpuGuard.unsafe(context, "faces"))
    }

    @Test
    fun markerFromADeadProcessMeansCpu() {
        // The process (or phone) died inside the compile: the marker was committed, never cleared.
        context.getSharedPreferences("npu_guard", Context.MODE_PRIVATE).edit().putBoolean("npu_attempt:clip", true).commit()
        NpuGuard.newProcess()
        assertTrue(NpuGuard.unsafe(context, "clip"))
        assertFalse(NpuGuard.unsafe(context, "faces"))
        assertEquals(setOf("clip"), NpuGuard.unsafeModels(context))
        assertEquals(listOf(Accelerator.GPU, Accelerator.CPU), Engines.allowed(Accelerator.entries, NpuGuard.unsafe(context, "clip")))
        assertEquals(Accelerator.entries.toList(), Engines.allowed(Accelerator.entries, NpuGuard.unsafe(context, "faces")))
        // Still off in the next process, until the owner re-enables it.
        NpuGuard.newProcess()
        assertTrue(NpuGuard.unsafe(context, "clip"))
        NpuGuard.reenable(context, "clip")
        assertFalse(NpuGuard.unsafe(context, "clip"))
    }

    @Test
    fun markerIsCommittedBeforeTheCompile() {
        NpuGuard.compile(context, "clip") {
            val marker = context.getSharedPreferences("npu_guard", Context.MODE_PRIVATE).getString("npu_attempt:clip", null)
            assertEquals(android.os.Process.myPid(), NpuGuard.attempt(marker)?.pid)
        }
    }

    @Test
    fun testAllRunsOneModelAtATime() = runBlocking {
        val running = AtomicInteger(0)
        val most = AtomicInteger(0)
        val order = mutableListOf<String>()
        sequentially(listOf("a", "b", "c")) { id ->
            most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            // Work that would overlap if the runner launched them all at once.
            listOf(async { delay(10) }).awaitAll()
            order += id
            running.decrementAndGet()
        }
        assertEquals(1, most.get())
        assertEquals(listOf("a", "b", "c"), order)
    }

    @Test
    fun aGraphicsChipCrashLeavesTheAiChipOn() {
        context.getSharedPreferences("npu_guard", Context.MODE_PRIVATE).edit().putBoolean("npu_attempt:clip" + NpuGuard.GPU, true).commit()
        NpuGuard.newProcess()
        assertTrue(NpuGuard.unsafe(context, "clip" + NpuGuard.GPU))
        org.junit.Assert.assertFalse(NpuGuard.unsafe(context, "clip"))
        org.junit.Assert.assertEquals(listOf(Accelerator.NPU, Accelerator.CPU), Engines.allowed(Accelerator.entries, npuUnsafe = false, gpuUnsafe = true))
        org.junit.Assert.assertEquals(listOf(Accelerator.CPU), Engines.allowed(Accelerator.entries, npuUnsafe = true, gpuUnsafe = true))
    }

    @Test
    fun theSpeedTestHoldsFewLargePhotos() {
        fun mb(size: Int) = SpeedTest.kept(InputSpec("image", size, size), 20) * 12L * size * size / (1024 * 1024)
        for (size in listOf(112, 224, 448, 1024)) assertTrue("$size", mb(size) <= 32 && SpeedTest.kept(InputSpec("image", size, size), 20) >= 1)
    }

    @Test
    fun theSpeedTestWaitsForPhotoAndFaceReading() {
        assertTrue(BUSY_WORK.containsAll(listOf(app.selects.mobile.SMARTS_WORK, app.selects.mobile.faces.Faces.WORK)))
    }

    @Test
    fun closedForMemoryWhileLoadingLeavesTheChipOn() {
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(am)
        fun exit(pid: Int, reason: Int) =
            shadow.addApplicationExitInfo(org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setPid(pid).setReason(reason).setTimestamp(pid.toLong()).build())
        exit(101, android.app.ApplicationExitInfo.REASON_LOW_MEMORY)
        exit(102, android.app.ApplicationExitInfo.REASON_CRASH_NATIVE)
        context.getSharedPreferences("npu_guard", Context.MODE_PRIVATE).edit()
            .putInt("npu_attempt:face-detect", 101)
            .putInt("npu_attempt:face-embed", 102)
            .putInt("npu_attempt:clip", 103)
            .commit()
        NpuGuard.newProcess()
        // Android closed it for memory: not the chip. A native crash, or no record at all (the phone went down): the chip.
        assertFalse(NpuGuard.unsafe(context, "face-detect"))
        assertTrue(NpuGuard.unsafe(context, "face-embed"))
        assertTrue(NpuGuard.unsafe(context, "clip"))
    }

    @Test
    fun theExitIsTheOneAfterTheAttempt() {
        val low = android.app.ApplicationExitInfo.REASON_LOW_MEMORY
        val crash = android.app.ApplicationExitInfo.REASON_CRASH_NATIVE
        val attempt = NpuGuard.Attempt(101, 1_000L)
        // An earlier process with the same id was closed for memory; this one crashed.
        assertEquals(crash, NpuGuard.reason(attempt, listOf(NpuGuard.Exit(101, 2_000L, crash), NpuGuard.Exit(101, 500L, low))))
        // Only the earlier process left a record: no word on this one, so the chip is blamed.
        assertEquals(null, NpuGuard.reason(attempt, listOf(NpuGuard.Exit(101, 500L, low))))
        assertTrue(NpuGuard.blameChip(NpuGuard.reason(attempt, listOf(NpuGuard.Exit(101, 500L, low)))))
        assertEquals(null, NpuGuard.reason(null, listOf(NpuGuard.Exit(101, 2_000L, low))))
        assertEquals(101, NpuGuard.attempt("101@1000")?.pid)
        assertEquals(1_000L, NpuGuard.attempt("101@1000")?.at)
        assertEquals(null, NpuGuard.attempt(true))
    }

    @Test
    fun chipsTurnedOffStayOff() {
        context.getSharedPreferences("npu_guard", Context.MODE_PRIVATE).edit().putStringSet("npu_unsafe", setOf("face-detect" + NpuGuard.GPU)).commit()
        NpuGuard.newProcess()
        assertTrue(NpuGuard.unsafe(context, "face-detect" + NpuGuard.GPU))
    }
}
