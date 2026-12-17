package app.selects.mobile

import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Random
import app.selects.mobile.db.Photo
import app.selects.mobile.cull.FaceSig
import app.selects.mobile.cull.PhotoSignals

/** Synthetic trip photos for Culling and StoryPicker tests. Times are UTC. */
internal object TripFixture {
    val utc: ZoneOffset = ZoneOffset.UTC
    const val SEC = 1_000L
    const val MIN = 60_000L
    const val HOUR = 3_600_000L
    const val DAY = 86_400_000L
    /** 10 March 2025, 09:00 UTC. */
    val start: Long = LocalDate.parse("2025-03-10").atStartOfDay(utc).toInstant().toEpochMilli() + 9 * HOUR

    /** A deterministic random fingerprint: same seed, same look; different seeds look unrelated. */
    fun look(seed: Long): Pair<String, String> {
        val r = Random(seed * 7919 + 13)
        val hash = java.lang.Long.toUnsignedString(r.nextLong(), 16)
        val visual = buildString { repeat(64) { append("%06x".format(r.nextInt(0x1000000))) } }
        return hash to visual
    }

    fun photo(
        id: Long,
        taken: Long,
        look: Long = id,
        detail: Double = 0.02,
        clipped: Double = 0.05,
        lat: Double? = null,
        lon: Double? = null,
        name: String = "IMG_$id.jpg",
        aspect: Double = 1.5,
        album: String = "Camera",
    ): Photo {
        val (hash, visual) = look(look)
        return Photo(
            id,
            "content://media/external/images/media/$id",
            name,
            "ready",
            "preview",
            null,
            null,
            "unreviewed",
            null,
            taken = taken,
            album = album,
            albumId = album.lowercase(),
            bytes = 100,
            source = "gallery",
            visualHash = hash,
            visual = visual,
            detail = detail,
            clipped = clipped,
            aspect = aspect,
            latitude = lat,
            longitude = lon,
        )
    }

    /** A unit vector with most weight on [axis] and a little on [twist], so near-equal axes are alike. */
    fun embedding(axis: Int, twist: Int = (axis + 1) % 16, mix: Float = 0.1f): FloatArray {
        val v = FloatArray(16)
        v[axis] = 1f
        v[twist] += mix
        val norm = kotlin.math.sqrt(v.fold(0f) { a, x -> a + x * x })
        for (i in v.indices) v[i] /= norm
        return v
    }

    /** A clear, well-framed face (s = 1) for [FaceSig] lists. */
    fun face(
        personId: Long?,
        isMe: Boolean = false,
        x: Float = 0.4f,
        y: Float = 0.3f,
        w: Float = 0.15f,
        h: Float = 0.2f,
        eyesClosed: Float? = 0.05f,
    ) = FaceSig(personId, isMe, x, y, w, h, eyesClosed, 200)

    /** Signals for a photo whose faces have been analysed. The owner is person 1. */
    fun faced(vararg faces: FaceSig, aesthetic: Float? = null, tags: Map<String, Float> = mapOf("people" to 0.9f)) =
        PhotoSignals(
            aesthetic = aesthetic,
            faces = faces.size,
            hasMe = faces.any { it.isMe },
            eyesClosed = faces.count { (it.eyesClosed ?: 0f) >= 0.6f },
            myEyesClosed = faces.firstOrNull { it.isMe }?.let { (it.eyesClosed ?: 0f) >= 0.6f },
            tags = tags,
            people = faces.mapNotNull { it.personId }.distinct(),
            faceList = faces.toList(),
        )

    /** [count] distinct-looking photos spread over a day from 08:00, [gap] apart. */
    fun day(
        firstId: Long,
        dayIndex: Int,
        count: Int,
        detail: (Int) -> Double = { 0.02 },
        clipped: Double = 0.05,
        lat: Double? = null,
        lon: Double? = null,
        gap: Long = 20 * MIN,
    ): List<Photo> =
        (0 until count).map { i ->
            photo(
                firstId + i,
                start + dayIndex * DAY + i * gap,
                detail = detail(i),
                clipped = clipped,
                lat = lat,
                lon = lon,
            )
        }
}
