package app.selects.mobile.cull

import kotlin.math.min

/**
 * What a photo is about, from faces (who, how big) and SigLIP tags (what). Selection v2, section 2
 * "Roles" and section 1 "b_role". Everything degrades: without faces the tags decide, without tags
 * the role is [PhotoRole.UNKNOWN].
 */
internal object Roles {
    /** A face counts towards the role when its size weight s = min(1, area / 0.015) is at least this. */
    const val IMPORTANT_SIZE = 0.3
    /** Faces smaller than this (longer side, px of the 1024 px preview) are passers-by: not counted. */
    const val COUNT_PX = 28
    /** Utility (non-memory) gate: photos with [utility] at or above this never reach Best or stories (design: U > 0.6). */
    const val UTILITY_GATE = 0.6

    /** Face size weight: 1 for a face covering 1.5% of the frame or more. */
    fun size(f: FaceSig): Double = min(1.0, (f.w.toDouble() * f.h) / 0.015)

    /** Information kept for later, not a memory (selection v2 U; cleanup tier C). */
    val UTILITY_TAGS = listOf("document", "screen", "receipt", "ticket", "menu", "sign", "qr", "map", "idcard", "whiteboard")
    /** Forwarded or accidental images: not a memory either, and cleanup candidates (tiers A/B). */
    val JUNK_TAGS = listOf("greeting", "meme", "poster", "chatshot", "payment", "accidental")
    /** Evidence that softness or darkness is intended: long exposure, panning, silhouette, bokeh. */
    val ART_TAGS = listOf("longexposure", "panning", "silhouette", "bokeh")
    /** What makes a photo a memory: people, places, animals. */
    val MEMORY_TAGS = listOf("people", "selfie", "group", "landscape", "city", "animal", "pet")
    private val PEOPLE_TAGS = listOf("people", "selfie", "group")

    private fun maxTag(s: PhotoSignals, keys: List<String>): Double =
        keys.maxOf { (s.tags[it] ?: 0f).toDouble().let { v -> if (v.isNaN()) 0.0 else v } }

    /**
     * Utility U: the strongest "this is not a memory" tag, information ([UTILITY_TAGS]) or junk
     * ([JUNK_TAGS]: a greeting, meme or payment screenshot does not belong in Best either).
     * Information is damped by the people tags: someone posing at a signboard is a memory (on the
     * calibration set 12 of 17 trip photos that "sign" matched before tuning were exactly that,
     * while under 2% of real documents, tickets, menus and QR codes have people >= 0.5).
     */
    fun utility(s: PhotoSignals?): Double {
        if (s == null || s.tags.isEmpty()) return 0.0
        val people = maxTag(s, PEOPLE_TAGS)
        // A document has nobody in it: once the face pass has seen a person, it is a memory.
        val info =
            if (seesPeople(s)) 0.0
            else maxTag(s, UTILITY_TAGS) * (1 - people) * (if (maxTag(s, SCENE_TAGS) >= 0.5) 0.5 else 1.0)
        return finite(maxOf(info, maxTag(s, JUNK_TAGS)))
    }

    /** Faces counted by the face pass (passers-by too small to count are ignored). */
    private fun seesPeople(s: PhotoSignals): Boolean {
        s.faceList?.let { l -> return l.any { it.px >= COUNT_PX } }
        return (s.faces ?: 0) > 0
    }

    /** Views: a sign or a notice in a view does not make it a document. */
    private val SCENE_TAGS = listOf("landscape", "city")

    /** Scene-like tags used when no kind is clearly on: views, buildings, statues, sunsets, night. */
    private val SCENE_HINTS = listOf("landscape", "city", "night", "art", "silhouette", "longexposure")
    private val OBJECT_HINTS = listOf("detail", "macro", "product", "food")

    private fun finite(v: Double) = if (v.isNaN()) 0.0 else v

    /** Junk J, 0..1: forwarded greetings, memes, posters, chat and payment screenshots, accidental shots. */
    fun junk(s: PhotoSignals?): Double = if (s == null || s.tags.isEmpty()) 0.0 else maxTag(s, JUNK_TAGS)

    /** Art evidence, 0..1: the strongest of [ART_TAGS], for the artistic exception on T'. */
    fun art(s: PhotoSignals?): Double = if (s == null || s.tags.isEmpty()) 0.0 else maxTag(s, ART_TAGS)

