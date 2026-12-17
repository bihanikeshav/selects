package app.selects.mobile.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A graphics-chip model is opened, run and closed on the one thread that opened it, whoever calls. */
class OwnThreadTest {
    private class Fake : Engine {
        val threads = mutableListOf<Thread>()
        override val accelerator = Accelerator.GPU
        override val loadMs = 1.0

        init {
            threads += Thread.currentThread()
        }

        override fun run(input: FloatArray): FloatArray {
            threads += Thread.currentThread()
            if (input.isEmpty()) throw IllegalStateException("empty")
            return input
        }

        override fun close() {
            threads += Thread.currentThread()
        }
    }

    @Test
    fun everyCallRunsOnTheThreadThatOpenedIt() {
        lateinit var fake: Fake
        val engine = OwnThread.open("test") { Fake().also { fake = it } }
        engine.run(floatArrayOf(1f))
        // From other threads too, as a kept model is used by the next job.
        val other = Thread { engine.run(floatArrayOf(2f)) }.apply { start(); join() }
        engine.close()
        assertEquals(4, fake.threads.size)
        assertEquals(1, fake.threads.toSet().size)
        assertTrue(fake.threads.none { it === Thread.currentThread() || it === other })
    }

    @Test
    fun aFailureIsThrownAsItIs() {
        val engine = OwnThread.open("test") { Fake() }
        try {
            engine.run(FloatArray(0))
            fail()
        } catch (error: IllegalStateException) {
            assertEquals("empty", error.message)
        }
        engine.close()
    }
}
