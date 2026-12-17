package app.selects.mobile.media

import android.graphics.Bitmap
import app.selects.mobile.gallery.SmallCopy
import app.selects.mobile.cleanup.VisualFingerprint
import app.selects.mobile.cleanup.VisualSignature

/** Reads pixels from a bounded preview. Never writes to the original. */
internal object PhotoAnalysis {
    fun analyze(bitmap: Bitmap): Pair<Quality, VisualSignature> {
        val software = SmallCopy.software(bitmap)
        try {
            val pixels = IntArray(software.width * software.height)
            software.getPixels(pixels, 0, software.width, 0, 0, software.width, software.height)
            return QualityAnalyzer.analyze(software.width, software.height, pixels) to
                VisualFingerprint.create(software.width, software.height, pixels)
        } finally {
            if (software !== bitmap) software.recycle()
        }
    }
}