    /**
     * Zero-shot memory value, -1..1: the strongest memory tag minus the strongest non-memory one
     * ([utility]). Null when the photo has no tags yet.
     */
    fun memoryValue(s: PhotoSignals?): Double? {
        if (s == null || s.tags.isEmpty()) return null
        return maxTag(s, MEMORY_TAGS) - utility(s)
    }

    private fun on(s: PhotoSignals, tag: String) = s.has(tag)

    /** Tag-only "people in the frame", for photos the face pass has not read. */
    fun peopleTagged(s: PhotoSignals?): Boolean = s != null && (on(s, "people") || on(s, "group") || on(s, "selfie"))

    fun role(s: PhotoSignals?): PhotoRole {
        if (s == null) return PhotoRole.UNKNOWN
        val utility = utility(s) >= UTILITY_GATE
        val list = s.faceList
        if (list != null) {
            val big = list.filter { size(it) >= IMPORTANT_SIZE }
            val ownerBig = big.any { it.isMe }
            if (utility && big.isEmpty()) return PhotoRole.UTILITY
            if (ownerBig) return if (big.size >= 2) PhotoRole.OWNER_GROUP else PhotoRole.OWNER
            if (big.size >= 2) return PhotoRole.GROUP
            if (big.size == 1 && big[0].personId != null) return PhotoRole.FRIEND
            // One big unclustered face (a stranger) or only small faces: the content decides.
            if (big.size == 1) return PhotoRole.UNKNOWN
            return content(s)
        }
        if (utility && s.hasMe != true) return PhotoRole.UTILITY
        val faces = s.faces
        if (s.hasMe == true) return if ((faces ?: 1) >= 2 || on(s, "group")) PhotoRole.OWNER_GROUP else PhotoRole.OWNER
        // Owner unknown: a selfie is the owner's (the camera was in their hand).
        if (s.hasMe == null && on(s, "selfie")) return if ((faces ?: 1) >= 2 || on(s, "group")) PhotoRole.OWNER_GROUP else PhotoRole.OWNER
        if (faces != null && faces >= 2) return PhotoRole.GROUP
        if (faces != null && faces == 1) {
            // The owner is known and not in it: someone else alone. Otherwise who it is is unknown.
            return if (s.hasMe == false && s.people?.isNotEmpty() != false) PhotoRole.FRIEND else PhotoRole.UNKNOWN
        }
        if (faces == null && peopleTagged(s)) return if (on(s, "group")) PhotoRole.GROUP else PhotoRole.UNKNOWN
        return content(s)
    }

    private fun content(s: PhotoSignals): PhotoRole =
        when {
            s.tags.isEmpty() -> PhotoRole.UNKNOWN
            on(s, "food") -> PhotoRole.FOOD
            // A macro of an insect or a product shot is a detail even when "nature" also fires.
            on(s, "macro") || on(s, "product") -> PhotoRole.DETAIL
            on(s, "landscape") || on(s, "city") -> PhotoRole.SCENE
            on(s, "detail") -> PhotoRole.DETAIL
            on(s, "animal") || on(s, "pet") || on(s, "night") -> PhotoRole.SCENE
            // Statues, temple idols, sunsets and silhouettes are sights, not close-ups.
            on(s, "art") || on(s, "silhouette") || on(s, "longexposure") -> PhotoRole.SCENE
            // No kind is clearly on, but the view tags lean in (a temple, a monument, a sky):
            // still a scene, as long as nothing object-like leans in harder.
            maxTag(s, SCENE_HINTS) >= 0.25 && maxTag(s, SCENE_HINTS) >= maxTag(s, OBJECT_HINTS) -> PhotoRole.SCENE
            // Tagged, but none of the kinds is clear: kind "other", ranked behind people and views.
            else -> PhotoRole.UNKNOWN
        }

    fun isOwner(r: PhotoRole) = r == PhotoRole.OWNER || r == PhotoRole.OWNER_GROUP

    /** People photos, counting a person of unknown identity (tags or one unclustered face). */
    fun isPeople(r: PhotoRole, s: PhotoSignals?): Boolean =
        when (r) {
            PhotoRole.OWNER, PhotoRole.OWNER_GROUP, PhotoRole.GROUP, PhotoRole.FRIEND -> true
            PhotoRole.UNKNOWN -> hasFaces(s)
            else -> false
        }

    fun hasFaces(s: PhotoSignals?): Boolean {
        if (s == null) return false
        s.faceList?.let { l -> return l.any { size(it) >= IMPORTANT_SIZE } }
        s.faces?.let { return it > 0 }
        return peopleTagged(s)
    }

