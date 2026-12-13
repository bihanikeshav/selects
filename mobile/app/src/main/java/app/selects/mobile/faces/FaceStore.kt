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

/** Faces that belong to nobody yet, the clearest first, and who they may be, most alike first. */
class Nameless(val faces: List<Face>, val likely: List<Pair<Long, Float>>, val stack: Long? = null)

/** Photo ids without the chosen people: certainly, and perhaps. */
class Without(val sure: List<Long>, val unsure: List<Long>, /** The faces that leave [unsure] open. */ val doubts: List<Long> = emptyList())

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
class FaceStore(private val context: Context, name: String = DB_NAME) : app.selects.mobile.Store(context, name, 1) {
    /** When each photo was taken (see [SameDay]). Replaced in tests. */
    internal var taken: () -> Map<Long, Long> = {
        runCatching {
            app.selects.mobile.PhotoStore(context).use { store ->
                store.readableDatabase.rawQuery("SELECT id,taken FROM photos WHERE taken>0", null).use { c ->
                    HashMap<Long, Long>(c.count * 2).also { while (c.moveToNext()) it[c.getLong(0)] = c.getLong(1) }
                }
            }
        }.getOrDefault(emptyMap())
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onOpen(db: SQLiteDatabase) {
        // Pairs the owner said are different people; added after the first release, so created here.
        if (!db.isReadOnly) {
            db.execSQL("CREATE TABLE IF NOT EXISTS not_same (a INTEGER NOT NULL,b INTEGER NOT NULL,PRIMARY KEY(a,b))")
            // Faces the owner said are not someone.
            db.execSQL("CREATE TABLE IF NOT EXISTS not_them (face_id INTEGER NOT NULL,person_id INTEGER NOT NULL,PRIMARY KEY(face_id,person_id))")
            // What the owner said about faces of photos that are gone: a copy of the photo gets it back.
            // [no]: the face is not that person. Without a person, it belongs to nobody.
            db.execSQL("CREATE TABLE IF NOT EXISTS said (id INTEGER PRIMARY KEY AUTOINCREMENT,photo_id INTEGER NOT NULL,embedding BLOB NOT NULL,person_id INTEGER,no INTEGER NOT NULL DEFAULT 0)")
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

    /** Of these photos, the ones read with the current pipeline, and the file version that was read. */
    fun readVersions(photoIds: Collection<Long>): Map<Long, Long> {
        val result = HashMap<Long, Long>()
        photoIds.distinct().chunked(900).forEach { chunk ->
            readableDatabase
                .rawQuery("SELECT photo_id,modified FROM done WHERE version>=$VERSION AND photo_id IN (${chunk.joinToString(",")})", null)
                .use { c -> while (c.moveToNext()) result[c.getLong(0)] = c.getLong(1) }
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
     * file changed or the pipeline version moved on). Who the faces are stays: a changed date or a
     * smaller copy must never make the owner answer again. Returns the new face ids per photo.
     */
    fun save(batch: List<PhotoFaces>, version: Int = VERSION): Map<Long, List<Long>> = tx {
        val ids = HashMap<Long, List<Long>>()
        val before = faces(batch.map { it.photoId }, withEmbedding = true)
        var told: List<Said>? = null
        for (photo in batch) {
            val old = before[photo.photoId].orEmpty()
            if (photo.failed && old.isNotEmpty()) {
                // It could be read once: what is known stays, and it is not tried at every start.
                execSQL("UPDATE done SET modified=?,version=?,failed=1 WHERE photo_id=?", arrayOf<Any>(photo.modified, version, photo.photoId))
                ids[photo.photoId] = old.map { it.id }
                continue
            }
            // What the owner said without a face to point at ([addTo]) does not depend on the faces found.
            delete("faces", "photo_id=? AND px>0", arrayOf(photo.photoId.toString()))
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
            val fresh = ids.getValue(photo.photoId)
            val kept = same(old, photo.faces)
            for ((was, now) in kept) {
                execSQL("UPDATE faces SET person_id=?,locked=? WHERE id=?", arrayOf<Any?>(old[was].personId, if (old[was].locked) 1 else 0, fresh[now]))
                execSQL("UPDATE OR REPLACE not_them SET face_id=? WHERE face_id=?", arrayOf<Any>(fresh[now], old[was].id))
            }
            val unknown = photo.faces.indices.filter { i -> kept.none { it.second == i } && photo.faces[i].embedding != null }
            if (unknown.isNotEmpty()) {
                val all = told ?: said().also { told = it }
                // One person is in a photo once.
                val here = kept.mapNotNullTo(HashSet()) { old[it.first].personId }
                for (i in unknown) {
                    val e = photo.faces[i].embedding!!
                    val match = all.filter { it.embedding.size == e.size && it.photoId != photo.photoId }.map { it to FaceClustering.dot(it.embedding, e) }.filter { it.second >= SAME_PICTURE }.sortedByDescending { it.second }
                    val not = match.filter { it.first.no }.mapTo(HashSet()) { it.first.personId }
                    // Two answers that disagree: the owner is asked again.
                    val who = match.firstOrNull { !it.first.no }?.first?.takeIf { it.personId == null || it.personId !in not }
                    if (who != null && (who.personId == null || here.add(who.personId))) {
                        execSQL("UPDATE faces SET person_id=?,locked=1 WHERE id=?", arrayOf<Any?>(who.personId, fresh[i]))
                        execSQL("UPDATE people SET cover_photo=? WHERE id=? AND cover_photo=? AND cover_photo NOT IN (SELECT photo_id FROM faces)", arrayOf<Any?>(photo.photoId, who.personId, who.photoId))
                    }
                    match.filter { it.first.no }.forEach { (s, _) -> execSQL("INSERT OR IGNORE INTO not_them(face_id,person_id) VALUES(?,?)", arrayOf<Any?>(fresh[i], s.personId)) }
                }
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

    /** One answer of the owner: this face is [personId], or ([no]) is not. */
    private class Said(val photoId: Long, val embedding: FloatArray, val personId: Long?, val no: Boolean)

    /** Every answer about a face: of the photos here, and of those that are gone. */
    private fun said(): List<Said> {
        val out = ArrayList<Said>()
        fun read(sql: String) = readableDatabase.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) out += Said(c.getLong(0), Float16.unpack(c.getBlob(1)), if (c.isNull(2)) null else c.getLong(2), c.getInt(3) != 0)
        }
        read("SELECT photo_id,embedding,person_id,0 FROM faces WHERE locked=1 AND embedding IS NOT NULL")
        read("SELECT f.photo_id,f.embedding,n.person_id,1 FROM not_them n JOIN faces f ON f.id=n.face_id WHERE f.embedding IS NOT NULL")
        read("SELECT photo_id,embedding,person_id,no FROM said WHERE person_id IS NULL OR person_id IN (SELECT id FROM people) ORDER BY id DESC")
        return out
    }

    /** Which old face is which new one in the same photo, by looks or by place: (old, new) positions. */
    private fun same(old: List<Face>, now: List<NewFace>): List<Pair<Int, Int>> {
        val pairs = ArrayList<Triple<Int, Int, Float>>()
        for (i in old.indices) for (j in now.indices) {
            val a = old[i]
            val b = now[j]
            val x = minOf(a.x + a.w, b.x + b.w) - maxOf(a.x, b.x)
            val y = minOf(a.y + a.h, b.y + b.h) - maxOf(a.y, b.y)
            val shared = if (x <= 0 || y <= 0) 0f else x * y / (a.w * a.h + b.w * b.h - x * y)
            val ea = a.embedding
            val eb = b.embedding
            val alike = if (ea != null && eb != null && ea.size == eb.size) FaceClustering.dot(ea, eb) else null
            // Straightened or cropped, a face is elsewhere but looks the same.
            if (shared >= 0.5f && (alike == null || alike >= 0.2f) || alike != null && alike >= FaceClustering.TIGHT) pairs += Triple(i, j, shared + (alike ?: 0f))
        }
        val usedOld = HashSet<Int>()
        val usedNew = HashSet<Int>()
        return pairs.sortedByDescending { it.third }.filter { (i, j, _) -> i !in usedOld && j !in usedNew && usedOld.add(i) && usedNew.add(j) }.map { it.first to it.second }
    }

    internal fun lastFace(): Long = readableDatabase.rawQuery("SELECT COALESCE(MAX(id),0) FROM faces", null).use { if (it.moveToFirst()) it.getLong(0) else 0 }

    /** These photos hold a face worth a closer look: they are read again, and keep who is in them. */
    fun readAgain(photoIds: Collection<Long>) = tx {
        photoIds.chunked(900).forEach { execSQL("UPDATE done SET modified=-1 WHERE photo_id IN (${it.joinToString(",")})") }
    }

    fun waitingAgain(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM done WHERE modified=-1", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** Forgets photos that left the library. What the owner said about their faces is kept for a copy. */
    fun forget(photoIds: Collection<Long>) = tx {
        photoIds.chunked(900).forEach { chunk ->
            val list = chunk.joinToString(",")
            execSQL("INSERT INTO said(photo_id,embedding,person_id,no) SELECT photo_id,embedding,person_id,0 FROM faces WHERE locked=1 AND embedding IS NOT NULL AND photo_id IN ($list)")
            execSQL("INSERT INTO said(photo_id,embedding,person_id,no) SELECT f.photo_id,f.embedding,n.person_id,1 FROM not_them n JOIN faces f ON f.id=n.face_id WHERE f.embedding IS NOT NULL AND f.photo_id IN ($list)")
            execSQL("DELETE FROM faces WHERE photo_id IN ($list)")
            execSQL("DELETE FROM done WHERE photo_id IN ($list)")
        }
        execSQL("DELETE FROM not_them WHERE face_id NOT IN (SELECT id FROM faces)")
        execSQL("DELETE FROM said WHERE id NOT IN (SELECT id FROM said ORDER BY id DESC LIMIT 5000)")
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

    /** Faces per photo, largest first. Photos without faces are absent. [added]: also people the owner added without a face, see [addTo]. */
    fun faces(photoIds: Collection<Long>, withEmbedding: Boolean = false, added: Boolean = false): Map<Long, List<Face>> {
        val result = HashMap<Long, MutableList<Face>>()
        val columns = faceColumns + if (withEmbedding) ",embedding" else ""
        photoIds.distinct().chunked(900).forEach { chunk ->
            readableDatabase.rawQuery("SELECT $columns FROM faces WHERE photo_id IN (${chunk.joinToString(",")})" + if (added) "" else " AND px>0", null).use { c ->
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

    /** Changes whenever a face, a person or an answer does. */
    fun stamp(): String =
        readableDatabase
            .rawQuery(
                """SELECT (SELECT COUNT(*)||','||COALESCE(MAX(id),0)||','||TOTAL(id%9973*(COALESCE(person_id,-1)%9967+2))||','||TOTAL(locked*(id%9973+1)) FROM faces),
                (SELECT COUNT(*)||','||TOTAL(id*(faces+1))||','||TOTAL(id*(hidden*4+is_me*2+(name IS NOT NULL)+LENGTH(COALESCE(kind,''))*8)) FROM people),
                (SELECT COUNT(*)||','||TOTAL(face_id%9973*(person_id%9967+2)) FROM not_them),(SELECT COUNT(*)||','||TOTAL(a%9973*(b%9967+2)) FROM not_same)""",
                null,
            )
            .use { c -> if (c.moveToFirst()) (0 until 4).joinToString(";") { c.getString(it).orEmpty() } else "" }

    /** [rows], without what has been settled, read again or ruled out since they were saved. */
    /** [once]: a face said not to be the person asked about is not asked about again for the next one. */
    internal fun stillOpen(rows: List<Questions.Row>, once: Boolean = false): List<Nameless> {
        val shown = people().associateBy { it.id }
        val refused = refused()
        val apart = HashSet<Pair<Long, Long>>()
        readableDatabase.rawQuery("SELECT a,b FROM not_same", null).use { c -> while (c.moveToNext()) apart += c.getLong(0) to c.getLong(1) }
        val faces = HashMap<Long, Face>()
        rows.flatMap { it.faces }.distinct().chunked(900).forEach { chunk ->
            readableDatabase.rawQuery("SELECT $faceColumns FROM faces WHERE id IN (${chunk.joinToString(",")})", null).use { c -> while (c.moveToNext()) face(c, false).let { faces[it.id] = it } }
        }
        return rows.mapNotNull { r ->
            val here = r.faces.mapNotNull(faces::get).filter { f -> if (r.stack != null) f.personId == r.stack else !f.locked && f.personId !in shown }
            if (here.isEmpty() || r.stack != null && shown[r.stack].let { it == null || it.named || it.isMe }) return@mapNotNull null
            val likely = r.likely.filter { (p, _) -> p in shown && here.none { (it.id to p) in refused } && (r.stack == null || (minOf(p, r.stack) to maxOf(p, r.stack)) !in apart) }
            if (r.stack != null && likely.isEmpty() || once && r.likely.firstOrNull()?.first != likely.firstOrNull()?.first) null else Nameless(here, likely, r.stack)
        }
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
        readableDatabase.rawQuery("SELECT $faceColumns FROM faces WHERE person_id=? AND px>0 ORDER BY det_score*px DESC", arrayOf(personId.toString())).use { c ->
            val list = ArrayList<Face>()
            while (c.moveToNext()) list += face(c, false)
            list
        }

    /** Moves one face to a person (or out of every person with null). Clustering leaves it there. */
    fun moveFace(faceId: Long, personId: Long?) = tx {
        execSQL("UPDATE faces SET person_id=?,locked=1 WHERE id=?", arrayOf<Any?>(personId, faceId))
        refreshCountsIn(this)
    }

    /** The owner says [personId] is in this photo, where no face of theirs was found: from behind, or hidden. */
    fun addTo(photoId: Long, personId: Long) = tx {
        checkNotNull(person(personId)) { "No person $personId" }
        if (personId !in peopleHere(photoId)) {
            insertOrThrow(
                "faces", null,
                ContentValues().apply {
                    put("photo_id", photoId)
                    listOf("x", "y", "w", "h", "det_score").forEach { put(it, 0f) }
                    put("px", 0)
                    put("person_id", personId)
                    put("locked", 1)
                },
            )
            refreshCountsIn(this)
        }
    }

    /** Takes [addTo] back. */
    fun takeFrom(photoId: Long, personId: Long) = tx {
        delete("faces", "photo_id=? AND person_id=? AND px=0", arrayOf(photoId.toString(), personId.toString()))
        refreshCountsIn(this)
    }

    /** Who is in each photo, also those added without a face. */
    private fun present(): HashMap<Long, HashSet<Long>> =
        readableDatabase.rawQuery("SELECT DISTINCT photo_id,person_id FROM faces WHERE person_id IS NOT NULL", null).use { c ->
            HashMap<Long, HashSet<Long>>().also { while (c.moveToNext()) it.getOrPut(c.getLong(0)) { HashSet() } += c.getLong(1) }
        }

    private fun peopleHere(photoId: Long): Set<Long> =
        readableDatabase.rawQuery("SELECT person_id FROM faces WHERE photo_id=? AND person_id IS NOT NULL", arrayOf(photoId.toString())).use { c ->
            HashSet<Long>().also { while (c.moveToNext()) it += c.getLong(0) }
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
     * nobody, or someone who looks like a chosen person, is enough for [Without.unsure], unless it
     * clearly looks like none of them, or is only a small face in the background that does not
     * resemble them either.
     */
    fun without(chosen: Set<Long>): Without {
        if (chosen.isEmpty()) return Without(emptyList(), emptyList())
        val all = people(all = true).associateBy { it.id }
        val shown = people().map { it.id }.toHashSet()
        fun settled(p: Person?) = p != null && (p.named || p.isMe)
        // Two people the owner named are two people, however alike.
        val alike = chosen.flatMap { c -> similarTo(c, Int.MAX_VALUE).filterNot { settled(all[c]) && settled(all[it.first]) } }.mapTo(HashSet()) { it.first }
        val told = all.values.filter { it.hidden || it.kind != null || it.id in shown }.mapTo(HashSet()) { it.id }
        val others = surelyOthers(chosen, told)
        class Seen(var clear: Boolean = false, var chosen: Boolean = false, val doubts: ArrayList<Long> = ArrayList())
        val photos = LinkedHashMap<Long, Seen>()
        readableDatabase.rawQuery("SELECT photo_id,person_id,px,id FROM faces", null).use { c ->
            while (c.moveToNext()) {
                val id = if (c.isNull(1)) null else c.getLong(1)
                val person = id?.let(all::get)
                // A statue is nobody.
                if (person?.art == true) continue
                val seen = photos.getOrPut(c.getLong(0)) { Seen() }
                if (c.getInt(2) >= CLEAR_FACE_PX) seen.clear = true
                if (id != null && id in chosen) seen.chosen = true
                if (id in alike || (id !in told && c.getLong(3) !in others)) seen.doubts += c.getLong(3)
            }
        }
        val without = photos.entries.filter { it.value.clear && !it.value.chosen }
        val (unsure, sure) = without.partition { it.value.doubts.isNotEmpty() }
        return Without(sure.map { it.key }, unsure.map { it.key }, unsure.flatMap { it.value.doubts })
    }

    /**
     * Of the faces without a person in [told]: those that are none of [chosen]. A clear face has to
     * be a good look at someone, unlike all of them ([NOT_THEM]). A small one in the background
     * ([CLEAR_FACE_PX]) only has to bear no likeness, since nobody can tell who it is; so does a blurred one that
     * is small beside somebody else in the photo ([BACKGROUND_PX]). Faces of one
     * unnamed person stand or fall together: when one of them resembles someone chosen, all do.
     */
    private fun surelyOthers(chosen: Set<Long>, told: Set<Long>): Set<Long> {
        val looks = centroids().filterKeys { it in chosen }
        // Without knowing what a chosen person looks like, nothing is sure.
        if (looks.size < chosen.size) return emptySet()
        val faces = clusterFaces()
        val readable = FaceWorker.clusterInput(faces)
        val refused = refused()
        val likeness =
            faces.map { f ->
                looks.maxOf { (p, look) -> if ((f.id to p) in refused) -1f else if (look.size == f.embedding!!.size) FaceClustering.dot(look, f.embedding) else 1f }
            }
        val biggest = HashMap<Long, Int>()
        readableDatabase.rawQuery("SELECT photo_id,MAX(px) FROM faces GROUP BY photo_id", null).use { c -> while (c.moveToNext()) biggest[c.getLong(0)] = c.getInt(1) }
        fun behind(photo: Long, px: Int) = px < CLEAR_FACE_PX || (px < BACKGROUND_PX && px * 2 <= (biggest[photo] ?: 0))
        val most = HashMap<Long, Float>()
        faces.forEachIndexed { i, f -> f.personId?.let { most[it] = maxOf(most[it] ?: -1f, likeness[i]) } }
        val out = HashSet<Long>()
        faces.forEachIndexed { i, f ->
            if (f.personId != null && f.personId in told) return@forEachIndexed
            val toldNot = looks.keys.all { (f.id to it) in refused }
            if (toldNot || (maxOf(likeness[i], f.personId?.let(most::get) ?: -1f) < NOT_THEM && (readable[i].good || behind(f.photoId, f.px)))) out += f.id
        }
        val every = Everywhere(faces.filter { it.personId in chosen })
        if (chosen.all(every::wellKnown)) {
            val open = faces.filter { f -> f.id !in out && (f.personId == null || f.personId !in told) }
            val unlike = every.all(open) { f, like -> f.px < Everywhere.CLOSE_PX && like(chosen.filterTo(HashSet()) { (f.id to it) in refused }).all { it.alike < Everywhere.NOT_THEM } }
            // Here too, faces of one unnamed person stand or fall together.
            open.indices.groupBy { open[it].personId ?: -open[it].id }.values.forEach { same -> if (same.all { unlike[it] }) same.forEach { out += open[it].id } }
        }
        // Too small to have been looked at any closer.
        readableDatabase.rawQuery("SELECT id,photo_id,px FROM faces WHERE embedding IS NULL AND px<$BACKGROUND_PX", null).use { c ->
            while (c.moveToNext()) if (behind(c.getLong(1), c.getInt(2))) out += c.getLong(0)
        }
        return out
    }

    /**
     * Clear faces that belong to nobody on the People page: alone, or the few of someone seen once
     * or twice. Also people on that page without a name who look like somebody there with a name, or
     * with more photos ([Nameless.stack]). Those that look like someone known come first.
     *
     * [worthAsking]: leaves out what is rarely a face at all (shoes, shirts and trees scored under
     * [ASK_SCORE]), and people who look like nobody known. Those are mostly
     * passers-by; the owner can name them in the photo. Faces that look the same are one question.
     *
     * [these]: exactly these faces, however unclear, since the owner asked to go through them.
     */
    fun nameless(worthAsking: Boolean = true, these: Set<Long>? = null): List<Nameless> {
        val all = people(all = true).associateBy { it.id }
        val shown = people().mapTo(HashSet()) { it.id }
        val known = centroids().filterKeys { it in shown }
        val faces = clusterFaces()
        val readable = FaceWorker.clusterInput(faces)
        val rejected = HashSet<Pair<Long, Long>>()
        readableDatabase.rawQuery("SELECT a,b FROM not_same", null).use { c -> while (c.moveToNext()) rejected += c.getLong(0) to c.getLong(1) }
        val refused = refused()
        // One person is never in a photo twice.
        val beside = present()
        val unplaced =
            faces.indices.filter { i ->
                val p = faces[i].personId?.let(all::get)
                if (these != null) faces[i].id in these
                // Clearer than most, or a blur, the back of a head or a shoe that no name would help.
                else (readable[i].usable || worthAsking) && faces[i].px >= CLEAR_FACE_PX && (p == null || (p.id !in shown && !p.hidden && p.kind == null))
            }.map { faces[it] }
        val least = if (these != null) Everywhere.GUESS else Everywhere.ASK
        // Who a face looks like in any other photo, when one person is clearly ahead.
        val seen =
            if (!worthAsking && these == null) emptyMap()
            else
                Everywhere(faces.filter { it.personId in shown }).all(unplaced) { f, like ->
                    val likes = like(beside[f.photoId].orEmpty() + shown.filter { (f.id to it) in refused })
                    likes.firstOrNull()?.takeIf { it.sure && it.alike >= least && Everywhere.lead(likes) >= Everywhere.GUESS_LEAD }?.let { f.id to it }
                }.filterNotNull().toMap()
        val usable = faces.indices.filter { readable[it].usable }.mapTo(HashSet()) { faces[it].id }
        val around = SameDay(faces.filter { it.personId in shown }, taken())
        val settled = all.values.filter { it.named || it.isMe }.mapTo(HashSet()) { it.id }
        // Of two that look alike, the named one stays, else the one with more faces.
        val rank = compareBy<Person>({ it.id in settled }, { it.faces }, { -it.id })
        val stacks =
            if (these != null) emptyList() else faces.filter { it.personId != null && it.personId in shown && it.personId !in settled }.groupBy { it.personId!! }.mapNotNull { (id, list) ->
                val look = known[id] ?: return@mapNotNull null
                val mine = all.getValue(id)
                val others = list.flatMapTo(HashSet()) { beside[it.photoId].orEmpty() }
                val likely =
                    known.filter { (p, c) -> c.size == look.size && p !in others && (minOf(p, id) to maxOf(p, id)) !in rejected && rank.compare(all.getValue(p), mine) > 0 }
                        .map { (p, c) -> p to FaceClustering.dot(look, c) }
                        .filter { it.second >= MERGE_HINT - 0.1f }
                        .sortedByDescending { it.second }
                        .take(8)
                if (likely.isEmpty()) null
                else Nameless(list.sortedWith(compareBy<Face> { it.yaw >= 0.35f }.thenByDescending { it.px * it.score }).map { it.copy(embedding = null) }, likely, id)
            }
        val single = unplaced
            .groupBy { it.personId ?: -it.id }
            .map { (key, list) ->
                val sum = FloatArray(list.first().embedding!!.size)
                list.forEach { f -> for (i in sum.indices) sum[i] += f.embedding!![i] }
                val look = FaceClustering.unit(sum)
                val others = list.flatMapTo(HashSet()) { beside[it.photoId].orEmpty() }
                fun possible(p: Long) = p !in others && (minOf(p, key) to maxOf(p, key)) !in rejected && list.none { (it.id to p) in refused }
                val impossible = shown.filterNotTo(HashSet(), ::possible)
                val day = list.mapNotNull { around.of(it, impossible) }.filter { it.lead >= SameDay.GUESS_LEAD }.maxByOrNull { it.alike }
                val ever = list.mapNotNull { seen[it.id] }.maxByOrNull { it.alike }
                val likely =
                    known.filter { (p, c) -> c.size == look.size && possible(p) }
                        .map { (p, c) -> p to maxOf(FaceClustering.dot(look, c), day?.takeIf { it.person == p }?.alike ?: -1f, ever?.takeIf { it.person == p }?.alike ?: -1f) }
                        .sortedByDescending { it.second }
                        .take(8)
                Nameless(list.sortedByDescending { it.px * it.score }.map { it.copy(embedding = null) }, likely)
            }
        val open = (stacks + single).sortedByDescending { it.likely.firstOrNull()?.second ?: -1f }
        if (!worthAsking && these == null) return open
        val looks = faces.associate { it.id to it.embedding!! }
        // Joined first: of two alike, one may fall just short of looking like anybody.
        val no = NotFace.get(context)
        // What is hardly a face is left out before faces are joined, or it would hide among them.
        val asking = if (these != null) open else open.filterNot { n -> n.stack == null && n.faces.all { no.doubtful(it.copy(embedding = looks[it.id]), n.likely.firstOrNull()?.second ?: -1f) } }
        val joined = together(asking, looks)
        if (these != null) return joined
        return joined.filter { n ->
            n.stack != null || n.faces.any { it.id in seen } || n.faces.any { it.id in usable } && n.faces.any { it.score >= ASK_SCORE } && (n.likely.firstOrNull()?.second ?: -1f) >= app.selects.mobile.Asking.ASK
        }
    }

    /**
     * Faces taken for the same person that also look like each other become one question, the one that
     * settles the most photos first. Looking like the same person and like each other is far surer than
     * either, but faces from behind still mix now and then: the owner is shown every one of them.
     */
    private fun sameGuess(list: List<Nameless>, looks: Map<Long, FloatArray>): List<Nameless> {
        fun guess(n: Nameless) = n.likely.firstOrNull()?.takeIf { it.second >= Everywhere.GUESS }?.first
        val out = list.filterTo(ArrayList()) { it.stack != null || guess(it) == null }
        list.filter { it.stack == null && guess(it) != null }.groupBy(::guess).values.forEach { same ->
            val look = same.map { looks.getValue(it.faces.first().id) }
            val near = same.indices.map { i -> same.indices.filter { j -> i == j || look[i].size == look[j].size && FaceClustering.dot(look[i], look[j]) >= ALIKE }.sortedByDescending { j -> if (i == j) 2f else FaceClustering.dot(look[i], look[j]) } }
            val left = same.indices.toHashSet()
            while (left.isNotEmpty()) {
                val lead = left.maxWith(compareBy<Int> { i -> near[i].count { it in left } }.thenByDescending { it })
                // One person is in a photo once.
                val photos = HashSet<Long>()
                val group = near[lead].filter { j -> j in left && same[j].faces.none { it.photoId in photos }.also { if (it) photos += same[j].faces.map { f -> f.photoId } } }
                left -= group.toSet()
                val likely = same[lead].likely.filter { (p, _) -> group.all { j -> same[j].likely.any { it.first == p } } }
                // The clearest face stands for them all.
                out += Nameless(group.flatMap { same[it].faces }.sortedWith(compareBy<Face> { it.yaw >= 0.35f }.thenByDescending { it.px * it.score }), likely)
            }
        }
        // Those with a guess first: they do not lose it to one without.
        return out.sortedByDescending { it.likely.firstOrNull()?.second ?: -1f }
    }

    /** Faces so alike that one answer is true of them all become one question. */
    private fun together(list: List<Nameless>, looks: Map<Long, FloatArray>): List<Nameless> {
        val out = ArrayList<Nameless>()
        for (n in sameGuess(list, looks)) {
            val look = looks[n.faces.first().id]
            val at =
                if (n.stack != null || look == null) -1
                else out.indexOfFirst { o ->
                    // Not when the guess for one is out of the question for the other.
                    o.stack == null && o.likely.firstOrNull()?.first.let { p -> p == null || n.likely.any { it.first == p } } && o.faces.none { a -> n.faces.any { it.photoId == a.photoId } } &&
                        o.faces.all { a -> looks.getValue(a.id).let { it.size == look.size && FaceClustering.dot(it, look) >= FaceClustering.TIGHT } }
                }
            if (at < 0) out += n else out[at] = Nameless(out[at].faces + n.faces, out[at].likely.filter { (p, _) -> n.likely.any { it.first == p } })
        }
        return out
    }

    /**
     * Faces nobody got in the grouping that are clearly someone from the photos of that day
     * ([SameDay]) or from any other photo ([Everywhere]): face to person. What the owner said stays as it is, except for strangers: those
     * are often marked a page at a time, with somebody they know among them.
     */
    internal fun sameDay(): Map<Long, Long> {
        val times = taken()
        if (times.isEmpty()) return emptyMap()
        val all = people(all = true).associateBy { it.id }
        val shown = people().mapTo(HashSet()) { it.id }
        val faces = clusterFaces()
        val readable = FaceWorker.clusterInput(faces)
        val refused = refused()
        val strangers = strangers()
        val around = SameDay(faces.filter { it.personId in shown }, times)
        val here = present()
        val open =
            faces.indices.mapNotNull { i ->
                val f = faces[i]
                val p = f.personId?.let(all::get)
                val stranger = p != null && p.id == strangers
                if ((f.id to NOBODY) in refused || (!stranger && (f.locked || (p != null && (p.id in shown || p.hidden || p.kind != null))))) return@mapNotNull null
                val not = here[f.photoId].orEmpty() + shown.filter { (f.id to it) in refused }
                Triple(f, not, if (readable[i].usable) around.of(f, not)?.takeIf { it.alike >= SameDay.SURE && it.lead >= SameDay.SURE_LEAD } else null)
            }
        // Not clear from that day: another photo of theirs may show them just like this.
        val every = Everywhere(faces.filter { it.personId in shown })
        val ruled = open.associate { it.first.id to it.second }
        val found =
            open.mapNotNull { (f, _, day) -> day?.let { f to it } } +
                every.all(open.filter { it.third == null }.map { it.first }) { f, like ->
                    val likes = like(ruled.getValue(f.id))
                    val lead = Everywhere.lead(likes)
                    likes.firstOrNull()?.takeIf { it.sure && it.alike >= Everywhere.SURE && lead >= Everywhere.SURE_LEAD }?.let { f to SameDay.Guess(it.person, it.alike, lead) }
                }.filterNotNull()
        val out = HashMap<Long, Long>()
        val no = NotFace.get(context)
        // One person is in a photo once: the face most like them.
        for ((f, guess) in found.sortedByDescending { it.second.alike }) if (!no.doubtful(f, guess.alike) && here.getOrPut(f.photoId) { HashSet() }.add(guess.person)) out[f.id] = guess.person
        return out
    }

    internal fun applySameDay() {
        val found = sameDay()
        if (found.isEmpty()) return
        val strangers = strangers()
        // Their place among the strangers was the owner's word, so it is locked.
        if (strangers != null) tx { found.keys.forEach { execSQL("UPDATE faces SET locked=0 WHERE id=? AND person_id=? AND NOT EXISTS(SELECT 1 FROM not_them WHERE face_id=faces.id AND person_id=$NOBODY)", arrayOf<Any>(it, strangers)) } }
        apply(ClusterResult(found, emptyList(), emptyList()))
    }

    /** The owner says these faces are [personId]. Clustering leaves them there, and learns from them. */
    fun place(faceIds: Collection<Long>, personId: Long) {
        if (faceIds.isNotEmpty()) tx { placeIn(this, faceIds, personId) }
    }

    /** What [join] changed, to put it back. */
    class Joined internal constructor(internal val people: List<ContentValues>, internal val faces: List<Triple<Long, Long, Int>>, internal val said: List<Pair<Long, Long>>)

    /** The owner says these [stacks] are all [into], see [merge]. */
    fun join(stacks: Collection<Long>, into: Long): Joined = tx {
        val ids = (stacks + into).distinct()
        val list = ids.joinToString(",")
        val rows = ArrayList<ContentValues>()
        rawQuery("SELECT * FROM people WHERE id IN ($list)", null).use { c -> while (c.moveToNext()) rows += row(c) }
        check(rows.size == ids.size) { "Some of them are gone" }
        val before = ArrayList<Triple<Long, Long, Int>>()
        rawQuery("SELECT id,person_id,locked FROM faces WHERE person_id IN ($list)", null).use { c ->
            while (c.moveToNext()) before += Triple(c.getLong(0), c.getLong(1), c.getInt(2))
        }
        val said = ArrayList<Pair<Long, Long>>()
        rawQuery("SELECT id,person_id FROM said WHERE person_id IN ($list)", null).use { c -> while (c.moveToNext()) said += c.getLong(0) to c.getLong(1) }
        (ids - into).forEach { mergeIn(this, into, it, byOwner = true) }
        Joined(rows, before, said)
    }

    private fun row(c: Cursor) = ContentValues().apply {
        for (i in 0 until c.columnCount) {
            val name = c.getColumnName(i)
            when (c.getType(i)) {
                Cursor.FIELD_TYPE_NULL -> putNull(name)
                Cursor.FIELD_TYPE_INTEGER -> put(name, c.getLong(i))
                Cursor.FIELD_TYPE_FLOAT -> put(name, c.getDouble(i))
                Cursor.FIELD_TYPE_BLOB -> put(name, c.getBlob(i))
                else -> put(name, c.getString(i))
            }
        }
    }

    /** Takes a [join] back: everyone is who they were. */
    fun unjoin(joined: Joined) = tx {
        joined.people.forEach { insertWithOnConflict("people", null, it, SQLiteDatabase.CONFLICT_REPLACE) }
        joined.faces.forEach { (id, person, locked) -> execSQL("UPDATE faces SET person_id=?,locked=? WHERE id=?", arrayOf<Any>(person, locked, id)) }
        joined.said.forEach { (id, person) -> execSQL("UPDATE said SET person_id=? WHERE id=?", arrayOf<Any>(person, id)) }
        refreshCountsIn(this)
    }

    /** The owner says these faces are someone new called [name]. */
    fun placeNew(faceIds: Collection<Long>, name: String): Long = tx {
        val id = insertOrThrow("people", null, ContentValues().apply { put("name", name.trim()) })
        placeIn(this, faceIds, id)
        id
    }

    /**
     * The owner knows none of these. They share one entry, so the hidden list does not fill up with strangers.
     * [sure]: said about these faces by themselves, not about a whole page, so it is never doubted.
     */
    fun placeStrangers(faceIds: Collection<Long>, sure: Boolean = false) {
        if (faceIds.isEmpty()) return
        tx {
            val known = strangers()?.takeIf { person(it)?.kind == Person.STRANGER }
            val id =
                known
                    ?: insertOrThrow("people", null, ContentValues().apply { put("name", "Strangers"); put("kind", Person.STRANGER) }).also {
                        execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES(?,?)", arrayOf<Any?>(STRANGERS, it.toString()))
                    }
            // Taken from somebody: they are not that person, whatever the grouping thinks later.
            faceIds.forEach { execSQL("INSERT OR IGNORE INTO not_them(face_id,person_id) SELECT id,person_id FROM faces WHERE id=? AND person_id IS NOT NULL AND person_id<>?", arrayOf<Any>(it, id)) }
            placeIn(this, faceIds, id, learn = false)
            if (sure) faceIds.forEach { execSQL("INSERT OR IGNORE INTO not_them(face_id,person_id) VALUES(?,$NOBODY)", arrayOf<Any>(it)) }
        }
    }

    /** The entry all the strangers share (see [placeStrangers]). */
    internal fun strangers(): Long? = meta(STRANGERS)?.toLongOrNull()?.takeIf { person(it) != null }

    /** Strangers may be somebody after all: their faces are nobody's again, to be asked about. */
    private fun freeStrangers(entry: Long) = tx {
        execSQL("UPDATE faces SET person_id=NULL,locked=0 WHERE person_id=?", arrayOf<Any>(entry))
        execSQL("DELETE FROM people WHERE id=?", arrayOf<Any>(entry))
        execSQL("DELETE FROM meta WHERE key=?", arrayOf<Any>(STRANGERS))
        refreshCountsIn(this)
    }

    /** The owner says these faces are not [personId] ([not] false: takes that back). */
    fun refuse(faceIds: Collection<Long>, personId: Long, not: Boolean = true) = tx {
        faceIds.forEach {
            execSQL(if (not) "INSERT OR IGNORE INTO not_them(face_id,person_id) VALUES(?,?)" else "DELETE FROM not_them WHERE face_id=? AND person_id=?", arrayOf<Any>(it, personId))
        }
    }

    /** (face, person) pairs the owner said no to, or that cannot be: they added that person to the photo without a face. */
    internal fun refused(): Set<Pair<Long, Long>> =
        readableDatabase.rawQuery("SELECT face_id,person_id FROM not_them UNION SELECT f.id,a.person_id FROM faces a JOIN faces f ON f.photo_id=a.photo_id AND f.px>0 WHERE a.px=0", null).use { c ->
            val set = HashSet<Pair<Long, Long>>()
            while (c.moveToNext()) set += c.getLong(0) to c.getLong(1)
            set
        }

    /** Takes an answer back: nobody's faces again, until the next grouping. [added]: the person that answer made, gone with it. */
    fun unplace(faceIds: Collection<Long>, added: Long? = null) = tx {
        faceIds.chunked(900).forEach {
            execSQL("UPDATE faces SET person_id=NULL,locked=0 WHERE id IN (${it.joinToString(",")})")
            execSQL("DELETE FROM not_them WHERE person_id=$NOBODY AND face_id IN (${it.joinToString(",")})")
        }
        if (added != null) execSQL("DELETE FROM people WHERE id=? AND is_me=0 AND id NOT IN (SELECT person_id FROM faces WHERE person_id IS NOT NULL)", arrayOf<Any>(added))
        refreshCountsIn(this)
    }

    private fun placeIn(db: SQLiteDatabase, faceIds: Collection<Long>, personId: Long, learn: Boolean = true) {
        // Joined to someone else since the question was asked.
        val before = checkNotNull(person(personId)) { "No person $personId" }
        if (learn) {
            // They look like the new faces too, at once; the next grouping works it out in full.
            val sum = centroids()[personId]?.let { c -> FloatArray(c.size) { c[it] * before.faces } }
            val mixed =
                faceIds.mapNotNull { face(it)?.embedding }.fold(sum) { acc, e -> if (acc == null || acc.size != e.size) e.copyOf() else acc.also { for (i in e.indices) it[i] += e[i] } }
            if (mixed != null) db.execSQL("UPDATE people SET centroid=? WHERE id=?", arrayOf<Any>(Float16.pack(FaceClustering.unit(mixed)), personId))
        }
        faceIds.chunked(900).forEach {
            val list = it.joinToString(",")
            db.execSQL("UPDATE faces SET person_id=$personId,locked=1 WHERE id IN ($list)")
            // Now there is a face to point at.
            db.execSQL("DELETE FROM faces WHERE px=0 AND person_id=$personId AND photo_id IN (SELECT photo_id FROM faces WHERE id IN ($list))")
            db.execSQL("DELETE FROM not_them WHERE person_id IN ($personId,$NOBODY) AND face_id IN ($list)")
        }
        db.execSQL("DELETE FROM people WHERE name IS NULL AND is_me=0 AND id NOT IN (SELECT DISTINCT person_id FROM faces WHERE person_id IS NOT NULL)")
        refreshCountsIn(db)
    }

    /** Marks the owner (null clears it). Only one person is the owner. */
    fun setMe(personId: Long?) = tx {
        execSQL("UPDATE people SET is_me=0")
        if (personId != null) execSQL("UPDATE people SET is_me=1,hidden=0 WHERE id=?", arrayOf(personId))
        execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('me_confirmed',?)", arrayOf<Any?>(if (personId != null) "1" else "0"))
    }

    /** Marks what a person is ([Person.ART], [Person.STRANGER]), or null for a real person again. */
    fun setKind(personId: Long, kind: String?) {
        if (kind == null && personId == strangers()) return freeStrangers(personId)
        writableDatabase.execSQL("UPDATE people SET kind=? WHERE id=?", arrayOf<Any?>(kind, personId))
    }

    /** Back among People: not hidden, not marked. */
    fun showAgain(personId: Long) {
        if (personId == strangers()) return freeStrangers(personId)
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
        db.execSQL("UPDATE OR REPLACE not_them SET person_id=? WHERE person_id=?", arrayOf<Any>(keep, drop))
        db.execSQL("DELETE FROM not_them WHERE person_id=? AND face_id IN (SELECT id FROM faces WHERE person_id=?)", arrayOf<Any>(keep, keep))
        db.execSQL("UPDATE said SET person_id=? WHERE person_id=?", arrayOf<Any>(keep, drop))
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
                AND SUM(CASE WHEN f.person_id IS NULL AND f.px >= $CLEAR_FACE_PX THEN 1 ELSE 0 END) = 0""",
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

    /** Takes a [notSame] back. */
    fun maybeSame(a: Long, b: Long) {
        writableDatabase.execSQL("DELETE FROM not_same WHERE a=? AND b=?", arrayOf<Any>(minOf(a, b), maxOf(a, b)))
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
            (SELECT id FROM faces WHERE person_id=people.id ORDER BY (px>0) DESC,(yaw<0.35) DESC,px*det_score DESC LIMIT 1))"""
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

        /** Stands for everybody the owner knows, in what they said a face is not. */
        private const val NOBODY = 0L

        /** The detector is less sure than this of nearly everything that is not a face. */
        const val ASK_SCORE = 0.70f

        /** A face less alike than this to someone's average face is not them. See [without]. */
        const val NOT_THEM = 0.15f

        private const val STRANGERS = "strangers"

        /** Two faces this alike are the same picture of one person: a copy, or the next frame. */
        const val SAME_PICTURE = 0.90f

        /** Two faces taken for the same person and this alike are asked about once. */
        private const val ALIKE = 0.45f

        /** A face at least this big (px in a 1024 preview) is someone in the photo, not a passer-by. */
        const val CLEAR_FACE_PX = 40

        /** A blurred face up to this big is in the background too, when someone in the photo is at least twice its size. */
        const val BACKGROUND_PX = 80

        /** Bump when detection or the embedding model changes; photos are then read again. */
        const val VERSION = 1
    }
}
