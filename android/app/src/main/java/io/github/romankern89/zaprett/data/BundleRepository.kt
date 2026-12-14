package io.github.romankern89.zaprett.data

import android.content.Context
import org.json.JSONObject
import java.io.File

data class TestTarget(val url: String, val minBytes: Long)

/** A service from the shared bundle (the same presets.json and lists as the router and Windows versions). */
data class Service(
    val id: String,
    val names: Map<String, String>,
    val descriptions: Map<String, String>,
    val notes: Map<String, String>,
    val lists: List<String>,
    val works: String,
    val targets: List<TestTarget>,
) {
    fun name(lang: String) = names[lang] ?: names["en"] ?: id
    fun description(lang: String) = descriptions[lang] ?: descriptions["en"] ?: ""
    fun note(lang: String) = notes[lang] ?: notes["en"] ?: ""
}

/**
 * Reads services and lists from the app assets (copied from packages/zaprett at build time) and keeps the
 * list files in the app's private storage, where tpws reads them.
 */
class BundleRepository(private val context: Context) {
    val services: List<Service> by lazy { loadServices() }

    private val listDir: File get() = File(context.filesDir, "lists").apply { mkdirs() }

    /** Services whose lists the app can use (tpws works with host lists; IP-set-only services are not offered). */
    val usableServices: List<Service> get() = services.filter { s -> s.lists.isNotEmpty() && s.lists.all { listAsset(it) != null } }

    private fun loadServices(): List<Service> {
        val text = context.assets.open("bundle/presets.json").bufferedReader().use { it.readText() }
        return parseServices(text)
    }

    private fun listAsset(id: String): String? {
        val path = "bundle/lists/include/$id.txt"
        return runCatching { context.assets.open(path).close(); path }.getOrNull()
    }

    /** Copies a bundled list to private storage (refreshing it when the app was updated) and returns its path. */
    private fun materialize(assetPath: String, name: String): File {
        val out = File(listDir, name)
        val data = context.assets.open(assetPath).use { it.readBytes() }
        if (!out.exists() || !out.readBytes().contentEquals(data)) {
            val tmp = File(listDir, "$name.tmp")
            tmp.writeBytes(data)
            tmp.renameTo(out)
        }
        return out
    }

    fun hostlistFiles(serviceIds: Set<String>): List<String> = usableServices
        .filter { it.id in serviceIds }
        .flatMap { it.lists }
        .distinct()
        .mapNotNull { id -> listAsset(id)?.let { materialize(it, "$id.txt").absolutePath } }

    fun excludeFile(): String? = runCatching { materialize("bundle/lists/exclude/zaprett-exclude.txt", "zaprett-exclude.txt").absolutePath }.getOrNull()

    /** Writes the user's own list; returns the path, or null when it is empty (an empty list must not be passed to tpws). */
    fun writeUserList(name: String, domains: List<String>): String? {
        val f = File(listDir, name)
        if (domains.isEmpty()) {
            f.delete()
            return null
        }
        val tmp = File(listDir, "$name.tmp")
        tmp.writeText(domains.joinToString("\n", postfix = "\n"))
        tmp.renameTo(f)
        return f.absolutePath
    }

    companion object {
        fun parseServices(json: String): List<Service> {
            val root = JSONObject(json)
            val arr = root.getJSONArray("services")
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                fun loc(key: String) = buildMap {
                    put("ru", o.optString(key))
                    o.optString("${key}_en").takeIf { it.isNotEmpty() }?.let { put("en", it) }
                    o.optString("${key}_zh").takeIf { it.isNotEmpty() }?.let { put("zh", it) }
                }
                val lists = o.optJSONArray("lists")
                val tt = o.optJSONArray("test_targets")
                Service(
                    id = o.getString("id"),
                    names = loc("name"),
                    descriptions = loc("description"),
                    notes = loc("note"),
                    lists = if (lists == null) emptyList() else (0 until lists.length()).map { lists.getString(it) },
                    works = o.optString("works", "partial"),
                    targets = if (tt == null) emptyList() else (0 until tt.length()).map {
                        val t = tt.getJSONObject(it)
                        TestTarget(t.getString("url"), t.optLong("min_bytes", 0))
                    },
                )
            }
        }
    }
}
