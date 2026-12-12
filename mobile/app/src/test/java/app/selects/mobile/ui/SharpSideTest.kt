package app.selects.mobile.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SharpSideTest {
    @Test
    fun aCroppedPhotoStillHasAPixelForEveryPixelShown() {
        // A wide photo in the tall picture at the top of a trip keeps only part of its width.
        val wide = sharpSide(1.5, 1080, 1350)
        assertTrue("$wide", wide / 1.5 >= 1350)
        val tall = sharpSide(0.75, 1080, 600)
        assertTrue("$tall", tall * 0.75 >= 1080)
        assertEquals(0, sharpSide(1.5, 0, 0))
        // Not measured yet: enough for a wide photo as well as a tall one.
        assertTrue(sharpSide(0.0, 800, 1000) * 9 / 16 >= 1000)
        assertEquals("never more than a screen can use", 2560, sharpSide(3.0, 1440, 1800))
    }
}
