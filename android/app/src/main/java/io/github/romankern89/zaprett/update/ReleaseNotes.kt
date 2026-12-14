package io.github.romankern89.zaprett.update

/**
 * Turns a GitHub release body (Markdown, several languages separated by `---`) into short plain text for the
 * update card: picks the section in the device language (Russian-speaking locales get the first section, others the
 * "English" one when it exists), drops images, code fences and HTML, unwraps links, emphasis and headings, and
 * keeps whole lines up to [maxChars].
 */
object ReleaseNotes {

    private val ruLike = setOf("ru", "uk", "be", "kk", "uz", "ky", "tg", "hy", "az", "ka")

    fun clean(body: String, language: String, maxChars: Int = 600): String {
        val text = body.replace("\r\n", "\n").replace('\r', '\n')
        val sections = text.split(Regex("(?m)^\\s*(?:---+|\\*\\*\\*+)\\s*$")).map { it.trim() }.filter { it.isNotEmpty() }
        if (sections.isEmpty()) return ""
        val english = sections.firstOrNull { s -> s.lineSequence().any { isHeading(it) && it.contains("english", ignoreCase = true) } }
        val section = if (language.lowercase() in ruLike || english == null) sections.first() else english
        val out = StringBuilder()
        var fence = false
        var blank = false
        for (raw in section.lineSequence()) {
            val t = raw.trim()
            if (t.startsWith("```")) { fence = !fence; continue }
            if (fence) continue
            if (t.startsWith("![") || t.startsWith("<")) continue
            if (t.startsWith("|")) continue
            var line = t
            if (isHeading(line)) line = line.trimStart('#').trim()
            if (line.contains("English", ignoreCase = false) && line.contains("·")) continue   // language switcher
            line = line
                .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), "")
                .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
                .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
                .replace(Regex("(?<![\\w*])\\*([^*\\n]+)\\*(?![\\w*])"), "$1")
                .replace(Regex("`([^`]+)`"), "$1")
                .replace(Regex("^[-*+]\\s+"), "• ")
                .trim()
            if (line.isEmpty()) {
                if (out.isNotEmpty()) blank = true
                continue
            }
            val sep = when {
                out.isEmpty() -> ""
                blank || line.startsWith("• ") -> "\n"
                else -> " "
            }
            if (out.length + sep.length + line.length > maxChars) {
                if (out.isEmpty()) out.append(line.take(maxChars - 1)).append('…') else out.append(" …")
                break
            }
            out.append(sep).append(line)
            blank = false
        }
        return out.toString().trim()
    }

    private fun isHeading(line: String) = line.trimStart().startsWith("#")
}
