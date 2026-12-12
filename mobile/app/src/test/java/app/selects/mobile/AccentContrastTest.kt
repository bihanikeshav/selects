package app.selects.mobile

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import app.selects.mobile.ui.DarkScheme
import app.selects.mobile.ui.LightScheme
import app.selects.mobile.ui.Logo
import app.selects.mobile.ui.accentStyle
import app.selects.mobile.ui.selectsColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The logo's four flat colours stay legible in both themes: WCAG 4.5:1 for every pairing the UI
 * draws (text on the canvas and panels, ink on every fill, the active tab on its pill).
 */
class AccentContrastTest {
    private fun ratio(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun check(what: String, a: Color, b: Color) {
        val r = ratio(a, b)
        println("ACCENT %s %.2f".format(what, r))
        assertTrue("$what is %.2f:1".format(r), r >= 4.5)
    }

    @Test
    fun logoColoursAreTheLogo() {
        assertEquals(Color(0xFFF5CF68), Logo.Yellow)
        assertEquals(Color(0xFF7AA7FF), Logo.Blue)
        assertEquals(Color(0xFF78DF93), Logo.Green)
        assertEquals(Color(0xFFFF7C78), Logo.Red)
        for (dark in listOf(true, false)) {
            // Buttons, selection and links carry no colour of their own.
            for (c in listOf(accentStyle(dark).fill, accentStyle(dark).text, selectsColors(dark).link, selectsColors(dark).info)) {
                val parts = listOf(c.red, c.green, c.blue)
                assertTrue("$c is not grey", parts.max() - parts.min() < 0.04f)
            }
            assertEquals(Logo.Green, selectsColors(dark).keep)
            assertEquals(Logo.Red, selectsColors(dark).going)
        }
    }

    @Test
    fun textColoursMeetAaInBothThemes() {
        for (dark in listOf(true, false)) {
            val scheme = if (dark) DarkScheme else LightScheme
            val a = accentStyle(dark)
            val c = selectsColors(dark)
            val tag = if (dark) "dark" else "light"
            // Text and icons on the canvas and on every panel they sit on.
            val grounds = listOf(scheme.background, scheme.surfaceContainerLow, scheme.surfaceContainer)
            for ((i, ground) in grounds.withIndex()) {
                check("$tag accent text/ground$i", a.text, ground)
                check("$tag link/ground$i", c.link, ground)
                check("$tag green text/ground$i", c.success, ground)
                check("$tag red text/ground$i", scheme.error, ground)
                check("$tag primary/ground$i", scheme.primary, ground)
            }
            check("$tag onPrimary/primary", scheme.onPrimary, scheme.primary)
            check("$tag onError/error", scheme.onError, scheme.error)
            check("$tag onTertiary/tertiary", scheme.onTertiary, scheme.tertiary)
            check("$tag onSecondary/secondary", scheme.onSecondary, scheme.secondary)
            check("$tag onPrimaryContainer/primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer)
            // Ink on every flat fill: Primary button, chip, tick, badges.
            check("$tag accent fill", a.onFill, a.fill)
            check("$tag ink/green fill", c.onKeep, c.keep)
            check("$tag ink/red fill", c.onGoing, c.going)
            check("$tag info fill", c.onInfo, c.info)
            // The active tab's label on its tinted pill, over the glass tint (no blur assumed).
            val glass = if (dark) Color(0xFF101114) else Color(0xFFFBFBFC)
            check("$tag tab label/tinted pill", a.text, a.tint.compositeOver(glass))
        }
    }
}
