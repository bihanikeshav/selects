package app.selects.mobile.faces

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import app.selects.mobile.ml.Float16

/**
 * One detected face. Box is normalised to the photo as displayed (EXIF orientation applied):
 * [x], [y] top-left, [w], [h] size, all 0..1.
 *
 * [eyesClosed] is the probability that both eyes are closed, or null when it could not be judged
 * (sunglasses, a face too small or turned away). [px] is the face's longer side in pixels of the
 * 1024 px preview the detector saw; tiny faces are kept for counts but never used to form people.
 */
data class Face(
    val id: Long,
    val photoId: Long,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val score: Float,
    val px: Int,
    val yaw: Float,
    val eyesClosed: Float?,
    val sunglasses: Float?,
    val personId: Long?,
    val embedding: FloatArray? = null,
    val locked: Boolean = false,
) {
    override fun equals(other: Any?) =
        other is Face && id == other.id && photoId == other.photoId && personId == other.personId &&
            x == other.x && y == other.y && w == other.w && h == other.h && score == other.score && px == other.px &&
            yaw == other.yaw && eyesClosed == other.eyesClosed && sunglasses == other.sunglasses && locked == other.locked &&
            (embedding?.contentEquals(other.embedding) ?: (other.embedding == null))

    override fun hashCode() = listOf(id, photoId, personId, x, y, w, h, eyesClosed).hashCode()
}

/** A face the worker found, before it is saved. */
data class NewFace(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val score: Float,
    val px: Int,
    val yaw: Float,
    val embedding: FloatArray?,
    val leftOpen: Float?,
    val rightOpen: Float?,
    val sunglasses: Float?,
    val glasses: Float?,
    val mask: Float?,
) {
    /**
     * Eyes closed (mean of both eyes' closedness), or null when eyes cannot be judged: behind
     * sunglasses, or a head turned so far that one eye is hidden. The mask output is not used; it
     * fires on beards and profiles.
     */
    val eyesClosed: Float?
        get() {
            if (leftOpen == null || rightOpen == null) return null
            if ((sunglasses ?: 0f) >= 0.5f || yaw >= EYES_MAX_YAW) return null
            return 1f - (leftOpen + rightOpen) / 2f
        }

    companion object {
        const val EYES_MAX_YAW = 0.6f
    }
}

/** What the worker learned about one photo. [faces] is empty for a photo without faces. */
data class PhotoFaces(val photoId: Long, val modified: Long, val faces: List<NewFace>, val failed: Boolean = false)

/** A person as filters and stories refer to them. [known] people have enough faces to be shown. */
data class PersonRef(val id: Long, val name: String, val isMe: Boolean, val known: Boolean)

/** A person with counts, for the People screen. [named] is false while the name is the automatic "P3". */
data class Person(
    val id: Long,
    val name: String,
    val named: Boolean,
    val number: Int?,
    val isMe: Boolean,
    val hidden: Boolean,
    val coverFaceId: Long?,
    val faces: Int,
    val photos: Int,
    /** Set by the owner: [ART] for statues, paintings and printed faces; [STRANGER] for passers-by. */
    val kind: String? = null,
) {
    val known: Boolean
        get() = !hidden && kind == null && number != null

    val art: Boolean
        get() = kind == ART

    companion object {
        const val ART = "art"
        const val STRANGER = "stranger"
    }

    fun ref() = PersonRef(id, name, isMe, known)
}

/** Photo ids without the chosen people: certainly, and perhaps. */
class Without(val sure: List<Long>, val unsure: List<Long>)

/**
 * A face or two that matched nobody well enough to join them: too few for People, but often someone
 * the owner knows, seen from the side or in bad light. [likely] are the people they resemble, most alike first.
 */
class Stray(val person: Person, val photos: List<Long>, val likely: List<Pair<Long, Float>>)

/**
 * faces.db: the app's own database for faces and people, separate from selects.db.
 *
 * - faces: one row per detected face, with a float16 identity embedding (L2-normalised).
 * - people: clusters of faces. Ids never change; a person removed by a merge is deleted.
 *   [Person.number] (P1, P2...) is given once, when a person first has enough faces, in order of
 *   face count, and never reused, so "P2" stays the same person.
 * - done: which photos were read, with which pipeline version, and the file's modified time.
 */
