package app.selects.mobile

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject
import app.selects.mobile.work.Work

/** A published build, as latest.json describes it. */
data class Release(val code: Long, val name: String, val url: String, val bytes: Long, val sha256: String, val notes: String)

data class UpdateState(
    /** A build newer than this one, or null. */
    val release: Release? = null,
    val checking: Boolean = false,
    /** 0..1 while downloading. */
    val progress: Float? = null,
    /** Handed to Android, which asks before installing. */
    val installing: Boolean = false,
    val error: String? = null,
    /** The last check found nothing newer. */
    val upToDate: Boolean = false,
)

/**
 * Updates Selects from its own GitHub releases (scripts/publish_android.sh). The app asks for one
 * small public file, at most twice a day, and sends nothing about the phone or its photos. A build
 * is installed only after its SHA-256 matches; Android also refuses one signed with another key.
 */
object Updates {
    private const val BASE = "https://github.com/bihanikeshav/selects/releases/download/"
    const val SOURCE = "https://github.com/bihanikeshav/selects"
    const val LATEST = BASE + "android/latest.json"
    private const val EVERY_MS = 12 * 3_600_000L
    private const val PREFS = "updates"
    private const val APK = "update.apk"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(UpdateState())
    val state = mutable.asStateFlow()
    private val lock = Mutex()

    fun installed(context: Context): Pair<Long, String> =
        context.packageManager.getPackageInfo(context.packageName, 0).let { (if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else 0L) to it.versionName.orEmpty() }

    /** Null unless the file is complete and points at Selects' own releases. */
    internal fun parse(text: String): Release? =
        runCatching {
                val o = JSONObject(text)
                Release(
                        o.getLong("versionCode"),
                        o.getString("versionName"),
                        o.getString("url"),
                        o.getLong("bytes"),
                        o.getString("sha256").lowercase(),
                        o.optString("notes"),
                    )
                    .takeIf { it.url.startsWith(BASE) && it.bytes > 0 && Regex("[0-9a-f]{64}").matches(it.sha256) }
            }
            .getOrNull()

    /** On opening the app: what the last check found, and a new check when it is old. */
    fun start(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, 0)
        val code = installed(app).first
        prefs.getString("latest", null)?.let(::parse)?.takeIf { it.code > code }?.let { r -> mutable.update { it.copy(release = r) } }
            // This build is the newest known: an old download has done its job.
            ?: file(app).delete()
        if (System.currentTimeMillis() - prefs.getLong("checked", 0) > EVERY_MS) check(app, quiet = true)
    }

    /** [quiet] keeps a failed background check to itself. */
    fun check(context: Context, quiet: Boolean = false) {
        val app = context.applicationContext
        if (mutable.value.checking || mutable.value.progress != null) return
        mutable.update { it.copy(checking = true, error = null, upToDate = false) }
        scope.launch {
            val result =
                runCatching {
                    val connection = open(LATEST)
                    try {
                        if (connection.responseCode != 200) throw IOException("Server answered ${connection.responseCode}")
                        val text = connection.inputStream.use { it.readBytes().decodeToString() }
                        parse(text)?.also {
                            app.getSharedPreferences(PREFS, 0).edit().putString("latest", text).putLong("checked", System.currentTimeMillis()).apply()
                        } ?: throw IOException("Unreadable update file")
                    } finally {
                        connection.disconnect()
                    }
                }
            val newer = result.getOrNull()?.takeIf { it.code > installed(app).first }
            mutable.update {
                it.copy(
                    checking = false,
                    release = if (result.isSuccess) newer else it.release,
                    upToDate = result.isSuccess && newer == null,
                    error = if (result.isFailure && !quiet) "Could not check. Connect to the internet." else null,
                )
            }
        }
    }

    /** True when Android still has to be told that Selects may install its own updates. */
    fun needsPermission(context: Context) = !context.packageManager.canRequestPackageInstalls()

    fun permissionIntent(context: Context): Intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

    /** Downloads the update (resuming a partial one), checks it and hands it to Android. */
    fun install(context: Context) {
        val app = context.applicationContext
        val release = mutable.value.release ?: return
        if (!lock.tryLock()) return
        mutable.update { it.copy(progress = it.progress ?: 0f, error = null, installing = false) }
        scope.launch {
            try {
                val apk = file(app)
                download(release, apk)
                if (sha256(apk) != release.sha256) {
                    apk.delete()
                    throw IOException("The download was damaged. Try again.")
                }
                mutable.update { it.copy(progress = null, installing = true) }
                commit(app, apk)
            } catch (e: Exception) {
                val text = if (e is IOException && e.message?.startsWith("The download") == true) e.message else "The download stopped. Try again to continue."
                mutable.update { it.copy(progress = null, installing = false, error = text) }
            } finally {
                lock.unlock()
            }
        }
    }

    internal fun finished(error: String?) = mutable.update { it.copy(installing = false, progress = null, error = error) }

    private fun file(context: Context) = File(context.cacheDir, APK)

    private fun open(url: String, from: Long = 0): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            useCaches = false
            if (from > 0) setRequestProperty("Range", "bytes=$from-")
        }

    private suspend fun download(release: Release, apk: File) =
        withContext(Dispatchers.IO) {
            // A partial file belongs to the release whose checksum is beside it.
            val stamp = File(apk.path + ".for")
            if (!stamp.isFile || stamp.readText() != release.sha256 || apk.length() > release.bytes) {
                apk.delete()
                stamp.writeText(release.sha256)
            }
            var have = apk.length()
            if (have == release.bytes) return@withContext
            val connection = open(release.url, have)
            try {
                val code = connection.responseCode
                if (code !in 200..299) throw IOException("Server answered $code")
                if (code != HttpURLConnection.HTTP_PARTIAL) have = 0
                RandomAccessFile(apk, "rw").use { out ->
                    out.setLength(have)
                    out.seek(have)
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(1 shl 16)
                        var shown = -1
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            have += n
                            if (have > release.bytes) throw IOException("The download was damaged. Try again.")
                            val percent = (have * 100 / release.bytes).toInt()
                            if (percent != shown) {
                                shown = percent
                                mutable.update { it.copy(progress = percent / 100f) }
                            }
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            if (have != release.bytes) throw IOException("Cut short")
        }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun commit(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(apk.length())
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("selects", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out, 1 shl 20) }
                session.fsync(out)
            }
            session.commit(result(context, id))
        }
    }

    private fun result(context: Context, id: Int): IntentSender {
        // Android fills in the outcome, so the intent has to be mutable; it names our own receiver.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, id, Intent(context, UpdateReceiver::class.java).setAction(UpdateReceiver.RESULT), flags).intentSender
    }
}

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
