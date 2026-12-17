package app.selects.mobile.look

import kotlin.math.abs
import kotlin.math.roundToInt
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Roles

/** What kind of photo it is, where that changes how it is judged. */
enum class PhotoType(val label: String) {
    SELFIE("Selfie"), GROUP("Group"), PORTRAIT("Portrait"), PEOPLE("People in a view"), ANIMAL("Animal"), FOOD("Food"), CLOSE_UP("Close-up"),
    NIGHT("Night"), SILHOUETTE("Silhouette"), CITY("City"), LANDSCAPE("Landscape"), DOCUMENT("Document or screen"), OTHER("Other");

    /** Dark on purpose, as a rule. */
    val darkIsFine: Boolean
        get() = this == NIGHT || this == SILHOUETTE
}

/** One line about a photo: [good] true, a fault false, or neither (null). */
data class LookNote(val about: String, val text: String, val good: Boolean?)

/** States what was measured in a photo, in plain words. No model writes them, so they only say what is known. */
object LookNotes {
    const val FACE_BLURRED = 0.30f
    const val FACE_SOFT = 0.42f
    const val BLURRED = 0.30f
    /** From this many stops, the light is a fault. */
    const val OFF = 2f
    private const val SLIGHTLY_OFF = 1.2f
    private const val TILTED = 1.5

    fun type(s: PhotoSignals?): PhotoType {
        if (s == null) return PhotoType.OTHER
        val faces = s.faceList?.filter { it.px >= Roles.COUNT_PX }
        val largest = faces?.maxOfOrNull { it.w * it.h } ?: 0f
        fun on(tag: String) = s.has(tag)
        return when {
            on("silhouette") && largest < .02f -> PhotoType.SILHOUETTE
            s.notATripPhoto -> PhotoType.DOCUMENT
            (faces?.size ?: s.faces ?: 0) >= 3 || (faces == null && on("group")) -> PhotoType.GROUP
            on("selfie") && (faces == null || faces.isNotEmpty()) -> PhotoType.SELFIE
            largest >= .01f -> PhotoType.PORTRAIT
            !faces.isNullOrEmpty() -> PhotoType.PEOPLE
            on("animal") || on("pet") -> PhotoType.ANIMAL
            on("food") -> PhotoType.FOOD
            on("macro") || on("product") -> PhotoType.CLOSE_UP
            on("night") -> PhotoType.NIGHT
            on("city") -> PhotoType.CITY
            on("landscape") -> PhotoType.LANDSCAPE
            on("detail") -> PhotoType.CLOSE_UP
            on("people") -> PhotoType.PEOPLE
            else -> PhotoType.OTHER
        }
    }

    /** "2 stops too dark", or null when the light is within [from] stops. */
    fun light(look: Look, type: PhotoType, from: Float = OFF): String? {
        val dark = look.under >= look.over
        val off = if (dark) look.under else look.over
        if (off < from || (dark && type.darkIsFine)) return null
        val stops = off.roundToInt().coerceAtLeast(1)
        return "About $stops stop${if (stops == 1) "" else "s"} too ${if (dark) "dark" else "bright"}"
    }

    /** The main face is blurred, and nobody else in the photo is sharp. */
    fun faceBlurred(look: Look): Boolean =
        (look.mainFace ?: 1f) < FACE_BLURRED && (look.others ?: 0f) < Look.SHARP

    /** Why this photo is certainly blurred, or null. */
    fun blur(look: Look): String? =
        when {
            faceBlurred(look) -> "Face is blurred"
            look.motion >= Look.SHAKEN && !look.subjectSharp -> "Motion blur"
            look.mainFace == null && look.focus < 0.12f -> "Blurred"
            else -> null
        }

    fun of(s: PhotoSignals?, look: Look?, tilt: Double?): List<LookNote> {
        val out = ArrayList<LookNote>()
        val type = type(s)
        if (type != PhotoType.OTHER) out += LookNote("Type", type.label, null)
        if (look != null) {
            val face = look.mainFace
            val several = (s?.faceList?.count { it.px >= Roles.COUNT_PX } ?: 1) > 1
            val who = if (several) "Main face" else "Face"
            out +=
                when {
                    look.motion >= Look.SHAKEN && !look.subjectSharp -> LookNote("Focus", "Motion blur", false)
                    face != null && face < FACE_BLURRED -> LookNote("Focus", "$who is blurred" + if (look.focus >= Look.SHARP) ". Background is sharp." else "", false)
                    face != null && face < FACE_SOFT -> LookNote("Focus", "$who is slightly blurred", false)
                    face != null -> LookNote("Focus", "$who is sharp", true)
                    look.focus < BLURRED -> LookNote("Focus", "Blurred", false)
                    look.focus < FACE_SOFT -> LookNote("Focus", "Slightly blurred", false)
                    else -> LookNote("Focus", "Sharp", true)
                }
            val off = light(look, type, SLIGHTLY_OFF)
            out += LookNote("Light", off ?: if (look.under >= OFF) "Dark" else "Good", if (off == null) (if (look.under >= OFF) null else true) else if (max(look) >= OFF) false else null)
        }
        s?.faceList?.filter { it.px >= Roles.COUNT_PX && it.eyesClosed != null }?.takeIf { it.isNotEmpty() }?.let { faces ->
            val closed = faces.count { it.eyesClosed!! >= app.selects.mobile.faces.Faces.CLOSED }
            out +=
                if (closed == 0) LookNote("Eyes", "Open", true)
                else LookNote("Eyes", if (faces.size == 1) "Closed" else if (faces.any { it.isMe && it.eyesClosed!! >= app.selects.mobile.faces.Faces.CLOSED }) "Yours are closed" else "$closed of ${faces.size} people have closed eyes", false)
        }
        if (tilt != null && type != PhotoType.DOCUMENT) out += if (abs(tilt) >= TILTED) LookNote("Horizon", "Tilts ${abs(tilt).roundToInt()}°", false) else LookNote("Horizon", "Level", true)
        return out
    }

    private fun max(l: Look) = kotlin.math.max(l.under, l.over)
}
