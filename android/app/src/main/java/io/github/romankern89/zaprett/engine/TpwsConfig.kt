package io.github.romankern89.zaprett.engine

/** Which connections the strategy is applied to. */
enum class ListMode { SERVICES, ALL }

/** Everything needed to start tpws. Pure data; [toArgs] is covered by unit tests. */
data class TpwsConfig(
    val socksPort: Int,
    val udpRelayPort: Int?,
    val strategy: Strategy,
    val mode: ListMode,
    /** Host list files of the enabled services and the user's own list (SERVICES mode). */
    val hostlists: List<String>,
    /** Domains the strategy must never touch (banks, government sites; user exclusions). */
    val excludeLists: List<String>,
    val debug: Boolean = false,
) {
    fun toArgs(): List<String> {
        val a = mutableListOf(
            "--socks",
            "--bind-addr=127.0.0.1",
            "--port=$socksPort",
            "--maxconn=1024",
            "--debug=${if (debug) 1 else 0}",
        )
        udpRelayPort?.let { a += "--socks-udp-relay=$it" }
        a += "--filter-tcp=80,443"
        when (mode) {
            ListMode.SERVICES -> {
                if (hostlists.isEmpty()) {
                    // An empty host list means "every site" for tpws. Nothing is selected, so the
                    // strategy must touch nothing: a guard domain that can never match.
                    a += "--hostlist-domains=$GUARD_DOMAIN"
                } else {
                    hostlists.forEach { a += "--hostlist=$it" }
                }
            }
            ListMode.ALL -> Unit
        }
        excludeLists.forEach { a += "--hostlist-exclude=$it" }
        a += strategy.args
        return a
    }

    companion object {
        const val GUARD_DOMAIN = "zaprett-guard.invalid"
    }
}
