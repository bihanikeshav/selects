package app.selects.mobile.trips

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.tan

/**
 * Country and state outlines for the trip map, bundled with the app (scripts/build_map.py), so the
 * map works offline and no one is told where the owner has been.
 *
 * Points are in web-Mercator map units: the whole world is [SIZE] wide, x to the right, y down.
 */
class WorldMap private constructor(
    /** Few points, for looking at the whole world. */
    val coarse: List<Shape>,
    /** More points, for a country or closer. */
    val countries: List<Shape>,
    val states: List<Shape>,
) {
    /** One country or state: closed rings of x, y pairs. */
    class Shape(val code: String, val name: String, val rings: List<FloatArray>) {
        val left = rings.minOf { r -> (r.indices step 2).minOf { r[it] } }
        val top = rings.minOf { r -> (1 until r.size step 2).minOf { r[it] } }
        val right = rings.maxOf { r -> (r.indices step 2).maxOf { r[it] } }
        val bottom = rings.maxOf { r -> (1 until r.size step 2).maxOf { r[it] } }

        fun contains(x: Float, y: Float): Boolean {
            if (x < left || x > right || y < top || y > bottom) return false
            // Even-odd over every ring, so holes count as outside.
            var inside = false
            for (r in rings) {
                var j = r.size - 2
                for (i in r.indices step 2) {
                    if ((r[i + 1] > y) != (r[j + 1] > y) && x < (r[j] - r[i]) * (y - r[i + 1]) / (r[j + 1] - r[i + 1]) + r[i]) inside = !inside
                    j = i
                }
            }
            return inside
        }

        /** How far a point outside is from the nearest edge, in map units. */
        fun distance(x: Float, y: Float): Float {
            var best = Float.MAX_VALUE
            for (r in rings) {
                var j = r.size - 2
                for (i in r.indices step 2) {
                    val dx = r[i] - r[j]
                    val dy = r[i + 1] - r[j + 1]
                    val long = dx * dx + dy * dy
                    val u = if (long == 0f) 0f else (((x - r[j]) * dx + (y - r[j + 1]) * dy) / long).coerceIn(0f, 1f)
                    best = minOf(best, hypot(x - r[j] - u * dx, y - r[j + 1] - u * dy))
                    j = i
                }
            }
            return best
        }
    }

    companion object {
        const val SIZE = 1024f

        fun x(longitude: Double): Float = ((longitude + 180) / 360 * SIZE).toFloat()

        fun y(latitude: Double): Float {
            val lat = Math.toRadians(latitude.coerceIn(-84.0, 84.0))
            return ((1 - ln(tan(PI / 4 + lat / 2)) / PI) / 2 * SIZE).toFloat()
        }

        @Volatile private var instance: WorldMap? = null

        fun load(context: Context): WorldMap =
            instance ?: synchronized(this) { instance ?: context.assets.open("map.bin").use { read(GZIPInputStream(it)) }.also { instance = it } }

        internal fun read(stream: InputStream): WorldMap {
            val input = ByteArrayInputStream(stream.readBytes())
            fun varint(): Int {
                var value = 0
                var shift = 0
                while (true) {
                    val b = input.read()
                    require(b >= 0) { "The bundled map ended early" }
                    value = value or ((b and 127) shl shift)
                    if (b < 128) return value
                    shift += 7
                }
            }
            fun delta(): Int = varint().let { (it ushr 1) xor -(it and 1) }
            fun text(): String = ByteArray(varint()).also { input.read(it) }.decodeToString()
            fun layer(): List<Shape> =
                List(varint()) {
                    val code = text()
                    val name = text()
                    val rings =
                        List(varint()) {
                            val n = varint()
                            var lon = 0
                            var lat = 0
                            FloatArray(n * 2).also { out ->
                                for (i in 0 until n) {
                                    lon += delta()
                                    lat += delta()
                                    out[i * 2] = x(lon / 1000.0)
                                    out[i * 2 + 1] = y(lat / 1000.0)
                                }
                            }
                        }
                    Shape(code, name, rings)
                }
            return WorldMap(layer(), layer(), layer())
        }
    }
}
