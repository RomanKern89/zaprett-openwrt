package io.github.romankern89.zaprett.ui

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.romankern89.zaprett.BuildConfig
import io.github.romankern89.zaprett.ZaprettApp
import io.github.romankern89.zaprett.check.AutoPick
import io.github.romankern89.zaprett.check.ProbeResult
import io.github.romankern89.zaprett.check.Prober
import io.github.romankern89.zaprett.data.DomainList
import io.github.romankern89.zaprett.data.Service
import io.github.romankern89.zaprett.data.Settings
import io.github.romankern89.zaprett.engine.ListMode
import io.github.romankern89.zaprett.engine.SecureDns
import io.github.romankern89.zaprett.engine.Strategies
import io.github.romankern89.zaprett.engine.Strategy
import io.github.romankern89.zaprett.telegram.TelegramProbe
import io.github.romankern89.zaprett.update.UpdateChecker
import io.github.romankern89.zaprett.update.UpdateInfo
import io.github.romankern89.zaprett.update.UpdateInstaller
import io.github.romankern89.zaprett.update.Version
import io.github.romankern89.zaprett.vpn.EngineState
import io.github.romankern89.zaprett.vpn.EngineStatus
import io.github.romankern89.zaprett.vpn.ZaprettVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** State of the site check on the home screen. */
sealed interface CheckState {
    data object Idle : CheckState
    data object Running : CheckState
    data class Done(val result: ProbeResult, val viaBypass: Boolean, val at: Long) : CheckState
    data class Error(val message: String) : CheckState
}

/** Auto-pick progress: every strategy gets a result as soon as it is measured. */
data class AutoPickState(
    val running: Boolean = false,
    val current: String? = null,
    val done: Int = 0,
    val total: Int = 0,
    val baseline: ProbeResult? = null,
    val results: Map<String, ProbeResult> = emptyMap(),
    val best: String? = null,
    /** Every target opened without the bypass: no blocking on this network right now. */
    val noBlocking: Boolean = false,
    val error: String? = null,
    val finished: Boolean = false,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val done: Long, val total: Long) : UpdateState
    data class ReadyToInstall(val info: UpdateInfo, val apk: File) : UpdateState
    data class NeedsPermission(val info: UpdateInfo, val apk: File) : UpdateState
    data class Error(val message: String) : UpdateState
}

