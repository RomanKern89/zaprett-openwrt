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
    /** Port of the Telegram bridge; connections to Telegram addresses go there. */
    val telegramPort: Int? = null,
    /** Host name of the user's own Cloudflare Worker for Telegram. */
    val telegramWorker: String? = null,
    /** Port of the app's resolver ([SecureDns]). */
    val dnsPort: Int? = null,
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
        telegramPort?.let { a += "--socks-tg-bridge=$it" }
        dnsPort?.let { a += "--socks-dns=$it" }
        a += "--filter-tcp=80,443"
        when (mode) {
            ListMode.SERVICES -> {
                // The bridge's spare route to Telegram goes through the engine and needs the strategy too.
                if (telegramPort != null) a += "--hostlist-domains=" + listOfNotNull(TELEGRAM_DOMAIN, telegramWorker).joinToString(",")
                if (hostlists.isEmpty() && telegramPort == null) {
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
        const val TELEGRAM_DOMAIN = "web.telegram.org"
    }
}