class FaceStore(context: Context, name: String = DB_NAME) : app.selects.mobile.Store(context, name, 1) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onOpen(db: SQLiteDatabase) {
        // Pairs the owner said are different people; added after the first release, so created here.
        if (!db.isReadOnly) {
            db.execSQL("CREATE TABLE IF NOT EXISTS not_same (a INTEGER NOT NULL,b INTEGER NOT NULL,PRIMARY KEY(a,b))")
            // What a person is, when the owner says (statue, stranger); added after the first release.
            val hasKind = db.rawQuery("PRAGMA table_info(people)", null).use { c -> generateSequence { if (c.moveToNext()) c.getString(1) else null }.any { it == "kind" } }
            if (!hasKind) db.execSQL("ALTER TABLE people ADD COLUMN kind TEXT")
            // The photo the owner chose for a person's face; a photo, since faces get new ids when it is read again.
            val hasCover = db.rawQuery("PRAGMA table_info(people)", null).use { c -> generateSequence { if (c.moveToNext()) c.getString(1) else null }.any { it == "cover_photo" } }
            if (!hasCover) db.execSQL("ALTER TABLE people ADD COLUMN cover_photo INTEGER")
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE faces (id INTEGER PRIMARY KEY AUTOINCREMENT,photo_id INTEGER NOT NULL,
            x REAL NOT NULL,y REAL NOT NULL,w REAL NOT NULL,h REAL NOT NULL,det_score REAL NOT NULL,px INTEGER NOT NULL,
            yaw REAL NOT NULL DEFAULT 0,embedding BLOB,eyes_closed_prob REAL,left_open REAL,right_open REAL,
            sunglasses REAL,glasses REAL,mask REAL,person_id INTEGER,locked INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL("CREATE INDEX faces_photo ON faces(photo_id)")
        db.execSQL("CREATE INDEX faces_person ON faces(person_id,photo_id)")
        db.execSQL(
            """CREATE TABLE people (id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,number INTEGER,
            is_me INTEGER NOT NULL DEFAULT 0,cover_face_id INTEGER,hidden INTEGER NOT NULL DEFAULT 0,
            centroid BLOB,faces INTEGER NOT NULL DEFAULT 0,photos INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL(
            "CREATE TABLE done (photo_id INTEGER PRIMARY KEY,version INTEGER NOT NULL,modified INTEGER NOT NULL DEFAULT 0,faces INTEGER NOT NULL DEFAULT 0,failed INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY,value TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    private inline fun <T> tx(block: SQLiteDatabase.() -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            return db.block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    // ---- Progress -------------------------------------------------------------------------

    /** photo id to modified time, for photos read with the current pipeline. */
    fun done(version: Int = VERSION): Map<Long, Long> {
        val result = HashMap<Long, Long>()
        readableDatabase.rawQuery("SELECT photo_id,modified FROM done WHERE version>=?", arrayOf(version.toString())).use { c ->
            while (c.moveToNext()) result[c.getLong(0)] = c.getLong(1)
        }
        return result
    }

    /** Which of these photos were read with the current pipeline. */
    fun doneAmong(photoIds: Collection<Long>, version: Int = VERSION): Set<Long> {
        val result = HashSet<Long>()
        photoIds.distinct().chunked(900).forEach { chunk ->
            readableDatabase
                .rawQuery("SELECT photo_id FROM done WHERE version>=$version AND photo_id IN (${chunk.joinToString(",")})", null)
                .use { c -> while (c.moveToNext()) result += c.getLong(0) }
        }
        return result
    }

    /**
     * Saves a batch of photos, replacing any faces they had (a photo is only read again when its
     * file changed or the pipeline version moved on). Returns the new face ids per photo.
     */
    fun save(batch: List<PhotoFaces>, version: Int = VERSION): Map<Long, List<Long>> = tx {
        val ids = HashMap<Long, List<Long>>()
        for (photo in batch) {
            delete("faces", "photo_id=?", arrayOf(photo.photoId.toString()))
            ids[photo.photoId] =
                photo.faces.map { f ->
                    insertOrThrow(
                        "faces",
                        null,
                        ContentValues().apply {
                            put("photo_id", photo.photoId)
                            put("x", f.x)
                            put("y", f.y)
                            put("w", f.w)
                            put("h", f.h)
                            put("det_score", f.score)
                            put("px", f.px)
                            put("yaw", f.yaw)
                            f.embedding?.let { put("embedding", Float16.pack(it)) }
                            f.eyesClosed?.let { put("eyes_closed_prob", it) }
                            f.leftOpen?.let { put("left_open", it) }
                            f.rightOpen?.let { put("right_open", it) }
                            f.sunglasses?.let { put("sunglasses", it) }
                            f.glasses?.let { put("glasses", it) }
                            f.mask?.let { put("mask", it) }
                        },
                    )
                }
            insertWithOnConflict(
                "done",
                null,
                ContentValues().apply {
                    put("photo_id", photo.photoId)
                    put("version", version)
                    put("modified", photo.modified)
                    put("faces", photo.faces.size)
                    put("failed", if (photo.failed) 1 else 0)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
        ids
    }

    /** Forgets photos that left the library (or whose file changed and must be read again). */
    fun forget(photoIds: Collection<Long>) = tx {
        photoIds.chunked(900).forEach { chunk ->
            val list = chunk.joinToString(",")
            execSQL("DELETE FROM faces WHERE photo_id IN ($list)")
            execSQL("DELETE FROM done WHERE photo_id IN ($list)")
        }
    }

    // ---- Faces ----------------------------------------------------------------------------

    private fun face(c: Cursor, withEmbedding: Boolean) =
        Face(
            id = c.getLong(0),
            photoId = c.getLong(1),
            x = c.getFloat(2),
            y = c.getFloat(3),
            w = c.getFloat(4),
            h = c.getFloat(5),
            score = c.getFloat(6),
            px = c.getInt(7),
            yaw = c.getFloat(8),
            eyesClosed = if (c.isNull(9)) null else c.getFloat(9),
            sunglasses = if (c.isNull(10)) null else c.getFloat(10),
            personId = if (c.isNull(11)) null else c.getLong(11),
            locked = c.getInt(12) != 0,
            embedding = if (withEmbedding && !c.isNull(13)) Float16.unpack(c.getBlob(13)) else null,
        )

    private val faceColumns = "id,photo_id,x,y,w,h,det_score,px,yaw,eyes_closed_prob,sunglasses,person_id,locked"

    /** Faces per photo, largest first. Photos without faces are absent. */
    fun faces(photoIds: Collection<Long>, withEmbedding: Boolean = false): Map<Long, List<Face>> {
        val result = HashMap<Long, MutableList<Face>>()
        val columns = faceColumns + if (withEmbedding) ",embedding" else ""
        photoIds.distinct().chunked(900).forEach { chunk ->
            readableDatabase.rawQuery("SELECT $columns FROM faces WHERE photo_id IN (${chunk.joinToString(",")})", null).use { c ->
                while (c.moveToNext()) face(c, withEmbedding).let { result.getOrPut(it.photoId) { ArrayList() } += it }
            }
        }
        result.values.forEach { list -> list.sortByDescending { it.w * it.h } }
        return result
    }

    fun face(id: Long): Face? =
        readableDatabase.rawQuery("SELECT $faceColumns,embedding FROM faces WHERE id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) face(c, true) else null
        }

    /** Every face with an embedding, for clustering. */
    internal fun clusterFaces(): List<Face> =
        readableDatabase.rawQuery("SELECT $faceColumns,embedding FROM faces WHERE embedding IS NOT NULL ORDER BY id", null).use { c ->
            val list = ArrayList<Face>(c.count)
            while (c.moveToNext()) list += face(c, true)
            list
        }

    /** Faces of one person, newest photo order is up to the caller. */
    fun facesOf(personId: Long): List<Face> =
        readableDatabase.rawQuery("SELECT $faceColumns FROM faces WHERE person_id=? ORDER BY det_score*px DESC", arrayOf(personId.toString())).use { c ->
            val list = ArrayList<Face>()
            while (c.moveToNext()) list += face(c, false)
            list
        }

    /** Moves one face to a person (or out of every person with null). Clustering leaves it there. */
    fun moveFace(faceId: Long, personId: Long?) = tx {
        execSQL("UPDATE faces SET person_id=?,locked=1 WHERE id=?", arrayOf<Any?>(personId, faceId))
        refreshCountsIn(this)
    }

    // ---- People ---------------------------------------------------------------------------

    private fun person(c: Cursor): Person {
        val number = if (c.isNull(2)) null else c.getInt(2)
        val name = c.getString(1)
        return Person(
            id = c.getLong(0),
            name = name ?: number?.let { "P$it" } ?: "Someone",
            named = name != null,
            number = number,
            isMe = c.getInt(3) != 0,
            hidden = c.getInt(4) != 0,
            coverFaceId = if (c.isNull(5)) null else c.getLong(5),
            faces = c.getInt(6),
            photos = c.getInt(7),
            kind = if (c.isNull(8)) null else c.getString(8),
        )
    }

    private val personColumns = "id,name,number,is_me,hidden,cover_face_id,faces,photos,kind"

    /** People with enough faces to be shown, most photographed first. [all] adds hidden and rare ones. */
    fun people(all: Boolean = false): List<Person> =
        readableDatabase
            .rawQuery(
                "SELECT $personColumns FROM people " + (if (all) "" else "WHERE hidden=0 AND kind IS NULL AND number IS NOT NULL AND (faces>=${FaceClustering.MIN_FACES} OR name IS NOT NULL OR is_me=1) ") +
                    "ORDER BY is_me DESC,faces DESC,id",
                null,
            )
            .use { c ->
                val list = ArrayList<Person>()
                while (c.moveToNext()) list += person(c)
                list
            }

    fun person(id: Long): Person? =
        readableDatabase.rawQuery("SELECT $personColumns FROM people WHERE id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) person(c) else null
        }

    /** The owner as confirmed, or else the most photographed person as a suggestion. */
    fun me(): Pair<Person, Boolean>? {
        readableDatabase.rawQuery("SELECT $personColumns FROM people WHERE is_me=1 LIMIT 1", null).use { c ->
            if (c.moveToFirst()) return person(c) to true
        }
        return people().firstOrNull()?.let { it to false }
    }

    /** People in each photo, one entry per person. Photos without people are absent. */
    fun peopleIn(photoIds: Collection<Long>): Map<Long, List<PersonRef>> {
        val people = people(all = true).associateBy { it.id }
        val result = HashMap<Long, MutableList<PersonRef>>()
        photoIds.distinct().chunked(900).forEach { chunk ->
            readableDatabase
                .rawQuery(
                    "SELECT DISTINCT photo_id,person_id FROM faces WHERE person_id IS NOT NULL AND photo_id IN (${chunk.joinToString(",")})",
                    null,
                )
                .use { c ->
                    while (c.moveToNext()) {
                        val person = people[c.getLong(1)] ?: continue
                        result.getOrPut(c.getLong(0)) { ArrayList() } += person.ref()
                    }
                }
        }
        return result
    }

    /** Every photo this person is in, as photo ids (order by photo date is up to the caller). */
    fun photosOf(personId: Long): List<Long> =
        readableDatabase.rawQuery("SELECT DISTINCT photo_id FROM faces WHERE person_id=? ORDER BY photo_id", arrayOf(personId.toString())).use { c ->
            val list = ArrayList<Long>(c.count)
            while (c.moveToNext()) list += c.getLong(0)
            list
        }

    /**
     * Photos where [personId] is the only one clearly there: no other person, and no other face
     * big enough to recognise ([CLEAR_FACE_PX] in a 1024 preview). Faces far in the background do
     * not count. Photo ids, in id order.
     */
    fun onlyPhotosOf(personId: Long): List<Long> =
        readableDatabase
            .rawQuery(
                """SELECT DISTINCT photo_id FROM faces WHERE person_id=? AND photo_id NOT IN (
                SELECT photo_id FROM faces WHERE (person_id IS NOT NULL AND person_id<>?) OR (person_id IS NULL AND px>=?))
                ORDER BY photo_id""",
                arrayOf(personId.toString(), personId.toString(), CLEAR_FACE_PX.toString()),
            )
            .use { c ->
                val list = ArrayList<Long>(c.count)
                while (c.moveToNext()) list += c.getLong(0)
                list
            }

    /** A name the owner chose; blank goes back to the automatic "P3". */
    fun rename(personId: Long, name: String?) {
        writableDatabase.execSQL("UPDATE people SET name=? WHERE id=?", arrayOf<Any?>(name?.trim()?.takeIf { it.isNotEmpty() }, personId))
    }

    /** The owner's choice of photo for this person's face. */
    fun setCover(personId: Long, photoId: Long) = tx {
        execSQL("UPDATE people SET cover_photo=? WHERE id=?", arrayOf<Any>(photoId, personId))
        refreshCountsIn(this)
    }

    /**
     * Photos of people in which none of [chosen] was found. In [Without.sure] every face is someone
     * else the owner can see on the People page (or hid, or called a stranger). One face that matched
     * nobody, or someone who looks like a chosen person, is enough for [Without.unsure].
     */
    fun without(chosen: Set<Long>): Without {
        if (chosen.isEmpty()) return Without(emptyList(), emptyList())
        val all = people(all = true).associateBy { it.id }
        val shown = people().map { it.id }.toHashSet()
        val alike = chosen.flatMap { similarTo(it, Int.MAX_VALUE) }.mapTo(HashSet()) { it.first }
        class Seen(var clear: Boolean = false, var chosen: Boolean = false, var doubt: Boolean = false)
        val photos = LinkedHashMap<Long, Seen>()
        readableDatabase.rawQuery("SELECT photo_id,person_id,px FROM faces", null).use { c ->
            while (c.moveToNext()) {
                val id = if (c.isNull(1)) null else c.getLong(1)
                val person = id?.let(all::get)
                // A statue is nobody.
                if (person?.art == true) continue
                val seen = photos.getOrPut(c.getLong(0)) { Seen() }
                if (c.getInt(2) >= CLEAR_FACE_PX) seen.clear = true
                if (id != null && id in chosen) seen.chosen = true
                val told = person != null && (person.hidden || person.kind != null || person.id in shown)
                if (!told || id in alike) seen.doubt = true
            }
        }
        val without = photos.entries.filter { it.value.clear && !it.value.chosen }
        val (unsure, sure) = without.partition { it.value.doubt }
        return Without(sure.map { it.key }, unsure.map { it.key })
    }

    /** Marks the owner (null clears it). Only one person is the owner. */
    fun setMe(personId: Long?) = tx {
        execSQL("UPDATE people SET is_me=0")
        if (personId != null) execSQL("UPDATE people SET is_me=1,hidden=0 WHERE id=?", arrayOf(personId))
        execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('me_confirmed',?)", arrayOf<Any?>(if (personId != null) "1" else "0"))
    }

    /** Marks what a person is ([Person.ART], [Person.STRANGER]), or null for a real person again. */
    fun setKind(personId: Long, kind: String?) {
        writableDatabase.execSQL("UPDATE people SET kind=? WHERE id=?", arrayOf<Any?>(kind, personId))
    }

    /** Back among People: not hidden, not marked. */
    fun showAgain(personId: Long) {
        writableDatabase.execSQL("UPDATE people SET hidden=0,kind=NULL WHERE id=?", arrayOf<Any>(personId))
    }

    fun hide(personId: Long, hidden: Boolean = true) {
        writableDatabase.execSQL("UPDATE people SET hidden=? WHERE id=?", arrayOf<Any>(if (hidden) 1 else 0, personId))
    }

    /**
     * Joins [drop] into [keep]: its faces move over, and the kept person takes the other's name or
     * "me" when it has none. The two are never split again by clustering.
     */
    fun merge(keep: Long, drop: Long) {
        if (keep == drop) return
        tx { mergeIn(this, keep, drop, byOwner = true) }
    }

    internal fun mergeIn(db: SQLiteDatabase, keep: Long, drop: Long, byOwner: Boolean) {
        val a = person(keep) ?: return
        val b = person(drop) ?: return
        // The kept person looks like both until the next regroup, so suggestions stay right.
        val cs = centroids()
        val ca = cs[keep]
        val cb = cs[drop]
        if (ca != null && cb != null) {
            val mixed = FaceClustering.unit(FloatArray(ca.size) { ca[it] * a.faces + cb[it] * b.faces })
            db.execSQL("UPDATE people SET centroid=? WHERE id=?", arrayOf<Any>(Float16.pack(mixed), keep))
        }
        db.execSQL("UPDATE faces SET person_id=?" + (if (byOwner) ",locked=1" else "") + " WHERE person_id=?", arrayOf(keep, drop))
        if (byOwner) db.execSQL("UPDATE faces SET locked=1 WHERE person_id=?", arrayOf(keep))
        val values = ContentValues()
        if (!a.named && b.named) values.put("name", b.name)
        if (b.isMe) values.put("is_me", 1)
        if (a.number == null || (b.number != null && b.number < a.number)) b.number?.let { values.put("number", it) }
        if (a.hidden && !b.hidden) values.put("hidden", 0)
        if (values.size() > 0) db.update("people", values, "id=?", arrayOf(keep.toString()))
        db.execSQL("UPDATE people SET cover_photo=COALESCE(cover_photo,(SELECT cover_photo FROM people WHERE id=?)) WHERE id=?", arrayOf<Any>(drop, keep))
        db.delete("people", "id=?", arrayOf(drop.toString()))
        refreshCountsIn(db)
    }

    /** People the owner hid or marked as a statue or a stranger, most photographed first. */
    fun hiddenPeople(): List<Person> =
        readableDatabase.rawQuery("SELECT $personColumns FROM people WHERE (hidden=1 OR kind IS NOT NULL) AND faces>0 ORDER BY faces DESC,id", null).use { c ->
            val list = ArrayList<Person>()
            while (c.moveToNext()) list += person(c)
            list
        }

    /**
     * Pairs of shown people who look like one person split in two (by angle, light, glasses or
     * years), most alike first: their average faces are at least [MERGE_HINT] alike, they never
     * appear in the same photo, and the owner has not said they are different.
     */
    fun mergeSuggestions(limit: Int = 30): List<Triple<Long, Long, Float>> {
        val shown = people()
        if (shown.size < 2) return emptyList()
        val centroids = centroids()
        val ids = shown.map { it.id }.filter { it in centroids }
        val photos = HashMap<Long, HashSet<Long>>()
        ids.chunked(900).forEach { chunk ->
            readableDatabase.rawQuery("SELECT DISTINCT person_id,photo_id FROM faces WHERE person_id IN (${chunk.joinToString(",")})", null).use { c ->
                while (c.moveToNext()) photos.getOrPut(c.getLong(0)) { HashSet() } += c.getLong(1)
            }
        }
        val rejected = HashSet<Pair<Long, Long>>()
        readableDatabase.rawQuery("SELECT a,b FROM not_same", null).use { c -> while (c.moveToNext()) rejected += c.getLong(0) to c.getLong(1) }
        val named = shown.filter { it.named || it.isMe }.map { it.id }.toHashSet()
        val out = ArrayList<Triple<Long, Long, Float>>()
        for (i in ids.indices) for (j in i + 1 until ids.size) {
            val a = ids[i]
            val b = ids[j]
            val s = FaceClustering.dot(centroids.getValue(a), centroids.getValue(b))
            if (s < MERGE_HINT) continue
            if ((minOf(a, b) to maxOf(a, b)) in rejected) continue
            if (a in named && b in named) continue
            val pa = photos[a] ?: continue
            val pb = photos[b] ?: continue
            if (pa.any { it in pb }) continue
            out += Triple(a, b, s)
        }
        // And strays next to the person they resemble most: nowhere else could they be put together.
        strays(null).forEach { s -> s.likely.firstOrNull()?.takeIf { it.second >= MERGE_HINT }?.let { out += Triple(it.first, s.person.id, it.second) } }
        return out.sortedByDescending { it.third }.take(limit)
    }

    /** The strays clearly seen in [photoIds] (null: in any photo), those most like someone known first. */
    fun strays(photoIds: Collection<Long>?): List<Stray> {
        val within = photoIds?.toHashSet()
        val shown = people().map { it.id }.toHashSet()
        val few = people(all = true).filter { it.id !in shown && !it.hidden && it.kind == null && it.faces in 1 until FaceClustering.MIN_FACES }.associateBy { it.id }
        if (few.isEmpty()) return emptyList()
        val faces = HashMap<Long, ArrayList<Face>>()
        few.keys.chunked(900).forEach { chunk ->
            readableDatabase.rawQuery("SELECT $faceColumns,embedding FROM faces WHERE embedding IS NOT NULL AND person_id IN (${chunk.joinToString(",")})", null).use { c ->
                while (c.moveToNext()) face(c, true).let { faces.getOrPut(it.personId!!) { ArrayList() } += it }
            }
        }
        val seen = faces.filterValues { list -> list.any { it.px >= CLEAR_FACE_PX && (within == null || it.photoId in within) } }
        if (seen.isEmpty()) return emptyList()
        val known = centroids().filterKeys { it in shown }
        // Who else is in the strays' photos: one person is never in a photo twice.
        val beside = HashMap<Long, HashSet<Long>>()
        seen.values.flatten().map { it.photoId }.distinct().chunked(900).forEach { chunk ->
            readableDatabase.rawQuery("SELECT photo_id,person_id FROM faces WHERE person_id IS NOT NULL AND photo_id IN (${chunk.joinToString(",")})", null).use { c ->
                while (c.moveToNext()) beside.getOrPut(c.getLong(0)) { HashSet() } += c.getLong(1)
            }
        }
        val rejected = HashSet<Pair<Long, Long>>()
        readableDatabase.rawQuery("SELECT a,b FROM not_same", null).use { c -> while (c.moveToNext()) rejected += c.getLong(0) to c.getLong(1) }
        return seen
            .map { (id, list) ->
                val first = list.first().embedding!!
                val look = FaceClustering.unit(FloatArray(first.size) { i -> list.sumOf { it.embedding!![i].toDouble() }.toFloat() })
                val others = list.flatMapTo(HashSet()) { beside[it.photoId].orEmpty() }
                val likely =
                    known.filter { (p, c) -> c.size == look.size && p !in others && (minOf(p, id) to maxOf(p, id)) !in rejected }
                        .map { (p, c) -> p to FaceClustering.dot(look, c) }
                        .sortedByDescending { it.second }
                Stray(few.getValue(id), list.map { it.photoId }.distinct().filter { within == null || it in within }, likely)
            }
            .sortedByDescending { it.likely.firstOrNull()?.second ?: -1f }
    }

    /**
     * Shown people who look like [personId], most alike first: used right after a merge, when the
     * merged face is clearer. Looser than [mergeSuggestions] because the owner picks from them.
     * People in the same photo as them, and pairs the owner called different, are left out.
     */
    fun similarTo(personId: Long, limit: Int = 8, floor: Float = MERGE_HINT - 0.1f): List<Pair<Long, Float>> {
        val centroids = centroids()
        val target = centroids[personId] ?: return emptyList()
        val shown = people().map { it.id }.filter { it != personId && it in centroids }
        val mine = HashSet<Long>()
        readableDatabase.rawQuery("SELECT DISTINCT photo_id FROM faces WHERE person_id=?", arrayOf(personId.toString())).use { c ->
            while (c.moveToNext()) mine += c.getLong(0)
        }
        val rejected = HashSet<Long>()
        readableDatabase.rawQuery("SELECT a,b FROM not_same WHERE a=? OR b=?", arrayOf(personId.toString(), personId.toString())).use { c ->
            while (c.moveToNext()) rejected += if (c.getLong(0) == personId) c.getLong(1) else c.getLong(0)
        }
        val alike =
            shown.filter { it !in rejected }
                .map { it to FaceClustering.dot(target, centroids.getValue(it)) }
                .filter { it.second >= floor }
                .sortedByDescending { it.second }
        if (alike.isEmpty()) return emptyList()
        val together = HashSet<Long>()
        alike.map { it.first }.chunked(900).forEach { chunk ->
            readableDatabase.rawQuery("SELECT DISTINCT person_id,photo_id FROM faces WHERE person_id IN (${chunk.joinToString(",")})", null).use { c ->
                while (c.moveToNext()) if (c.getLong(1) in mine) together += c.getLong(0)
            }
        }
        return alike.filter { it.first !in together }.take(limit)
    }

    /**
     * Photos where everyone in them is someone the owner marked a stranger: at least one stranger,
     * nobody else they know, and no clear face that was never grouped (it may be someone seen once).
     */
    fun strangerPhotos(): List<Long> =
        readableDatabase
            .rawQuery(
                """SELECT f.photo_id FROM faces f LEFT JOIN people p ON p.id=f.person_id GROUP BY f.photo_id
                HAVING SUM(CASE WHEN p.kind='${Person.STRANGER}' THEN 1 ELSE 0 END) > 0
                AND SUM(CASE WHEN f.person_id IS NOT NULL AND (p.kind IS NULL OR p.kind<>'${Person.STRANGER}') THEN 1 ELSE 0 END) = 0
                AND SUM(CASE WHEN f.person_id IS NULL AND f.w >= 0.12 THEN 1 ELSE 0 END) = 0""",
                null,
            )
            .use { c ->
                val ids = ArrayList<Long>()
                while (c.moveToNext()) ids += c.getLong(0)
                ids
            }

    /** The owner says these two are different people: never suggest them again. */
    fun notSame(a: Long, b: Long) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO not_same(a,b) VALUES(?,?)", arrayOf<Any>(minOf(a, b), maxOf(a, b)))
    }

    // ---- Clustering support ---------------------------------------------------------------

    internal fun centroids(): Map<Long, FloatArray> {
        val result = HashMap<Long, FloatArray>()
        readableDatabase.rawQuery("SELECT id,centroid FROM people WHERE centroid IS NOT NULL", null).use { c ->
            while (c.moveToNext()) result[c.getLong(0)] = Float16.unpack(c.getBlob(1))
        }
        return result
    }

    /**
     * Applies a clustering result: face to person assignments (new people are negative ids from
     * [FaceClustering]) and merges of existing people. Returns the id map for new people.
     */
    internal fun apply(result: ClusterResult): Map<Long, Long> = tx {
        val ids = HashMap<Long, Long>()
        for ((keep, drop) in result.merges) mergeIn(this, keep, drop, byOwner = false)
        for (temp in result.newPeople) ids[temp] = insertOrThrow("people", null, ContentValues().apply { putNull("name") })
        val update = compileStatement("UPDATE faces SET person_id=? WHERE id=? AND locked=0")
        for ((face, person) in result.assignments) {
            update.clearBindings()
            val id = if (person == null) null else ids[person] ?: person
            if (id == null) update.bindNull(1) else update.bindLong(1, id)
            update.bindLong(2, face)
            update.executeUpdateDelete()
        }
        // Empty people go, unless the owner named them or marked them as "me".
        execSQL("DELETE FROM people WHERE name IS NULL AND is_me=0 AND id NOT IN (SELECT DISTINCT person_id FROM faces WHERE person_id IS NOT NULL)")
        refreshCountsIn(this)
        ids
    }

    internal fun saveCentroids(centroids: Map<Long, FloatArray>) = tx {
        val update = compileStatement("UPDATE people SET centroid=? WHERE id=?")
        centroids.forEach { (id, c) ->
            update.clearBindings()
            update.bindBlob(1, Float16.pack(c))
            update.bindLong(2, id)
            update.executeUpdateDelete()
        }
    }

    /** Counts, covers and P-numbers. A person gets the next number once they reach [minFaces]. */
    internal fun refreshCountsIn(db: SQLiteDatabase, minFaces: Int = FaceClustering.MIN_FACES) {
        db.execSQL(
            """UPDATE people SET faces=(SELECT COUNT(*) FROM faces WHERE person_id=people.id),
            photos=(SELECT COUNT(DISTINCT photo_id) FROM faces WHERE person_id=people.id),
            cover_face_id=COALESCE((SELECT id FROM faces WHERE person_id=people.id AND photo_id=people.cover_photo ORDER BY px DESC LIMIT 1),
            (SELECT id FROM faces WHERE person_id=people.id ORDER BY (yaw<0.35) DESC,px*det_score DESC LIMIT 1))"""
        )
        var next =
            db.rawQuery("SELECT COALESCE(MAX(number),0) FROM people", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 } + 1
        db.rawQuery("SELECT id FROM people WHERE number IS NULL AND (faces>=? OR name IS NOT NULL OR is_me=1) ORDER BY faces DESC,id", arrayOf(minFaces.toString()))
            .use { c ->
                val ids = ArrayList<Long>()
                while (c.moveToNext()) ids += c.getLong(0)
                ids
            }
            .forEach { id -> db.execSQL("UPDATE people SET number=? WHERE id=?", arrayOf<Any>(next++, id)) }
    }

    fun meta(key: String): String? =
        readableDatabase.rawQuery("SELECT value FROM meta WHERE key=?", arrayOf(key)).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    fun setMeta(key: String, value: String?) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES(?,?)", arrayOf<Any?>(key, value))
    }

    companion object {
        const val DB_NAME = "faces.db"

        /**
         * Average faces this alike are suggested as one person. On the owner's library, fragments
         * of one person sat at 0.45 to 0.70; different people stayed below about 0.2.
         */
        const val MERGE_HINT = 0.45f

        /** A face at least this big (px in a 1024 preview) is someone in the photo, not a passer-by. */
        const val CLEAR_FACE_PX = 40

        /** Bump when detection or the embedding model changes; photos are then read again. */
        const val VERSION = 1
    }
}
