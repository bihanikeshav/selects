package app.selects.mobile.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import app.selects.mobile.LastCrash
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.PushedPage
import app.selects.mobile.ui.design.SelectsButton
import app.selects.mobile.ui.design.head

const val SPACE_CRASHES = "space:crashes"

/** Each time the app ended on its own, newest first. A row opens its full report; Copy all takes every one. */
@Composable
fun CrashLogScreen(entries: List<LastCrash.Entry>?, contentPadding: PaddingValues, back: () -> Unit) {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    val copy = remember(context) {
        { label: String, text: String ->
            // A long log can be too big for the clipboard.
            val copied = runCatching { context.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText(label, text)) }.isSuccess
            Toast.makeText(context, if (copied) "Copied." else "Not copied. Too long for the clipboard.", Toast.LENGTH_SHORT).show()
        }
    }
    PushedPage("Crash log", contentPadding, back) {
        if (entries == null) return@PushedPage
        if (entries.isEmpty()) {
            head("None", "The app has not crashed or been closed by the phone.")
            return@PushedPage
        }
        head("%,d".format(entries.size), "Times the app crashed or the phone closed it. Closed for memory in the background is normal.")
        item(key = "copy-all") {
            SelectsButton("Copy all", { copy("Crash log", LastCrash.text(entries)) }, Modifier.padding(horizontal = Space.Gutter, vertical = Space.s), kind = ButtonKind.Secondary)
        }
        entries.forEach { e ->
            item(key = "crash:${e.at}:${e.title}") {
                Column {
                    ListRow(e.title, subtitle = listOf(LastCrash.time(e.at), e.detail).filter { it.isNotBlank() }.joinToString(", "), onClick = { open = if (open == e.at) null else e.at })
                    if (open == e.at) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = Space.Gutter, vertical = Space.s)) {
                            Text(e.detail.ifBlank { "No details." }, style = Selects.type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            e.trace?.let { trace ->
                                Text(
                                    trace,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = Space.s).horizontalScroll(rememberScrollState()),
                                )
                            }
                            SelectsButton("Copy", { copy("Crash", LastCrash.text(listOf(e))) }, Modifier.padding(top = Space.s), kind = ButtonKind.Secondary)
                        }
                    }
                }
            }
        }
    }
}
