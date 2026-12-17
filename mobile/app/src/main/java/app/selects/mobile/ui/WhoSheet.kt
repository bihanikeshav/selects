package app.selects.mobile.ui

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.selects.mobile.library.PersonCard
import app.selects.mobile.db.Photo
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.GlassSheet
import app.selects.mobile.ui.design.SelectsButton

/** One face, large, and everyone it could be, the likeliest first. */
@Composable
internal fun WhoSheet(
    photo: Photo?,
    face: app.selects.mobile.faces.Face?,
    people: List<PersonCard>,
    meId: Long?,
    likely: List<Long>,
    dismiss: () -> Unit,
    /** Null where somebody has to be chosen. */
    nobody: (() -> Unit)?,
    /** Null where a new person cannot be added. */
    someoneNew: ((String) -> Unit)? = null,
    /** Shows the whole photo. */
    look: (() -> Unit)? = null,
    title: String = "Who is this?",
    /** Who this is taken to be now. */
    now: String? = null,
    them: (Long) -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf(TextFieldValue("")) }
    GlassSheet(onDismiss = dismiss, title = title) {
        if (photo != null && face != null)
            Box(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), contentAlignment = Alignment.Center) {
                // On its side a phone has little height, and the people below need some of it.
                val tallest = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.3f).dp.coerceAtMost(260.dp)
                RingedPhoto(photo, face, tallest = tallest, modifier = if (look == null) Modifier else Modifier.clickable(onClickLabel = "See the photo", onClick = look))
            }
        if (now != null)
            Text(
                "Now: $now",
                style = Selects.type.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.Gutter, vertical = Space.xxs),
            )
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (someoneNew != null && !naming) SelectsButton("Someone new", { naming = true }, kind = ButtonKind.Secondary, size = ButtonSize.S)
            if (nobody != null) SelectsButton("Nobody I know", nobody, kind = ButtonKind.Secondary, size = ButtonSize.S)
        }
        if (look != null)
            Text(
                "Tap the photo to enlarge it.",
                style = Selects.type.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.Gutter, vertical = Space.xs),
            )
        if (naming && someoneNew != null) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                OutlinedTextField(
                    name,
                    { name = it },
                    singleLine = true,
                    placeholder = { Text("Their name") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    modifier = Modifier.weight(1f),
                )
                SelectsButton("Add", { someoneNew(name.text.trim()) }, size = ButtonSize.M, enabled = name.text.isNotBlank())
            }
        }
        val order = likely.withIndex().associate { it.value to it.index }
        val choices = people.sortedBy { order[it.person.id] ?: Int.MAX_VALUE }
        LazyVerticalGrid(
            GridCells.Fixed(4),
            contentPadding = PaddingValues(horizontal = Space.Gutter, vertical = Space.s),
            verticalArrangement = Arrangement.spacedBy(Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            modifier = Modifier.heightIn(max = 420.dp),
        ) {
            items(choices.size, key = { choices[it].person.id }) { i ->
                val p = choices[i]
                Column(Modifier.clip(Corners.Thumb).clickable(role = Role.Button) { them(p.person.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                    FaceAvatar(p.cover, p.face, 56.dp)
                    Text(
                        if (p.person.id == meId) "You" else p.person.name,
                        style = Selects.type.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = Space.xxs),
                    )
                }
            }
        }
    }
}
