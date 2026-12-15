package io.github.romankern89.zaprett.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.romankern89.zaprett.engine.ListMode
import io.github.romankern89.zaprett.engine.Strategies
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppsMode { ALL_EXCEPT, ONLY_SELECTED }

/** User settings. Immutable snapshot; changes go through [AppSettings.update]. */
data class Settings(
    val strategyId: String = Strategies.DEFAULT_ID,
    val listMode: ListMode = ListMode.SERVICES,
    val services: Set<String> = setOf("youtube", "discord"),
    val userDomains: String = "",
    val userExcludes: String = "",
    val blockQuic: Boolean = true,
    val telegramBridge: Boolean = true,
    /** Host name of the user's own Cloudflare Worker for Telegram, or empty. */
    val telegramWorker: String = "",
    val secureDns: Boolean = true,
    val appsMode: AppsMode = AppsMode.ALL_EXCEPT,
    val apps: Set<String> = emptySet(),
    val startOnBoot: Boolean = false,
    val wantRunning: Boolean = false,
    val checkUpdates: Boolean = true,
    val lastUpdateCheck: Long = 0,
    val debugLog: Boolean = false,
    val firstRunDone: Boolean = false,
)

class AppSettings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("zaprett", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val flow: StateFlow<Settings> = state.asStateFlow()
    val value: Settings get() = state.value

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val next = change(state.value)
        write(next)
        state.value = next
    }

    private fun read(): Settings {
        val d = Settings()
        return Settings(
            strategyId = prefs.getString("strategy", d.strategyId) ?: d.strategyId,
            listMode = runCatching { ListMode.valueOf(prefs.getString("list_mode", d.listMode.name) ?: "") }.getOrDefault(d.listMode),
            services = prefs.getStringSet("services", d.services)?.toSet() ?: d.services,
            userDomains = prefs.getString("user_domains", "") ?: "",
            userExcludes = prefs.getString("user_excludes", "") ?: "",
            blockQuic = prefs.getBoolean("block_quic", d.blockQuic),
            telegramBridge = prefs.getBoolean("telegram_bridge", d.telegramBridge),
            telegramWorker = prefs.getString("telegram_worker", "") ?: "",
            secureDns = prefs.getBoolean("secure_dns", d.secureDns),
            appsMode = runCatching { AppsMode.valueOf(prefs.getString("apps_mode", d.appsMode.name) ?: "") }.getOrDefault(d.appsMode),
            apps = prefs.getStringSet("apps", emptySet())?.toSet() ?: emptySet(),
            startOnBoot = prefs.getBoolean("start_on_boot", false),
            wantRunning = prefs.getBoolean("want_running", false),
            checkUpdates = prefs.getBoolean("check_updates", true),
            lastUpdateCheck = prefs.getLong("last_update_check", 0),
            debugLog = prefs.getBoolean("debug_log", false),
            firstRunDone = prefs.getBoolean("first_run_done", false),
        )
    }

    private fun write(s: Settings) {
        prefs.edit {
            putString("strategy", s.strategyId)
            putString("list_mode", s.listMode.name)
            putStringSet("services", s.services)
            putString("user_domains", s.userDomains)
            putString("user_excludes", s.userExcludes)
            putBoolean("block_quic", s.blockQuic)
            putBoolean("telegram_bridge", s.telegramBridge)
            putString("telegram_worker", s.telegramWorker)
            putBoolean("secure_dns", s.secureDns)
            putString("apps_mode", s.appsMode.name)
            putStringSet("apps", s.apps)
            putBoolean("start_on_boot", s.startOnBoot)
            putBoolean("want_running", s.wantRunning)
            putBoolean("check_updates", s.checkUpdates)
            putLong("last_update_check", s.lastUpdateCheck)
            putBoolean("debug_log", s.debugLog)
            putBoolean("first_run_done", s.firstRunDone)
        }
    }
}

/** Normalises user-entered domains: one per line, lower case, scheme/path/port stripped, invalid lines dropped. */
object DomainList {
    private val valid = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$")

    fun parse(text: String): List<String> = text.lineSequence()
        .map { it.substringBefore('#').trim().lowercase() }
        .map { it.removePrefix("https://").removePrefix("http://").removePrefix("*.").removePrefix(".") }
        .map { it.substringBefore('/').substringBefore(':') }
        .filter { it.length in 3..253 && valid.matches(it) }
        .distinct()
        .toList()
}
