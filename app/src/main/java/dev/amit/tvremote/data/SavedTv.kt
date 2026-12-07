package dev.amit.tvremote.data

data class SavedTv(val name: String, val host: String, val paired: Boolean)

/** Line-per-TV, tab-separated encoding for DataStore. Kept dependency-free so it is unit-testable. */
object SavedTvCodec {
    fun encode(tvs: List<SavedTv>): String =
        tvs.joinToString("\n") { listOf(clean(it.name), clean(it.host), it.paired.toString()).joinToString("\t") }

    fun decode(text: String): List<SavedTv> = text.lineSequence().mapNotNull { line ->
        val parts = line.split('\t')
        if (parts.size != 3 || parts[1].isBlank()) null
        else SavedTv(parts[0], parts[1], parts[2].toBoolean())
    }.toList()

    private fun clean(s: String) = s.replace(Regex("[\\t\\r\\n]+"), " ").trim()
}
