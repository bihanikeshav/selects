package app.selects.mobile.ui

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.selects.mobile.update.UpdateState
import app.selects.mobile.update.Updates
import app.selects.mobile.ui.design.ButtonKind
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.InsetGroup
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.SelectsButton

/** Starts the update, asking Android first when it does not yet let Selects install one. */
@Composable
private fun updater(): () -> Unit {
    val context = LocalContext.current
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (!Updates.needsPermission(context)) Updates.install(context) }
    return { if (Updates.needsPermission(context)) allow.launch(Updates.permissionIntent(context)) else Updates.install(context) }
}

private fun working(state: UpdateState): String? =
    when {
        state.installing -> "Waiting for Android to install it"
        state.progress != null -> "Downloading, %d%%".format((state.progress * 100).toInt())
        else -> state.error
    }

@Composable
private fun Bar(state: UpdateState) {
    // Its slot is there from the start, so the panel keeps its height.
    Box(Modifier.fillMaxWidth().padding(start = Space.Gutter, end = Space.Gutter, bottom = Space.s).height(2.dp)) {
        state.progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().height(2.dp), drawStopIndicator = {}) }
    }
}

/** On Trips, only while there is an update: what it brings and one button. */
@Composable
fun UpdateNotice(state: UpdateState, update: () -> Unit = updater()) {
    val release = state.release ?: return
    val context = LocalContext.current
    InsetGroup(Modifier.padding(top = Space.m)) {
        ListRow(
            "Selects ${release.name} is ready",
            subtitle = working(state) ?: release.notes.ifBlank { Formatter.formatShortFileSize(context, release.bytes) },
            leading = { Box(Modifier.size(10.dp).clip(Corners.Pill).background(Selects.colors.spot)) },
            trailing = { SelectsButton("Update", update, size = ButtonSize.S, enabled = state.progress == null && !state.installing) },
        )
        Bar(state)
    }
}

/** In Settings: this version, and a check on request. */
@Composable
fun UpdateSettings(state: UpdateState, update: () -> Unit = updater()) {
    val context = LocalContext.current
    val release = state.release
    InsetGroup {
        ListRow(
            if (release == null) "Selects ${Updates.installed(context).second}" else "Selects ${release.name} is ready",
            subtitle =
                working(state)
                    ?: when {
                        state.checking -> "Checking"
                        release != null -> "You have ${Updates.installed(context).second} · ${Formatter.formatShortFileSize(context, release.bytes)}"
                        state.upToDate -> "You have the newest version"
                        else -> "Updates come from GitHub"
                    },
            trailing = {
                if (release != null) SelectsButton("Update", update, size = ButtonSize.S, enabled = state.progress == null && !state.installing)
                else SelectsButton("Check", { Updates.check(context) }, kind = ButtonKind.Secondary, size = ButtonSize.S, enabled = !state.checking)
            },
        )
        if (release != null) Bar(state)
        // The credit that NOTICE.md asks every version to keep.
        ListRow(
            "Selects by bihanikeshav",
            subtitle = "Open source, AGPL v3",
            link = true,
            onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updates.SOURCE))) } },
        )
    }
}
