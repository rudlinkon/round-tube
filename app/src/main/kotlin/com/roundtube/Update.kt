package com.roundtube

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Updates the app from the releases of its repository on GitHub: it finds the latest release,
 * downloads its APK and hands it to the system's installer, which asks the user before it installs.
 */
object Update {
    /** A release on GitHub with an APK. [version] is its tag without the "v". */
    class Release(val version: String, val url: String, val size: Long)

    enum class Status { IDLE, CHECKING, DOWNLOADING }

    private const val LATEST_RELEASE = "https://api.github.com/repos/rudlinkon/round-tube/releases/latest"

    /** GitHub answers no request that does not say who asks. */
    private const val AGENT = "RoundTube"

    /** What a release is called: numbers with dots between them. Other builds are "dev" or named after a commit. */
    private val RELEASE_VERSION = Regex("""\d{1,9}(\.\d{1,9})*""")
    private const val HOUR_MS = 3_600_000L
    private const val CHECK_EVERY_MS = 6 * HOUR_MS
    private const val CHECK_AGAIN_MS = HOUR_MS / 4

    private val client = Net.client
    private val scope = MainScope()
    private lateinit var folder: File

    /** When the next check by itself is due, in [SystemClock.elapsedRealtime]. */
    private var nextCheck = 0L

    /** The version of this build. */
    var installed = ""
        private set

    /** The latest release, once a check has found it. */
    var latest by mutableStateOf<Release?>(null)
        private set

    var status by mutableStateOf(Status.IDLE)
        private set

    /** How much of the APK is downloaded, from 0 to 1. */
    var progress by mutableFloatStateOf(0f)
        private set

    /** What went wrong the last time the user asked for a check or an update. */
    var problem by mutableStateOf<String?>(null)
        private set

    /** The version the user chose not to update to for now. */
    private var postponed by mutableStateOf<String?>(null)

    /** True when this build is a release. A build made by hand is not, and is not told about releases by itself. */
    val isRelease get() = RELEASE_VERSION.matches(installed)

    /** The release this build can be updated to, if there is one. */
    val newer get() = latest?.takeIf { isRelease && isHigher(it.version, installed) }

    /** The release to tell the user about without being asked. */
    val announced get() = newer?.takeIf { it.version != postponed }

    fun init(context: Context) {
        installed = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
        folder = File(context.cacheDir, "update")
        // An APK stays only as long as it is still to be installed.
        folder.listFiles()?.forEach { file ->
            val version = file.name.removePrefix("RoundTube-").removeSuffix(".apk")
            val wanted = file.name.endsWith(".apk") && RELEASE_VERSION.matches(version) && (!isRelease || isHigher(version, installed))
            if (!wanted) file.delete()
        }
        scope.launch { Net.connected.collect { checkIfDue() } }
        checkIfDue()
    }

    /** Looks for a newer release if the last look is a while ago. */
    fun checkIfDue() {
        if (Net.online && SystemClock.elapsedRealtime() >= nextCheck) check(byHand = false)
    }

    /** Looks for the latest release. Only a check [byHand] reports what went wrong. */
    fun check(byHand: Boolean = true) {
        if (status != Status.IDLE) return
        status = Status.CHECKING
        if (byHand) problem = null
        scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { latestRelease() } }
            nextCheck = SystemClock.elapsedRealtime() + if (found.isSuccess) CHECK_EVERY_MS else CHECK_AGAIN_MS
            found.onSuccess { latest = it }
            if (found.isFailure && byHand) problem = failure("Could not look for updates. Try again later.")
            status = Status.IDLE
        }
    }

    /** Leaves the latest release alone until the app is started again. */
    fun postpone() {
        postponed = latest?.version
    }

    /** Downloads the APK of the latest release, unless it is here already, and opens the system's installer with it. */
    fun install(context: Context) {
        val release = latest ?: return
        if (status != Status.IDLE) return
        status = Status.DOWNLOADING
        progress = 0f
        problem = null
        scope.launch {
            val file = File(folder, "RoundTube-${release.version}.apk")
            val downloaded = withContext(Dispatchers.IO) { runCatching { if (file.length() != release.size) download(release, file) } }
            status = Status.IDLE
            if (downloaded.isFailure) {
                problem = failure("The download failed. Try again.")
                return@launch
            }
            val apk = FileProvider.getUriForFile(context, "${context.packageName}.update", file)
            val installer = Intent(Intent.ACTION_VIEW)
                .setDataAndType(apk, "application/vnd.android.package-archive")
                // In a task of its own the installer stays on screen when the update stops this app.
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(installer) }
                .onFailure { problem = "This device has no app to install it with." }
        }
    }

    /** What to tell the user after a failed request: that there is no connection, or else [otherwise]. */
    private fun failure(otherwise: String) = when {
        Store.offlineMode -> "Offline mode is on. Switch it off first."
        Net.online -> otherwise
        else -> "No connection. Try again later."
    }

    /** The latest release of the repository, or null when it has none with an APK. Blocking. */
    private fun latestRelease(): Release? {
        val request = Request.Builder().url(LATEST_RELEASE)
            .header("Accept", "application/vnd.github+json").header("User-Agent", AGENT).build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) return null // no release yet
            if (!response.isSuccessful) error("GitHub answered ${response.code} for the latest release")
            val release = JSONObject(response.body.string())
            val version = release.getString("tag_name").removePrefix("v").takeIf(RELEASE_VERSION::matches) ?: return null
            val assets = release.getJSONArray("assets")
            val apk = (0 until assets.length()).map(assets::getJSONObject)
                .firstOrNull { it.getString("name").endsWith(".apk") } ?: return null
            return Release(version, apk.getString("browser_download_url"), apk.getLong("size"))
        }
    }

    /** Downloads the APK of [release] to [file], which exists only once it is complete. Blocking. */
    private fun download(release: Release, file: File) {
        folder.mkdirs()
        folder.listFiles()?.forEach(File::delete)
        val part = File(folder, "${file.name}.part")
        client.newCall(Request.Builder().url(release.url).header("User-Agent", AGENT).build()).execute().use { response ->
            if (!response.isSuccessful) error("GitHub answered ${response.code} for the APK")
            response.body.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        done += count
                        progress = done.toFloat() / release.size
                    }
                }
            }
        }
        if (part.length() != release.size) error("The APK has ${part.length()} bytes instead of ${release.size}")
        if (!part.renameTo(file)) error("Could not keep the APK")
    }

    /** True when version [a] is higher than [b], number by number: 0.10 is higher than 0.9, and 1.0.1 than 1.0. */
    private fun isHigher(a: String, b: String): Boolean {
        val x = a.split('.').map(String::toInt)
        val y = b.split('.').map(String::toInt)
        for (i in 0 until maxOf(x.size, y.size)) {
            val difference = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (difference != 0) return difference > 0
        }
        return false
    }
}
