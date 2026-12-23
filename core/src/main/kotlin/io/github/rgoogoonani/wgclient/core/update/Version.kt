package io.github.rgoogoonani.wgclient.core.update

/** A version such as 1.0.0-beta.10, ordered by the rules of semver.org. */
class Version private constructor(private val numbers: List<Long>, private val pre: List<String>, private val text: String) : Comparable<Version> {
    /** A test version, before the final one of the same number. */
    val isTest: Boolean get() = pre.isNotEmpty()

    override fun compareTo(other: Version): Int {
        numbers.zip(other.numbers).forEach { (a, b) -> if (a != b) return a.compareTo(b) }
        if (!isTest || !other.isTest) return pre.isEmpty().compareTo(other.pre.isEmpty())
        pre.zip(other.pre).forEach { (a, b) ->
            val c = comparePart(a, b)
            if (c != 0) return c
        }
        return pre.size.compareTo(other.pre.size)
    }

    /** Numbers by value (beta.10 is newer than beta.9), and before words. */
    private fun comparePart(a: String, b: String): Int {
        val x = a.toLongOrNull()
        val y = b.toLongOrNull()
        return when {
            x != null && y != null -> x.compareTo(y)
            x != null -> -1
            y != null -> 1
            else -> a.compareTo(b)
        }
    }

    override fun equals(other: Any?) = other is Version && compareTo(other) == 0
    override fun hashCode() = 31 * numbers.hashCode() + pre.hashCode()
    override fun toString() = text

    companion object {
        private val FORMAT = Regex("""(\d{1,9})\.(\d{1,9})\.(\d{1,9})(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z.-]+)?""")

        fun parse(text: String): Version? {
            val m = FORMAT.matchEntire(text) ?: return null
            val pre = m.groupValues[4].let { if (it.isEmpty()) emptyList() else it.split('.') }
            return Version((1..3).map { m.groupValues[it].toLong() }, pre, text)
        }
    }
}