data class AppEntry(val packageName: String, val label: String, val system: Boolean, val icon: Drawable?)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val z = app as ZaprettApp
    val settings: StateFlow<Settings> = z.settings.flow
    val engine: StateFlow<EngineStatus> = EngineState.flow
    val traffic = EngineState.trafficFlow
    val services: List<Service> get() = z.bundle.usableServices
    val strategies: List<Strategy> = Strategies.all
    val log get() = z.log

    private val _check = MutableStateFlow<CheckState>(CheckState.Idle)
    val check: StateFlow<CheckState> = _check.asStateFlow()

    private val _autoPick = MutableStateFlow(AutoPickState())
    val autoPick: StateFlow<AutoPickState> = _autoPick.asStateFlow()
    private var autoPickJob: Job? = null

    private val _update = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val update: StateFlow<UpdateState> = _update.asStateFlow()

    private val _apps = MutableStateFlow<List<AppEntry>?>(null)
    val apps: StateFlow<List<AppEntry>?> = _apps.asStateFlow()

    val currentVersion: String = BuildConfig.VERSION_NAME

    init {
        val s = settings.value
        if (s.checkUpdates && System.currentTimeMillis() - s.lastUpdateCheck > 20 * 3600_000L) checkUpdate(silent = true)
    }

    fun change(restart: Boolean = true, block: (Settings) -> Settings) {
        z.settings.update(block)
        if (restart) ZaprettVpnService.restart(getApplication())
    }

    fun selectStrategy(id: String) = change { it.copy(strategyId = id) }

    fun toggleService(id: String, on: Boolean) = change { it.copy(services = if (on) it.services + id else it.services - id) }

    fun setListMode(mode: ListMode) = change { it.copy(listMode = mode) }

    fun saveUserDomains(text: String) = change { it.copy(userDomains = DomainList.parse(text).joinToString("\n")) }

    fun saveUserExcludes(text: String) = change { it.copy(userExcludes = DomainList.parse(text).joinToString("\n")) }

    /** Takes a host name or a pasted link; returns false when there is no host name in the text. */
    fun saveTelegramWorker(text: String): Boolean {
        val host = DomainList.parse(text).firstOrNull()
        if (host == null && text.isNotBlank()) return false
        change { it.copy(telegramWorker = host.orEmpty()) }
        return true
    }

    fun stop() = ZaprettVpnService.stop(getApplication())

    fun start() = ZaprettVpnService.start(getApplication())

    // ---- site check -------------------------------------------------------------------------------------

    /** Checks the enabled services: through the running bypass (a probe tpws with the same settings) or directly. */
    fun runCheck() {
        if (_check.value is CheckState.Running) return
        _check.value = CheckState.Running
        viewModelScope.launch {
            try {
                val s = settings.value
                val svc = checkServices(s)
                val on = EngineState.flow.value is EngineStatus.Running
                val r = SecureDns(s.secureDns).serve().use { dns ->
                    coroutineScope {
                        // Telegram's own servers: through the bridge when it works, otherwise as the provider lets them through.
                        val telegram = async {
                            TelegramProbe.run(viaBridge = on && s.telegramBridge, resolve = { dns.resolve(it).hostAddress }, enginePort = EngineState.socksPort, worker = s.telegramWorker.ifEmpty { null })
                        }
                        val sites = if (on) {
                            val (lists, excludes) = listsFor(s)
                            Prober.probeStrategy(getApplication(), Strategies.byId(s.strategyId), svc, lists, excludes, s.listMode, z.log, dns)
                        } else {
                            Prober.probe(svc, null)
                        }
                        ProbeResult(sites.services + telegram.await())
                    }
                }
                logFailures(r)
                _check.value = CheckState.Done(r, on, System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _check.value = CheckState.Error(e.message ?: e.toString())
            }
        }
    }

    private fun logFailures(r: ProbeResult) = r.services.flatMap { it.targets }.filter { !it.ok }
        .forEach { z.log.add("check failed: ${it.url}: ${it.error}") }

    private fun checkServices(s: Settings): List<Service> {
        val chosen = services.filter { it.id in s.services && it.targets.isNotEmpty() }
        return chosen.ifEmpty { services.filter { it.id == "youtube" || it.id == "discord" } }
    }

    private suspend fun listsFor(s: Settings): Pair<List<String>, List<String>> = withContext(Dispatchers.IO) {
        val lists = if (s.listMode == ListMode.SERVICES) {
            z.bundle.hostlistFiles(s.services) + listOfNotNull(z.bundle.writeUserList("user.txt", DomainList.parse(s.userDomains)))
        } else {
            emptyList()
        }
        val excludes = listOfNotNull(z.bundle.excludeFile(), z.bundle.writeUserList("user-exclude.txt", DomainList.parse(s.userExcludes)))
        lists to excludes
    }

    // ---- auto-pick --------------------------------------------------------------------------------------

    fun startAutoPick() {
        if (_autoPick.value.running) return
        autoPickJob = viewModelScope.launch {
            val s = settings.value
            val svc = checkServices(s)
            _autoPick.value = AutoPickState(running = true, total = strategies.size + 1, current = "baseline")
            try {
                val baseline = Prober.probe(svc, null)
                _autoPick.value = _autoPick.value.copy(baseline = baseline, done = 1)
                val (lists, excludes) = listsFor(s)
                val scored = mutableListOf<AutoPick.Scored>()
                SecureDns(s.secureDns).serve().use { dns ->
                    for (st in strategies) {
                        _autoPick.value = _autoPick.value.copy(current = st.id)
                        val r = runCatching { Prober.probeStrategy(getApplication(), st, svc, lists, excludes, s.listMode, z.log, dns) }
                            .getOrElse { if (it is CancellationException) throw it else ProbeResult(emptyList()) }
                        scored += AutoPick.Scored(st, r)
                        _autoPick.value = _autoPick.value.copy(results = _autoPick.value.results + (st.id to r), done = _autoPick.value.done + 1)
                    }
                }
                val best = AutoPick.best(scored, baseline, s.strategyId)
                _autoPick.value = _autoPick.value.copy(
                    running = false, current = null, best = best?.strategy?.id, noBlocking = AutoPick.noBlocking(baseline), finished = true,
                )
            } catch (e: CancellationException) {
                _autoPick.value = _autoPick.value.copy(running = false, current = null)
                throw e
            } catch (e: Exception) {
                _autoPick.value = _autoPick.value.copy(running = false, current = null, error = e.message ?: e.toString())
            }
        }
    }

    fun stopAutoPick() {
        autoPickJob?.cancel()
        _autoPick.value = _autoPick.value.copy(running = false, current = null)
    }

    fun applyBest() {
        _autoPick.value.best?.let { selectStrategy(it) }
    }

    // ---- apps -------------------------------------------------------------------------------------------

    fun loadApps() {
        if (_apps.value != null) return
        viewModelScope.launch(Dispatchers.IO) {
            val pm = getApplication<Application>().packageManager
            val me = getApplication<Application>().packageName
            @Suppress("DEPRECATION")
            val list = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
                .filter { p -> p.packageName != me && p.requestedPermissions?.contains(android.Manifest.permission.INTERNET) == true }
                .mapNotNull { p ->
                    val ai = p.applicationInfo ?: return@mapNotNull null
                    AppEntry(
                        packageName = p.packageName,
                        label = ai.loadLabel(pm).toString(),
                        system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0,
                        icon = runCatching { ai.loadIcon(pm) }.getOrNull(),
                    )
                }
                .sortedWith(compareBy({ it.system }, { it.label.lowercase() }))
            _apps.value = list
        }
    }

    fun toggleApp(pkg: String, on: Boolean) = change { it.copy(apps = if (on) it.apps + pkg else it.apps - pkg) }

    // ---- updates ----------------------------------------------------------------------------------------

    fun checkUpdate(silent: Boolean = false) {
        if (_update.value is UpdateState.Checking || _update.value is UpdateState.Downloading) return
        _update.value = UpdateState.Checking
        viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { UpdateChecker(BuildConfig.UPDATE_REPO).latest() }
                z.settings.update { it.copy(lastUpdateCheck = System.currentTimeMillis()) }
                val cur = Version.parse(currentVersion.substringBefore("-debug"))
                _update.value = if (info != null && cur != null && info.version > cur) UpdateState.Available(info) else UpdateState.UpToDate
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _update.value = if (silent) UpdateState.Idle else UpdateState.Error(e.message ?: e.toString())
            }
        }
    }

    fun downloadUpdate(info: UpdateInfo) {
        _update.value = UpdateState.Downloading(info, 0, info.size)
        viewModelScope.launch {
            try {
                val inst = UpdateInstaller(getApplication())
                var lastEmit = 0L
                val apk = withContext(Dispatchers.IO) {
                    inst.download(info) { done, total ->
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 150) {
                            lastEmit = now
                            _update.value = UpdateState.Downloading(info, done, total)
                        }
                    }
                }
                _update.value = if (inst.canInstall()) UpdateState.ReadyToInstall(info, apk) else UpdateState.NeedsPermission(info, apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _update.value = UpdateState.Error(e.message ?: e.toString())
            }
        }
    }

    fun install(info: UpdateInfo, apk: File) {
        val inst = UpdateInstaller(getApplication())
        if (!inst.canInstall()) {
            _update.value = UpdateState.NeedsPermission(info, apk)
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { inst.install(apk) }
                _update.value = UpdateState.ReadyToInstall(info, apk)
            } catch (e: Exception) {
                _update.value = UpdateState.Error(e.message ?: e.toString())
            }
        }
    }

    /** Called when the user returns from the "install unknown apps" settings page. */
    fun recheckInstallPermission() {
        val st = _update.value as? UpdateState.NeedsPermission ?: return
        if (UpdateInstaller(getApplication()).canInstall()) _update.value = UpdateState.ReadyToInstall(st.info, st.apk)
    }
}
