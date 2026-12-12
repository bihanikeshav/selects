package app.selects.mobile.ui

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import app.selects.mobile.Flipbook
import app.selects.mobile.InstaFormat
import app.selects.mobile.ui.design.EmptyState
import app.selects.mobile.ui.design.GlassScaffold
import app.selects.mobile.ui.design.GlassTopBar
import app.selects.mobile.ui.design.SummaryActionBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PreviewWidth = 405

/** Someone's face held still while their photos flip by: it plays here at once, and can be saved as a video. */
@Composable
fun FlipbookScreen(
    /** Their name, or null for the owner. */
    name: String?,
    contentPadding: PaddingValues,
    back: () -> Unit,
    load: suspend () -> List<Flipbook.Page>,
    /** For previews: pictures already drawn. */
    ready: List<Bitmap>? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pages by remember { mutableStateOf<List<Flipbook.Page>?>(null) }
    val drawn = remember { mutableStateListOf<ImageBitmap>().apply { ready?.forEach { add(it.asImageBitmap()) } } }
    var at by remember { mutableIntStateOf(0) }
    var percent by remember { mutableStateOf<Int?>(null) }
    var saved by remember { mutableStateOf<Uri?>(null) }
    LaunchedEffect(Unit) {
        val all = load()
        pages = all
        if (ready != null || all.size < Flipbook.FEWEST) return@LaunchedEffect
        all.forEach { page ->
            // Half the memory of a full picture: there can be 48 of them.
            withContext(Dispatchers.IO) { Flipbook.render(context, page, PreviewWidth)?.let { full -> full.copy(Bitmap.Config.RGB_565, false).also { full.recycle() } } }?.let { drawn += it.asImageBitmap() }
        }
    }
    // It starts as soon as a few are drawn, and goes round.
    LaunchedEffect(Unit) {
        while (true) {
            val last = at >= drawn.lastIndex
            delay(if (last && drawn.size > 1) Flipbook.LAST_MS else Flipbook.PAGE_MS)
            if (drawn.isNotEmpty()) at = if (last) 0 else at + 1
        }
    }
    val enough = (pages?.size ?: 0) >= Flipbook.FEWEST
    GlassScaffold(
        contentPadding,
        topBar = { GlassTopBar(if (name == null) "Your flipbook" else "Flipbook of $name", topInset = contentPadding.calculateTopPadding(), scrolledUnder = false, showTitle = true, navigation = back) },
        actionBar =
            if (!enough) null
            else {
                {
                    val all = pages.orEmpty()
                    val working = percent
                    SummaryActionBar(
                        if (working != null) "Making it, %d%%".format(working) else if (saved != null) "Saved to your gallery" else "%,d photos".format(all.size),
                        "%.0f seconds".format(Flipbook.lengthMs(all.size) / 1000.0),
                        if (saved != null) "Share" else "Save video",
                        enabled = working == null,
                    ) {
                        val uri = saved
                        if (uri != null) {
                            val send =
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "video/mp4"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    clipData = ClipData.newRawUri(null, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            runCatching { context.startActivity(Intent.createChooser(send, "Share")) }
                        } else {
                            percent = 0
                            scope.launch {
                                saved = Flipbook.make(context, all, if (name == null) "My flipbook" else "$name flipbook") { percent = it }
                                percent = null
                                if (saved == null) Toast.makeText(context, "Could not make the video. Try again.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner).padding(horizontal = Space.Gutter), contentAlignment = Alignment.Center) {
            val picture = drawn.getOrNull(at.coerceIn(0, drawn.lastIndex.coerceAtLeast(0)))
            when {
                pages != null && !enough -> EmptyState(Icons.Outlined.Face, "Not enough photos yet", "It takes %d clear photos of one face.".format(Flipbook.FEWEST))
                picture == null -> CircularProgressIndicator(color = MaterialTheme.colorScheme.onSurfaceVariant)
                else ->
                    Image(
                        picture,
                        contentDescription = "${name ?: "You"}, photo %d of %d".format(at + 1, drawn.size),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.aspectRatio(InstaFormat.REEL.aspect).clip(Corners.Card).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    )
            }
        }
    }
}
