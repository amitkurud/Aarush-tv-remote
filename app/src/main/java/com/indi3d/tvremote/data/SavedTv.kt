package com.indi3d.tvremote.data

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

data class HostChange(val old: String, val updated: SavedTv)

/**
 * DHCP can give a TV a new address. If exactly one discovered TV has a saved TV's name, a different
 * address, and that address isn't already saved, the saved TV (and its pairing) follows it.
 */
fun reconcileHosts(saved: List<SavedTv>, discovered: List<DiscoveredTv>): List<HostChange> {
    val savedHosts = saved.map { it.host }.toSet()
    return saved.mapNotNull { tv ->
        val match = discovered.filter { it.name == tv.name }.singleOrNull() ?: return@mapNotNull null
        if (match.host == tv.host || match.host in savedHosts) null
        else HostChange(old = tv.host, updated = tv.copy(host = match.host))
    }
}
