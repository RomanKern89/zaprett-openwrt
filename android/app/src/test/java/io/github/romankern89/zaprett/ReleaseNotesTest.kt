package io.github.romankern89.zaprett

import io.github.romankern89.zaprett.update.ReleaseNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesTest {

    private fun res(name: String): String =
        requireNotNull(javaClass.classLoader?.getResource(name)) { "missing $name" }.readText()

    private val markdownLeft = Regex("""\*\*|!\[|\]\(|^#|`|<img|\|---""", RegexOption.MULTILINE)

    @Test
    fun `russian locale gets the first section as plain text`() {
        val out = ReleaseNotes.clean(res("release-notes-android-0.1.0.md"), "ru")
        assertTrue(out, out.startsWith("zaprett для Android 0.1.0"))
        assertTrue(out, out.contains("без root"))
        assertFalse(out, markdownLeft.containsMatchIn(out))
        assertFalse(out, out.contains("Русский ·"))     // language switcher dropped
        assertFalse(out, out.contains("no root"))       // the English section is not mixed in
        assertFalse(out, out.contains("https://"))      // links unwrapped, image dropped
        assertTrue(out.length <= 602)
    }

    @Test
    fun `other locales get the English section`() {
        val out = ReleaseNotes.clean(res("release-notes-android-0.1.0.md"), "en")
        assertTrue(out, out.startsWith("English"))
        assertTrue(out, out.contains("no root"))
        assertFalse(out, out.contains("без root"))
        assertFalse(out, markdownLeft.containsMatchIn(out))
    }

    @Test
    fun `notes without an English section fall back to the first one`() {
        val body = "# Title\n\nSome **bold** and [a link](https://x.example) and `code`.\n\n- one\n- two\n\n---\n\nДругое"
        assertEquals("Title\nSome bold and a link and code.\n• one\n• two", ReleaseNotes.clean(body, "de"))
    }

    @Test
    fun `code fences and tables are dropped and the length is capped on a line boundary`() {
        val out = ReleaseNotes.clean(res("release-notes-win-0.1.5.md"), "ru", maxChars = 300)
        assertFalse(out, out.contains("msiexec /i"))
        assertFalse(out, out.contains("| Файл"))
        assertTrue(out, out.length <= 302)
        assertTrue(out, out.endsWith("…"))
    }

    @Test
    fun `empty body gives empty text`() {
        assertEquals("", ReleaseNotes.clean("", "ru"))
        assertEquals("", ReleaseNotes.clean("\n---\n", "en"))
    }
}
