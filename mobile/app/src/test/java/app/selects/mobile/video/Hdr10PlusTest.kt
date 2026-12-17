package app.selects.mobile.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Hdr10PlusTest {
    // A prefix SEI (type 39) with one T.35 message: Samsung's HDR10+ header, then a few payload bytes.
    private val sei = byteArrayOf(0x4E, 0x01, 0x04, 0x08, 0xB5.toByte(), 0x00, 0x3C, 0x00, 0x01, 0x04, 0x01, 0x40, 0x80.toByte())
    private val vps = byteArrayOf(0x40, 0x01, 0x0C)
    private val slice = byteArrayOf(0x26, 0x01, 0xAF.toByte(), 0x12)

    private fun annexB(vararg nals: ByteArray) = nals.fold(ByteArray(0)) { acc, n -> acc + byteArrayOf(0, 0, 0, 1) + n }

    @Test
    fun recognisesSamsungsHdr10PlusMessage() {
        assertTrue(Hdr10Plus.isHdr10Plus(sei))
        // Mastering display colour volume (type 137) is HDR10's static data, not HDR10+.
        assertFalse(Hdr10Plus.isHdr10Plus(byteArrayOf(0x4E, 0x01, 0x89.toByte(), 0x18, 0, 0, 0, 0, 0, 0, 0, 0)))
        assertFalse(Hdr10Plus.isHdr10Plus(slice))
    }

    @Test
    fun putsTheMessageBeforeThePictureInEitherFraming() {
        val au = annexB(vps, slice)
        val units = Hdr10Plus.nals(Hdr10Plus.insert(au, sei))
        assertEquals(3, units.size)
        assertArrayEquals(vps, units[0])
        assertArrayEquals(sei, units[1])
        assertArrayEquals(slice, units[2])
        // MP4 framing: four-byte lengths.
        val mp4 = byteArrayOf(0, 0, 0, 4) + slice
        val back = Hdr10Plus.nals(Hdr10Plus.insert(mp4, sei))
        assertArrayEquals(sei, back[0])
        assertArrayEquals(slice, back[1])
    }

    @Test
    fun linesUpFramesWhenTheEncoderDroppedSomeAtTheEnd() {
        // Recorded at a slightly uneven rate, as phones do.
        val rnd = java.util.Random(4)
        val source = (0 until 376).runningFold(87_200L) { t, _ -> t + 30_000L + rnd.nextInt(7_000) }.take(376)
        // The copy: first frame moved to 0, the rest shifted, five dropped at the end.
        val copy = listOf(0L) + (1 until 371).map { source[it] + 117_000L }
        assertEquals(0, Hdr10Plus.shift(copy, source))
        // Dropped at the start instead.
        val late = (5 until 376).map { source[it] - 20_000L }
        assertEquals(5, Hdr10Plus.shift(late, source))
        // Half the frames (a 30 fps cap) is not the same frames.
        assertNull(Hdr10Plus.shift(source.filterIndexed { i, _ -> i % 2 == 0 }, source))
        // Perfectly even footage: no clue, so the frames are taken as dropped at the end.
        val even = (0 until 100).map { it * 33_333L }
        assertEquals(0, Hdr10Plus.shift(even.take(97), even))
    }
}
