package app.selects.mobile.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A model on a chip is loaded once, shared, and closed only after it has gone unused for a while. */
class KeptTest {
    private class Fake(override val accelerator: Accelerator) : Engine {
        var closed = false
        var runs = 0
        override val loadMs = 1.0

        override fun run(input: FloatArray): FloatArray {
            runs++
            return input
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun aChipModelStaysLoadedBetweenPasses() {
        val engine = Fake(Accelerator.GPU)
        val first = Kept.keep("detect-a", engine)
        first.run(floatArrayOf(1f))
        first.close()
        first.close() // A second close changes nothing.
        // The next pass gets the same loaded model, not a new one.
        val second = Kept.take("detect-a")!!
        // Nothing was loaded for it: no load time is claimed.
        assertEquals(1.0, first.loadMs, 0.0)
        assertEquals(0.0, second.loadMs, 0.0)
        second.run(floatArrayOf(1f))
        assertEquals(2, engine.runs)
        assertFalse(engine.closed)
        second.close()
        // Used again within the idle time: still loaded.
        Kept.sweep(Kept.now() + 1_000)
        assertFalse(engine.closed)
        Kept.sweep(Kept.now() + Kept.IDLE_MS + 1_000)
        assertTrue(engine.closed)
        assertNull(Kept.take("detect-a"))
    }

    @Test
    fun aModelInUseIsNeverClosed() {
        val engine = Fake(Accelerator.NPU)
        val held = Kept.keep("embed-b", engine)
        Kept.sweep(Kept.now() + 10 * Kept.IDLE_MS)
        assertFalse(engine.closed)
        held.close()
        Kept.sweep(Kept.now() + Kept.IDLE_MS + 1_000)
        assertTrue(engine.closed)
    }

    @Test
    fun theMainProcessorIsNotKept() {
        val engine = Fake(Accelerator.CPU)
        val opened = Kept.keep("cpu-c", engine)
        assertSame(engine, opened)
        assertNull(Kept.take("cpu-c"))
        opened.close()
        assertTrue(engine.closed)
    }
}
