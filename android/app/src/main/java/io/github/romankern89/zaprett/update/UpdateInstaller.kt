package io.github.romankern89.zaprett.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import io.github.romankern89.zaprett.ZaprettApp
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Downloads, authenticates and installs an update APK. */
class UpdateInstaller(private val context: Context) {
    private val dir = File(context.cacheDir, "updates").apply { mkdirs() }

    fun download(info: UpdateInfo, progress: (Long, Long) -> Unit): File {
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "zaprett-${info.version}.apk")
        val part = File(dir, out.name + ".part")
        var url = info.apkUrl
        var conn: HttpURLConnection
        var hops = 0
        while (true) {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "zaprett-android")
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: throw IOException("redirect without Location")
                conn.disconnect()
                url = URL(URL(url), loc).toString()
                if (!url.startsWith("https://") || ++hops > 5) throw IOException("bad redirect: $url")
                continue
            }
            if (code != 200) throw IOException("HTTP $code")
            break
        }
        val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.size
        if (total > MAX_SIZE) throw IOException("update is too large: $total bytes")
        try {
            conn.inputStream.use { inp ->
                part.outputStream().use { o ->
                    val buf = ByteArray(65536)
                    var done = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (done > MAX_SIZE) throw IOException("update is too large")
                        progress(done, total)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if (info.size > 0 && part.length() != info.size) throw IOException("size mismatch: ${part.length()} != ${info.size}")
        info.sha256?.let { want ->
            val got = UpdateChecker.sha256(part)
            if (got != want) {
                part.delete()
                throw IOException("sha256 mismatch")
            }
        }
        verifyApk(part, info)
        part.renameTo(out)
        return out
    }

    /** The APK must be this app, newer, and signed with the same certificate as the installed one. */
    private fun verifyApk(file: File, info: UpdateInfo) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: throw IOException("not a valid APK")
        if (archive.packageName != context.packageName) throw IOException("APK is for another app: ${archive.packageName}")
        val current = pm.getPackageInfo(context.packageName, flags)
        // The new APK's signing lineage must contain our certificate (same rule as Android, and it keeps
        // working after a key rotation). Android re-checks this on install; here it fails early and clearly.
        val installed = signerDigests(current)
        if (installed.isEmpty() || !signerDigests(archive).containsAll(installed)) {
            file.delete()
            throw IOException("APK signature does not match the installed app")
        }
        val newCode = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else @Suppress("DEPRECATION") archive.versionCode.toLong()
        val curCode = if (Build.VERSION.SDK_INT >= 28) current.longVersionCode else @Suppress("DEPRECATION") current.versionCode.toLong()
        if (newCode <= curCode) throw IOException("APK is not newer (versionCode $newCode <= $curCode)")
        val apkVersion = archive.versionName?.let { Version.parse(it) }
        if (apkVersion != null && apkVersion != info.version) throw IOException("APK version ${archive.versionName} != release ${info.version}")
    }

    private fun signerDigests(p: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = p.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION") p.signatures
        } ?: return emptySet()
        return sigs.map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Hands the APK to the system installer; the user confirms the update in the system dialog. */
    fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { inp ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    inp.copyTo(out)
                    session.fsync(out)
                }
            }
            val intent = Intent(context, InstallResultReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(context, id, intent, flags)
            session.commit(pi.intentSender)
        }
    }

    companion object {
        private const val MAX_SIZE = 200L * 1024 * 1024
    }
}

/** Receives the installer's answer: asks the user to confirm, or records the outcome. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> ZaprettApp.instance.log.add("update installed")
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                ZaprettApp.instance.log.add("update failed: $msg")
                UpdateEvents.failed(msg)
            }
        }
    }
}

/** Last installer failure, shown in Settings. */
object UpdateEvents {
    @Volatile var lastError: String? = null
        private set

    fun failed(msg: String) {
        lastError = msg
    }
}
