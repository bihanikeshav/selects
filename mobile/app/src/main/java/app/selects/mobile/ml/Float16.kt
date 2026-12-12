package app.selects.mobile.ml

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * IEEE 754 half precision, so a 768-d embedding takes 1,536 bytes on disk. Plain Kotlin (no
 * android.util.Half) so it runs in JVM unit tests. Rounds to nearest, ties to even.
 */
object Float16 {
    fun toHalf(value: Float): Short {
        val bits = java.lang.Float.floatToRawIntBits(value)
        val sign = (bits ushr 16) and 0x8000
        val exp = (bits ushr 23) and 0xff
        var mant = bits and 0x7fffff
        if (exp == 0xff) return (sign or 0x7c00 or (if (mant != 0) 0x200 else 0)).toShort() // Inf / NaN
        val e = exp - 127 + 15
        if (e >= 0x1f) return (sign or 0x7c00).toShort() // Overflow to infinity.
        if (e <= 0) {
            if (e < -10) return sign.toShort() // Too small: signed zero.
            mant = mant or 0x800000 // Subnormal: restore the implicit bit, then shift.
            val shift = 14 - e
            var half = mant ushr shift
            val rest = mant and ((1 shl shift) - 1)
            val halfway = 1 shl (shift - 1)
            if (rest > halfway || (rest == halfway && (half and 1) != 0)) half++
            return (sign or half).toShort()
        }
        var half = (e shl 10) or (mant ushr 13)
        val rest = mant and 0x1fff
        if (rest > 0x1000 || (rest == 0x1000 && (half and 1) != 0)) half++ // May carry into the exponent: still correct.
        return (sign or half).toShort()
    }

    fun toFloat(half: Short): Float {
        val h = half.toInt() and 0xffff
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1f
        val mant = h and 0x3ff
        val bits =
            when {
                exp == 0 && mant == 0 -> sign
                exp == 0 -> {
                    // Subnormal: normalise.
                    var m = mant
                    var e = -1
                    do {
                        e++
                        m = m shl 1
                    } while (m and 0x400 == 0)
                    sign or ((127 - 15 - e) shl 23) or ((m and 0x3ff) shl 13)
                }
                exp == 0x1f -> sign or 0x7f800000 or (mant shl 13)
                else -> sign or ((exp - 15 + 127) shl 23) or (mant shl 13)
            }
        return java.lang.Float.intBitsToFloat(bits)
    }

    /** Little-endian half floats. */
    fun pack(values: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (v in values) buffer.putShort(toHalf(v))
        return buffer.array()
    }

    fun unpack(bytes: ByteArray): FloatArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 2) { toFloat(buffer.getShort()) }
    }
}