    /** Facet "kind": the owner, other people, scenery, animals, food, details. */
    fun kind(r: PhotoRole, s: PhotoSignals?): String =
        when (r) {
            PhotoRole.OWNER, PhotoRole.OWNER_GROUP -> "owner"
            PhotoRole.GROUP, PhotoRole.FRIEND -> "people"
            // Animals and pets share the scene role but are their own kind, unless the view is the subject.
            PhotoRole.SCENE ->
                if (s != null && (on(s, "animal") || on(s, "pet")) && !on(s, "landscape") && !on(s, "city")) "animal" else "scene"
            PhotoRole.FOOD -> "food"
            PhotoRole.DETAIL -> "detail"
            PhotoRole.UTILITY -> "utility"
            PhotoRole.UNKNOWN -> if (hasFaces(s)) "people" else if (s != null && s.tags.isNotEmpty()) "other" else "?"
        }

    /** b_role, added to the goodness logit (design table, section 1). */
    fun bias(r: PhotoRole, s: PhotoSignals?): Double =
        when (r) {
            PhotoRole.OWNER -> 0.6
            PhotoRole.OWNER_GROUP -> 0.7
            PhotoRole.GROUP -> 0.5
            // A trip is remembered by its views and its people, not by objects (owner feedback).
            PhotoRole.SCENE -> if (s != null && (on(s, "landscape") || on(s, "city"))) 0.3 else 0.0
            PhotoRole.FOOD -> -0.5
            PhotoRole.FRIEND -> -0.3
            PhotoRole.DETAIL -> -0.9
            PhotoRole.UTILITY -> -0.6
            // Someone, identity unknown: most travel people photos are the owner or their party.
            PhotoRole.UNKNOWN -> if (hasFaces(s)) 0.4 else if (s != null && s.tags.isNotEmpty()) -0.6 else 0.0
        }

    /** Person ids in the photo (clustered faces, plus the people list). Strangers are ignored. */
    fun personIds(s: PhotoSignals?): Set<Long> {
        if (s == null) return emptySet()
        val out = HashSet<Long>()
        s.people?.let(out::addAll)
        s.faceList?.forEach { f -> f.personId?.let(out::add) }
        return out
    }

    /**
     * People score P, 0..1, phase 1 (no landmarks yet). Per face q = framing (1 - 0.5 if the box
     * touches the frame edge), plus, when [eyes], the eyes term (1 - closed probability; unknown
     * 0.8). Weighted by importance (owner 1, known 0.7, stranger 0.05) times size, then
     * P = 0.7 * weighted mean + 0.3 * worst important face. Without a face list: 0.5, or from the
     * old per-photo eye counts when [eyes].
     */
    fun people(s: PhotoSignals?, eyes: Boolean): Double {
        if (s == null) return 0.5
        val list = s.faceList
        if (list != null && list.isNotEmpty()) {
            var num = 0.0
            var den = 0.0
            var worst = 1.0
            var anyImportant = false
            for (f in list) {
                if (f.px < COUNT_PX) continue
                val importance = if (f.isMe) 1.0 else if (f.personId != null) 0.7 else 0.05
                val sz = size(f)
                val cut = f.x <= 0.01f || f.y <= 0.01f || f.x + f.w >= 0.99f || f.y + f.h >= 0.99f
                val frame = if (cut) 0.5 else 1.0
                val q = if (eyes) 0.6 * (1.0 - (f.eyesClosed ?: 0.2f)) + 0.4 * frame else frame
                num += importance * sz * q
                den += importance * sz
                if (f.isMe || f.personId != null) {
                    anyImportant = true
                    worst = min(worst, q)
                }
            }
            if (den <= 0) return 0.5
            val mean = num / den
            return 0.7 * mean + 0.3 * (if (anyImportant) worst else mean)
        }
        if (!eyes) return 0.5
        val faces = s.faces ?: return 0.5
        if (faces <= 0) return 0.5
        val mine = if (s.hasMe == true) (when (s.myEyesClosed) { true -> 0.0; false -> 1.0; null -> 0.8 }) else null
        val others = faces - if (s.hasMe == true) 1 else 0
        val othersEyes =
            if (others <= 0) null
            else s.eyesClosed?.let { 1.0 - ((it - if (s.myEyesClosed == true) 1 else 0).coerceAtLeast(0).toDouble() / others).coerceIn(0.0, 1.0) } ?: 0.8
        return when {
            mine != null && othersEyes != null -> 0.6 * mine + 0.4 * othersEyes
            mine != null -> mine
            else -> othersEyes ?: 0.5
        }
    }
}
