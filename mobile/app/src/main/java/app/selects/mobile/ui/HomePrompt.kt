package app.selects.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.selects.mobile.AppSettings
import app.selects.mobile.ui.design.ListRow
import app.selects.mobile.ui.design.RowIcon
import app.selects.mobile.ui.design.SelectsIconButton

/**
 * One quiet row on Trips while no home is known (none set, none with 100+ days of photos): trips
 * are better measured from home. Opens Home towns; closing it hides it for good.
 */
@Composable
fun HomePrompt(openHomeTowns: () -> Unit) {
    val context = LocalContext.current
    var dismissed by remember { mutableStateOf(AppSettings.homePromptDismissed(context)) }
    if (dismissed) return
    Box(Modifier.padding(start = Space.Gutter, end = Space.Gutter, top = Space.m).clip(Corners.Card).background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        ListRow(
            "Set your home town for better trips",
            leading = { RowIcon(Icons.Outlined.Home) },
            trailing = {
                SelectsIconButton(
                    Icons.Outlined.Close,
                    "Not now",
                    {
                        dismissed = true
                        AppSettings.setHomePromptDismissed(context)
                    },
                    size = 40.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            chevron = false,
            onClick = openHomeTowns,
        )
    }
}
