package app.selects.mobile.story

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import app.selects.mobile.faces.Face
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import app.selects.mobile.db.Photo
import app.selects.mobile.gallery.GallerySave
import app.selects.mobile.cull.PhotoRole
import app.selects.mobile.cull.PhotoSignals
import app.selects.mobile.cull.Pile
import app.selects.mobile.cull.Roles
import app.selects.mobile.cull.Verdict
import app.selects.mobile.library.PersonCard
import app.selects.mobile.library.TripCull

/** One person's photos from a trip, to send them: "Photos with Asha: 14". */
data class FriendBundle(val personId: Long, val name: String, val card: PersonCard?, val photos: List<Photo>)

/**
 * Share sets: a trip's Best as an Instagram carousel, and the photos each friend is in. Only
 * intents: nothing is uploaded and nothing is deleted.
 */
object ShareSets {
    const val CAROUSEL_MAX = 10
    const val INSTAGRAM = "com.instagram.android"
    const val WHATSAPP = "com.whatsapp"

    private fun isPeople(role: PhotoRole) =
        role == PhotoRole.OWNER || role == PhotoRole.OWNER_GROUP || role == PhotoRole.GROUP || role == PhotoRole.FRIEND

    /**
     * Up to ten of [candidates] (a trip's Best) in a pleasing order. The opener is the strongest
     * wide scene or portrait of the owner; the closer the strongest of the rest (a view or group
     * where there is one); in between, trip order, alternating people and scenes and never two
     * from one place in a row when it can be helped. [strength] ranks photos (higher is better).
     */
    fun carousel(
        candidates: List<Verdict>,
        placeOf: (Photo) -> String?,
        strength: (Photo) -> Double,
        max: Int = CAROUSEL_MAX,
    ): List<Photo> {
        val pool = candidates.filter { it.role != PhotoRole.UTILITY }.distinctBy { it.photo.id }
        if (pool.isEmpty()) return emptyList()
        val byStrength = pool.sortedWith(compareByDescending<Verdict> { strength(it.photo) }.thenBy { it.photo.taken }.thenBy { it.photo.id })
        // Ten with variety: the strongest per place first, then the strongest of the rest.
        val chosen = LinkedHashSet<Verdict>()
        byStrength.groupBy { placeOf(it.photo) }.values.map { it.first() }.sortedWith(compareByDescending<Verdict> { strength(it.photo) }).forEach {
            if (chosen.size < max) chosen += it
        }
        byStrength.forEach { if (chosen.size < max) chosen += it }
        val list = chosen.toMutableList()
        if (list.size <= 2) return list.sortedByDescending { strength(it.photo) }.map { it.photo }
        val opener =
            list.filter { it.role == PhotoRole.SCENE || it.role == PhotoRole.OWNER }.maxWithOrNull(compareBy<Verdict> { strength(it.photo) }.thenByDescending { it.photo.id })
                ?: list.maxWith(compareBy<Verdict> { strength(it.photo) }.thenByDescending { it.photo.id })
        list.remove(opener)
        val closer =
            list.filter { it.role == PhotoRole.SCENE || it.role == PhotoRole.GROUP || it.role == PhotoRole.OWNER_GROUP }
                .maxWithOrNull(compareBy<Verdict> { strength(it.photo) }.thenByDescending { it.photo.id })
                ?: list.maxWith(compareBy<Verdict> { strength(it.photo) }.thenByDescending { it.photo.id })
        list.remove(closer)
        val middle = list.sortedWith(compareBy<Verdict> { it.photo.taken }.thenBy { it.photo.id }).toMutableList()
        val out = mutableListOf(opener)
        while (middle.isNotEmpty()) {
            val prev = out.last()
            val last = middle.size == 1
            fun ok(v: Verdict, alternate: Boolean, apart: Boolean): Boolean =
                (!alternate || isPeople(v.role) != isPeople(prev.role)) &&
                    (!apart || placeOf(v.photo) == null || placeOf(v.photo) != placeOf(prev.photo)) &&
                    // The one before the closer should not share its place either.
                    (!apart || !last || placeOf(v.photo) == null || placeOf(v.photo) != placeOf(closer.photo))
            val next =
                middle.firstOrNull { ok(it, alternate = true, apart = true) }
                    ?: middle.firstOrNull { ok(it, alternate = false, apart = true) }
                    ?: middle.first()
            middle.remove(next)
            out += next
        }
        out += closer
        return out.map { it.photo }
    }

    /** The faces of a photo from its signals, for cropping. */
    fun facesOf(photo: Photo, s: PhotoSignals?): List<Face> =
        s?.faceList.orEmpty().map { f -> Face(0, photo.id, f.x, f.y, f.w, f.h, 1f, f.px, 0f, f.eyesClosed, null, f.personId) }

    /** The 4:5 crop of a photo: around its faces when it has any, else the middle a touch high. */
    fun frame(photo: Photo, s: PhotoSignals?, aspect: Float = photo.aspect.toFloat()): InstaFrame =
        InstaFrames.auto(aspect.takeIf { it > 0f } ?: 1f, InstaFormat.FEED, facesOf(photo, s))

