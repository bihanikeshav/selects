package app.selects.mobile.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.selects.mobile.library.PersonCard
import app.selects.mobile.db.Photo
import app.selects.mobile.faces.Face
import app.selects.mobile.ui.design.Badge
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.GlassActionBar
import app.selects.mobile.ui.design.SelectsButton
import kotlin.math.roundToInt

/** Someone in a photo: [face] is null when the owner added them without one. [person] is null for a face without a name. */
data class InPhoto(val face: Face?, val person: Long?, val name: String)

/** Who is in a photo, and what the owner can say about it. */
class PhotoWho(
    val people: List<PersonCard>,
    val meId: Long?,
    val load: suspend (Photo) -> List<InPhoto>,
    val them: suspend (Face, Long) -> Unit,
    val someoneNew: suspend (Face, String) -> Unit,
    val nobody: suspend (Face) -> Unit,
    /** They are in the photo, but no face of theirs was found. */
    val add: suspend (Photo, Long) -> Unit,
    val remove: suspend (Photo, Long) -> Unit,
    /** The page is closed, after something was answered. */
    val finished: () -> Unit,
)

/** The photo with one face clear and ringed and the rest darker, so there is no doubt whose face is meant. */
@Composable
internal fun RingedPhoto(photo: Photo, face: Face, modifier: Modifier = Modifier, tallest: Dp = 260.dp) {
    val aspect = photo.aspect.takeIf { it > 0 }?.toFloat() ?: 1f
    Box(modifier.heightIn(max = tallest).aspectRatio(aspect, matchHeightConstraintsFirst = aspect < 1.3f).clip(Corners.Thumb)) {
        Thumb(photo, Modifier.matchParentSize(), size = 512, sharp = true, contentScale = ContentScale.FillBounds)
        val ring = Color.White
        val dark = Color.Black.copy(alpha = 0.5f)
        Canvas(Modifier.matchParentSize()) {
            val room = 3.dp.toPx()
            val box = Rect(Offset(face.x * size.width, face.y * size.height), Size(face.w * size.width, face.h * size.height)).inflate(room)
            val round = CornerRadius(minOf(box.width, box.height) / 2)
            clipPath(Path().apply { addRoundRect(RoundRect(box, round)) }, ClipOp.Difference) { drawRect(dark) }
            drawRoundRect(ring, box.topLeft, box.size, round, style = Stroke(2.dp.toPx()))
        }
    }
}

/** Where a face is on the screen: the photo fits [area], then is zoomed by [scale] about the middle and moved by [offset]. */
internal fun faceOnScreen(face: Face, aspect: Float, area: Size, scale: Float, offset: Offset): Rect {
    val w = minOf(area.width, area.height * aspect)
    val h = w / aspect
    val left = (area.width - w) / 2
    val top = (area.height - h) / 2
    fun x(v: Float) = area.width / 2 + (left + v * w - area.width / 2) * scale + offset.x
    fun y(v: Float) = area.height / 2 + (top + v * h - area.height / 2) * scale + offset.y
    return Rect(x(face.x), y(face.y), x(face.x + face.w), y(face.y + face.h))
}

/**
 * Where each name goes: under its face, else above it, never over another name. One that fits
 * nowhere is left out (null), unless it is [sure] to be wanted. The first ones choose first.
 */
internal fun placeNames(faces: List<Rect>, names: List<Size>, sure: List<Boolean>, area: Size, gap: Float): List<Offset?> {
    val out = arrayOfNulls<Offset>(faces.size)
    val taken = ArrayList<Rect>()
    for (i in faces.indices.sortedByDescending { sure[it] }) {
        val f = faces[i]
        val n = names[i]
        // Zoomed out of sight.
        if (f.right < 0 || f.left > area.width || f.bottom < 0 || f.top > area.height) continue
        val x = (f.center.x - n.width / 2).coerceIn(0f, (area.width - n.width).coerceAtLeast(0f))
        val spots = listOf(f.bottom + gap, f.top - gap - n.height).map { Rect(Offset(x, it), n) }.filter { it.top >= 0 && it.bottom <= area.height }
        val free = (spots + if (sure[i]) beside(f, n, area, gap) else emptyList()).filter { s -> taken.none { it.overlaps(s) } }
        val spot = free.firstOrNull { s -> faces.indices.none { it != i && faces[it].overlaps(s) } } ?: free.firstOrNull() ?: continue
        taken += spot
        out[i] = spot.topLeft
    }
    return out.toList()
}

/** Further places for a name that has to be shown: on the face, then lower and higher, a line at a time. */
private fun beside(face: Rect, name: Size, area: Size, gap: Float): List<Rect> {
    val x = (face.center.x - name.width / 2).coerceIn(0f, (area.width - name.width).coerceAtLeast(0f))
    val line = name.height + gap
    return (listOf(face.bottom - name.height) + (1..4).flatMap { listOf(face.bottom + gap + it * line, face.top - line - it * line) }).map { Rect(Offset(x, it), name) }.filter { it.top >= 0 && it.bottom <= area.height }
}

