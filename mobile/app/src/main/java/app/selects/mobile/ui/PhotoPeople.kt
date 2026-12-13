package app.selects.mobile.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.selects.mobile.PersonCard
import app.selects.mobile.Photo
import app.selects.mobile.faces.Face
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.SelectsButton
import kotlinx.coroutines.launch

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

/** Everyone found in a photo: a tap says who someone is, and people whose face was missed can be added. */
@Composable
internal fun PhotoPeopleSheet(photo: Photo, who: PhotoWho, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var here by remember(photo.id) { mutableStateOf<List<InPhoto>?>(null) }
    var asking by remember(photo.id) { mutableStateOf<Face?>(null) }
    var adding by remember(photo.id) { mutableStateOf(false) }
    var said by remember { mutableStateOf(false) }
    LaunchedEffect(photo.id) { here = who.load(photo) }
    fun say(what: suspend () -> Unit) {
        asking = null
        adding = false
        said = true
        scope.launch {
            what()
            here = who.load(photo)
        }
    }
    val list = here
    val present = list.orEmpty().mapNotNullTo(HashSet()) { it.person }
    val face = asking
    when {
        face != null -> {
            val now = list?.firstOrNull { it.face?.id == face.id }?.person
            WhoSheet(
                photo, face,
                // One person is in a photo once.
                who.people.filter { it.person.id !in present },
                who.meId, emptyList(),
                dismiss = { asking = null },
                nobody = { say { who.nobody(face) } },
                someoneNew = { name -> say { who.someoneNew(face, name) } },
                now = who.people.firstOrNull { it.person.id == now }?.let { if (it.person.id == who.meId) "You" else it.person.name },
            ) { id -> say { who.them(face, id) } }
        }
        adding ->
            WhoSheet(null, null, who.people.filter { it.person.id !in present }, who.meId, emptyList(), dismiss = { adding = false }, nobody = null, title = "Who is in this photo?") { id ->
                say { who.add(photo, id) }
            }
        else ->
            GlassSheet(
                onDismiss = {
                    if (said) who.finished()
                    dismiss()
                },
                title = "People in this photo",
            ) {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    if (list != null && list.isEmpty())
                        Text(
                            "No faces found.",
                            style = Selects.type.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.s),
                        )
                    list.orEmpty().forEach { p ->
                        if (p.face != null)
                            ListRow(
                                p.name,
                                subtitle = if (p.person == null) "Tap to name" else null,
                                leading = { FaceAvatar(photo, p.face, 48.dp, close = true) },
                                onClick = { asking = p.face },
                            )
                        else
                            ListRow(
                                p.name,
                                subtitle = "Added by you",
                                leading = { who.people.firstOrNull { it.person.id == p.person }.let { FaceAvatar(it?.cover, it?.face, 48.dp) } },
                                trailing = { SelectsButton("Remove", { p.person?.let { id -> say { who.remove(photo, id) } } }, kind = ButtonKind.Tertiary, size = ButtonSize.S) },
                            )
                    }
                    if (list != null) ListRow("Add someone", subtitle = "For a person without a visible face", leading = { RowIcon(Icons.Outlined.PersonAdd) }, onClick = { adding = true })
                }
            }
    }
}
