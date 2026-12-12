package app.selects.mobile.ui

import org.junit.Assert.assertTrue
import org.junit.Test

class PinchTest {
    @Test
    fun aSwapNeverLandsPastTheWayBack() {
        // After swapping from n to n-1 columns, the carried-over scale must not already be past the
        // point that swaps back, or a still pinch would flicker between the two layouts.
        for (n in 3..7) {
            val landed = swapAt(n, n - 1) / (n.toFloat() / (n - 1))
            assertTrue("$n in", landed > swapAt(n - 1, n))
            val back = swapAt(n - 1, n) / ((n - 1).toFloat() / n)
            assertTrue("$n out", back < swapAt(n, n - 1))
        }
    }
}