/** A ring around each face with the name by it, over the photo. Names keep their size when the photo is zoomed. */
@Composable
internal fun FaceNames(photo: Photo, here: List<InPhoto>, known: Set<Long>, scale: Float, offset: Offset, tap: (Face) -> Unit) {
    val aspect = photo.aspect.takeIf { it > 0 }?.toFloat() ?: return
    val faces = here.filter { it.face != null }
    Layout(
        content = {
            faces.forEach { p ->
                val label = if (p.person == null) "Add name" else p.name
                Box(
                    Modifier.clip(FaceRing)
                        .clickable(onClickLabel = "Say who this is", role = Role.Button) { tap(p.face!!) }
                        .semantics { contentDescription = if (p.person == null) "Face without a name" else p.name }
                        .border(2.dp, Color.White.copy(alpha = if (p.person == null) 0.7f else 1f), FaceRing)
                        .border(3.dp, Color.Black.copy(alpha = 0.35f), FaceRing)
                )
                Badge(label, Modifier.clip(Corners.Pill).clickable(role = Role.Button) { tap(p.face!!) })
            }
        },
        modifier = Modifier.fillMaxSize().clipToBounds(),
    ) { parts, limits ->
        val area = Size(limits.maxWidth.toFloat(), limits.maxHeight.toFloat())
        val room = 4.dp.toPx()
        val boxes = faces.map { faceOnScreen(it.face!!, aspect, area, scale, offset).inflate(room) }
        val rings = boxes.mapIndexed { i, b -> parts[i * 2].measure(Constraints.fixed(b.width.roundToInt(), b.height.roundToInt())) }
        val names = boxes.indices.map { parts[it * 2 + 1].measure(Constraints(maxWidth = limits.maxWidth)) }
        val spots = placeNames(boxes, names.map { Size(it.width.toFloat(), it.height.toFloat()) }, faces.map { it.person in known }, area, room)
        layout(limits.maxWidth, limits.maxHeight) {
            rings.forEachIndexed { i, r -> r.place(boxes[i].left.roundToInt(), boxes[i].top.roundToInt()) }
            names.forEachIndexed { i, n -> spots[i]?.let { n.place(it.x.roundToInt(), it.y.roundToInt()) } }
        }
    }
}

private val FaceRing = RoundedCornerShape(percent = 35)

/** In place of the viewer's buttons while names are shown: people without a visible face, and a way out. */
@Composable
internal fun NamesBar(here: List<InPhoto>?, remove: (Long) -> Unit, add: () -> Unit, done: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val added = here.orEmpty().filter { it.face == null && it.person != null }
    GlassActionBar(
        top = {
            Text(
                when {
                    here == null -> "Loading"
                    here.none { it.face != null } -> "No faces found."
                    else -> "Tap a face to name it."
                },
                style = Selects.type.bodyMedium,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.s, vertical = Space.xs),
            )
            if (added.isNotEmpty())
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = Space.s, end = Space.s, bottom = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                    added.forEach { p -> SelectsButton("Remove ${p.name}", { remove(p.person!!) }, kind = ButtonKind.Secondary, size = ButtonSize.S, icon = Icons.Outlined.Close) }
                }
        },
    ) {
        SelectsButton("Add someone", add, Modifier.weight(1f), kind = ButtonKind.Secondary, size = ButtonSize.L, enabled = here != null)
        SelectsButton("Done", done, Modifier.weight(1f), size = ButtonSize.L)
    }
}

/** Says who [face] is, or (null) who else is in the photo. */
@Composable
internal fun PhotoWhoSheet(photo: Photo, face: Face?, here: List<InPhoto>, who: PhotoWho, dismiss: () -> Unit, say: (suspend () -> Unit) -> Unit) {
    val present = here.mapNotNullTo(HashSet()) { it.person }
    // One person is in a photo once.
    val others = who.people.filter { it.person.id !in present }
    if (face == null) {
        WhoSheet(null, null, others, who.meId, emptyList(), dismiss = dismiss, nobody = null, title = "Who is in this photo?") { id -> say { who.add(photo, id) } }
        return
    }
    val now = here.firstOrNull { it.face?.id == face.id }?.person
    WhoSheet(
        photo, face, others, who.meId, emptyList(),
        dismiss = dismiss,
        nobody = { say { who.nobody(face) } },
        someoneNew = { name -> say { who.someoneNew(face, name) } },
        now = who.people.firstOrNull { it.person.id == now }?.let { if (it.person.id == who.meId) "You" else it.person.name },
    ) { id -> say { who.them(face, id) } }
}
