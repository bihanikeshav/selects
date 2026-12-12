package app.selects.mobile.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import app.selects.mobile.R
import app.selects.mobile.ui.design.ButtonSize
import app.selects.mobile.ui.design.SelectsButton

/** Where first run stands: asking, or sending the owner to Settings because Android won't ask. */
enum class OnboardingStep {
    /** "Allow photo access": the system dialog can still appear. */
    Ask,
    /** Denied for good (or the dialog is suppressed): only Settings can turn access on. */
    Settings;

    companion object {
        /**
         * After a permission request returns. [granted] = any photo access (full or "Select
         * photos"). Without it, Android shows its dialog again only while
         * shouldShowRequestPermissionRationale is true; when it is false the request returned at
         * once with no dialog, so retrying would leave the owner stuck: send them to Settings.
         */
        fun after(granted: Boolean, rationale: Boolean): OnboardingStep? =
            when {
                granted -> null
                rationale -> Ask
                else -> Settings
            }
    }
}

/** First run. One promise, one button, on the gutter like every other screen. */
@Composable
fun Onboarding(step: OnboardingStep, allow: () -> Unit, openSettings: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = Space.Gutter)) {
        Spacer(Modifier.weight(1f))
        Image(painterResource(R.drawable.selects_mark), contentDescription = null, modifier = Modifier.size(Space.xxl))
        Text("Your trips,\nsorted.", style = Selects.type.displayLarge, color = scheme.onSurface, modifier = Modifier.padding(top = Space.l))
        Text(
            "Selects turns your camera roll into albums by trip and month, and finds photos you can clear. Your photos never leave your phone.",
            style = Selects.type.bodyLarge,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.s),
        )
        Spacer(Modifier.weight(1.4f))
        val settings = step == OnboardingStep.Settings
        SelectsButton(if (settings) "Open Settings" else "Allow photo access", if (settings) openSettings else allow, Modifier.fillMaxWidth(), size = ButtonSize.L)
        Text(
            if (settings) "Permissions → Photos and videos → Allow all" else "Choose \"Allow all\" so albums include every photo.",
            style = Selects.type.bodyMedium,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(top = Space.s, bottom = Space.m),
        )
    }
}
