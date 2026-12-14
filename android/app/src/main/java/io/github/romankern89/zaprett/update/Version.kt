package io.github.romankern89.zaprett.update

/** Semantic version MAJOR.MINOR.PATCH[-suffix]; a version with a suffix is older than the same one without. */
data class Version(val major: Int, val minor: Int, val patch: Int, val suffix: String?) : Comparable<Version> {
    override fun compareTo(other: Version): Int {
        compareValues(major, other.major).let { if (it != 0) return it }
        compareValues(minor, other.minor).let { if (it != 0) return it }
        compareValues(patch, other.patch).let { if (it != 0) return it }
        return when {
            suffix == other.suffix -> 0
            suffix == null -> 1
            other.suffix == null -> -1
            else -> suffix.compareTo(other.suffix)
        }
    }

    override fun toString(): String = "$major.$minor.$patch" + (suffix?.let { "-$it" } ?: "")

    companion object {
        private val re = Regex("^v?(\\d{1,5})\\.(\\d{1,5})\\.(\\d{1,5})(?:-([0-9A-Za-z.]{1,32}))?$")

        fun parse(text: String): Version? {
            val m = re.matchEntire(text.trim()) ?: return null
            return Version(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4].ifEmpty { null })
        }

        /** "android-v0.2.0" → 0.2.0; other tags (router, Windows) → null. */
        fun fromTag(tag: String): Version? = if (tag.startsWith(TAG_PREFIX)) parse(tag.removePrefix(TAG_PREFIX)) else null

        const val TAG_PREFIX = "android-v"
    }
}
