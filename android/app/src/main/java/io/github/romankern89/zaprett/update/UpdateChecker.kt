package io.github.romankern89.zaprett.update

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(
    val version: Version,
    val apkUrl: String,
    val sha256: String?,
    val size: Long,
    val notes: String,
    val pageUrl: String?,
    val source: String,
)

/**
 * Finds the newest Android release. Sources, in order: the GitHub releases API (tags android-v*), then a
 * static update.json on GitHub Pages and its copy on raw.githubusercontent.com (github.io and the API are
 * blocked by some providers). The APK is authenticated later by its signing certificate, so a source can
 * at worst offer a stale or broken file, never someone else's app.
 */
class UpdateChecker(private val repo: String) {

    fun latest(): UpdateInfo? {
        val errors = mutableListOf<String>()
        for ((name, fn) in listOf<Pair<String, () -> UpdateInfo?>>(
            "api" to ::fromApi,
            "pages" to { fromManifest("https://${repo.substringBefore('/').lowercase()}.github.io/${repo.substringAfter('/')}/android/update.json", "pages") },
            "raw" to { fromManifest("https://raw.githubusercontent.com/$repo/gh-pages/android/update.json", "raw") },
        )) {
            try {
                return fn() ?: continue
            } catch (e: Exception) {
                errors += "$name: ${e.message}"
            }
        }
        if (errors.isNotEmpty()) throw IOException(errors.joinToString("; "))
        return null
    }

    private fun fromApi(): UpdateInfo? {
        val arr = JSONArray(get("https://api.github.com/repos/$repo/releases?per_page=30", accept = "application/vnd.github+json"))
        val releases = (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { !it.optBoolean("draft") && !it.optBoolean("prerelease") }
            .mapNotNull { r -> Version.fromTag(r.optString("tag_name"))?.let { it to r } }
            .sortedByDescending { it.first }
        val (version, r) = releases.firstOrNull() ?: return null
        val assets = r.optJSONArray("assets") ?: return null
        val list = (0 until assets.length()).map { assets.getJSONObject(it) }
        val apk = list.firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
        val sums = list.firstOrNull { it.optString("name") == "SHA256SUMS" }
        val sha = sums?.let { s -> parseSums(get(s.getString("browser_download_url")))[apk.getString("name")] }
        return UpdateInfo(
            version = version,
            apkUrl = apk.getString("browser_download_url"),
            sha256 = sha,
            size = apk.optLong("size"),
            notes = ReleaseNotes.clean(r.optString("body"), java.util.Locale.getDefault().language),
            pageUrl = r.optString("html_url").ifEmpty { null },
            source = "api",
        )
    }

    private fun fromManifest(url: String, source: String): UpdateInfo? = parseManifest(get(url), source)

    companion object {
        fun parseManifest(json: String, source: String): UpdateInfo? {
            val o = JSONObject(json)
            val version = Version.parse(o.getString("version")) ?: return null
            val apk = o.getString("apk_url")
            if (!apk.startsWith("https://")) return null
            val sha = o.optString("sha256").lowercase().takeIf { it.matches(Regex("^[0-9a-f]{64}$")) } ?: return null
            return UpdateInfo(version, apk, sha, o.optLong("size"), o.optString("notes"), o.optString("notes_url").ifEmpty { null }, source)
        }

        fun parseSums(text: String): Map<String, String> = text.lineSequence()
            .mapNotNull { line ->
                val m = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$").matchEntire(line.trim()) ?: return@mapNotNull null
                m.groupValues[2].trim() to m.groupValues[1].lowercase()
            }.toMap()

        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { s ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun get(url: String, accept: String? = null): String {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
                c.setRequestProperty("User-Agent", "zaprett-android")
                accept?.let { c.setRequestProperty("Accept", it) }
                val code = c.responseCode
                if (code != 200) throw IOException("HTTP $code for $url")
                return c.inputStream.bufferedReader().use { it.readText() }
            } finally {
                c.disconnect()
            }
        }
    }
}