    /**
     * One bundle per person (not the owner, strangers or hidden people) found in the trip, with
     * every usable photo they are in, in trip order. Photos of the owner alone never appear:
     * a photo is in a friend's bundle only when that friend is in it. Rejected photos and burst
     * siblings (another take was kept) are left out.
     */
    fun friends(cull: TripCull, people: List<PersonCard>, meId: Long?, minPhotos: Int = 1): List<FriendBundle> {
        val cards = people.associateBy { it.person.id }
        val siblings = cull.stacks.flatMap { st -> st.photos.filter { it.id != st.pick.id } }.mapTo(HashSet()) { it.id }
        val byPerson = LinkedHashMap<Long, MutableList<Photo>>()
        cull.verdicts.sortedWith(compareBy<Verdict> { it.photo.taken }.thenBy { it.photo.id }).forEach { v ->
            if (v.pile == Pile.REJECTED || v.photo.id in siblings) return@forEach
            val s = cull.signals[v.photo.id] ?: return@forEach
            val ids = Roles.personIds(s) - setOfNotNull(meId) - s.faceList.orEmpty().filter { it.isMe }.mapNotNull { it.personId }.toSet()
            ids.forEach { id -> byPerson.getOrPut(id) { mutableListOf() } += v.photo }
        }
        return byPerson.entries
            .filter { (id, list) ->
                val card = cards[id]
                // Only people on the People page: a face or two that matched nobody is asked about instead ([StrayCard]).
                list.size >= minPhotos && card != null && !card.person.hidden && card.person.kind == null && !card.person.isMe
            }
            .map { (id, list) -> FriendBundle(id, cards.getValue(id).person.name, cards[id], list.distinctBy { it.id }) }
            .sortedWith(compareByDescending<FriendBundle> { it.photos.size }.thenBy { it.personId })
    }

    // ---- Export -------------------------------------------------------------------------------

    private val exifDate = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)

    /** Folder-safe trip name. */
    fun folder(name: String): String = name.replace(Regex("[^\\p{L}\\p{N} &'_-]"), "").trim().ifEmpty { "Trip" }.take(60)

    /**
     * Renders each photo as a 1080 x 1350 JPEG with its crop and writes it, in order, to
     * Pictures/Selects/<trip>/carousel. The original's date goes into the copy's EXIF and
     * MediaStore date. Returns the new uris (nothing is replaced or deleted).
     */
    fun exportCarousel(context: Context, trip: String, photos: List<Photo>, frames: (Photo) -> InstaFrame): List<Uri> {
        val dir = folder(trip)
        val resolver = context.contentResolver
        val stamp = System.currentTimeMillis()
        return photos.mapIndexedNotNull { i, photo ->
            val bitmap = runCatching { InstaFrames.render(context, photo, InstaFormat.FEED, frames(photo)) }.getOrNull() ?: return@mapIndexedNotNull null
            val taken = photo.taken.takeIf { it > 0 } ?: (stamp + i)
            val values =
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "%s carousel %02d.jpg".format(dir, i + 1))
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.DATE_TAKEN, taken)
                    GallerySave.place(this, "Pictures/Selects/$dir/carousel")
                }
            val uri = runCatching { resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) }.getOrNull()
            if (uri == null) {
                bitmap.recycle()
                return@mapIndexedNotNull null
            }
            val written =
                runCatching {
                    resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) } ?: error("no stream")
                    runCatching { copyDate(context, photo, uri, taken) }
                    GallerySave.finish(context, uri)
                    uri
                }.getOrElse {
                    // Only our own, half-written copy is removed.
                    resolver.delete(uri, null, null)
                    null
                }
            bitmap.recycle()
            written
        }
    }

    /** The original's capture date (EXIF if it has one, else [taken]) into the copy's EXIF. */
    private fun copyDate(context: Context, photo: Photo, copy: Uri, taken: Long) {
        val resolver = context.contentResolver
        val original =
            runCatching {
                resolver.openInputStream(photo.uri.toUri())?.use { ExifInterface(it) }
            }.getOrNull()
        val date = original?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: synchronized(exifDate) { exifDate.format(Date(taken)) }
        val offset = original?.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
        resolver.openFileDescriptor(copy, "rw")?.use { fd ->
            val exif = ExifInterface(fd.fileDescriptor)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date)
            exif.setAttribute(ExifInterface.TAG_DATETIME, date)
            offset?.let { exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, it) }
            exif.saveAttributes()
        }
    }

    /** ACTION_SEND_MULTIPLE for [uris], in order, with read access granted. */
    fun sendIntent(uris: List<Uri>, mime: String, text: String? = null): Intent {
        val list = ArrayList(uris)
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, list)
            text?.let { putExtra(Intent.EXTRA_TEXT, it) }
            if (list.isNotEmpty()) clipData = ClipData.newRawUri(null, list[0]).apply { list.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Opens [app] directly when it is installed, else the system share sheet. */
    fun share(context: Context, uris: List<Uri>, mime: String, app: String?, title: String, text: String? = null) {
        if (uris.isEmpty()) return
        val intent = sendIntent(uris, mime, text)
        if (app != null) {
            try {
                context.startActivity(Intent(intent).setPackage(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) {
                // Not installed: fall through to the chooser.
            } catch (_: SecurityException) {
            }
        }
        context.startActivity(Intent.createChooser(intent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** One video, to whichever app the owner picks. */
    fun shareVideo(context: Context, uri: Uri) {
        val intent =
            Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(null, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        context.startActivity(Intent.createChooser(intent, "Post to").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** A friend's photos as they are: the original uris, never re-encoded. */
    fun shareOriginals(context: Context, photos: List<Photo>, app: String?, title: String) {
        val mime = if (photos.all { it.name.endsWith(".jpg", true) || it.name.endsWith(".jpeg", true) }) "image/jpeg" else "image/*"
        share(context, photos.map { it.uri.toUri() }, mime, app, title)
    }
}
