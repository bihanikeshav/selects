package app.selects.mobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.flow.update
import app.selects.mobile.work.Work
import app.selects.mobile.update.Updates

/** Hears how an install went: shows Android's "update this app?" question, and says when it is done. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            // The old app was closed to install the new one: a way back in.
            Intent.ACTION_MY_PACKAGE_REPLACED -> Work.done(context, "Selects is updated", "Version ${Updates.installed(context).second}. Tap to open.", tab = null)
            RESULT ->
                when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION") val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        runCatching { context.startActivity(ask!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { Updates.finished("Android could not open the installer. Try again.") }
                    }
                    PackageInstaller.STATUS_SUCCESS -> Updates.finished(null)
                    PackageInstaller.STATUS_FAILURE_ABORTED -> Updates.finished(null)
                    PackageInstaller.STATUS_FAILURE_STORAGE -> Updates.finished("Not enough free space to update.")
                    PackageInstaller.STATUS_FAILURE_CONFLICT,
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> Updates.finished("This update does not match the installed app.")
                    else -> Updates.finished("Android could not install the update.")
                }
        }
    }

    companion object {
        const val RESULT = "app.selects.mobile.UPDATE_RESULT"
    }
}
