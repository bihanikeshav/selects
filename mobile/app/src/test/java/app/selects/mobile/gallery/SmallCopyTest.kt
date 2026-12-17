package app.selects.mobile.gallery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmallCopyTest {
    @Test
    fun theTinyCopyFromInsideAFileIsNotUsed() {
        assertTrue(SmallCopy.onlyTiny(250, 187))
        assertFalse("the right shape does not help", SmallCopy.usable(250, 187, 512, 4.0 / 3))
        assertFalse(SmallCopy.onlyTiny(512, 384))
        assertTrue(SmallCopy.usable(512, 384, 512, 4.0 / 3))
    }
}
