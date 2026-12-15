package io.github.romankern89.zaprett.vpn

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.service.quicksettings.TileService
import android.content.ComponentName
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.romankern89.zaprett.MainActivity
import io.github.romankern89.zaprett.R
import io.github.romankern89.zaprett.ZaprettApp
import io.github.romankern89.zaprett.data.AppsMode
import io.github.romankern89.zaprett.data.DomainList
import io.github.romankern89.zaprett.engine.ListMode
import io.github.romankern89.zaprett.engine.SecureDns
import io.github.romankern89.zaprett.engine.Strategies
import io.github.romankern89.zaprett.engine.TpwsConfig
import io.github.romankern89.zaprett.engine.TpwsProcess
import io.github.romankern89.zaprett.engine.UdpRelay
import io.github.romankern89.zaprett.telegram.TelegramBridge
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The bypass without root: a local VPN catches the traffic of all apps (except excluded ones and this app),
 * hev-socks5-tunnel turns it into SOCKS5 connections, and tpws (zapret) forwards them to the network,
 * applying the chosen strategy to the sites from the enabled lists. UDP goes through [UdpRelay], connections to
 * Telegram through [TelegramBridge], and site names are resolved by [SecureDns].
 */
class ZaprettVpnService : VpnService() {
    private val app get() = ZaprettApp.instance
    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "zaprett-vpn") }

    private var tun: ParcelFileDescriptor? = null
    private var tpws: TpwsProcess? = null
    private var relay: UdpRelay? = null
    private var dns: SecureDns? = null
    private var telegram: TelegramBridge? = null
    private var statsTask: ScheduledFuture<*>? = null
    private var restarts = ArrayDeque<Long>()
    @Volatile private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                app.settings.update { it.copy(wantRunning = false) }
                worker.execute { stopAll(null) }
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                goForeground()
                worker.execute { restartEngine() }
                return START_STICKY
            }
            else -> { // start, always-on VPN (null action) or boot
                goForeground()
                app.settings.update { it.copy(wantRunning = true) }
                worker.execute { startAll() }
                return START_STICKY
            }
        }
    }

    private fun goForeground() {
        val n = buildNotification(getString(R.string.notif_starting))
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    private fun startAll() {
        if (EngineState.flow.value is EngineStatus.Running && tun != null) return
        stopping = false
        EngineState.set(EngineStatus.Starting)
        val s = app.settings.value
        val engine = try {
            val d = SecureDns(s.secureDns, app.log::add).serve()
            dns = d
            val r = UdpRelay(blockQuic = s.blockQuic, resolve = d::resolve).start()
            relay = r
            val tg = if (s.telegramBridge) TelegramBridge({ d.resolve(it).hostAddress }, app.log::add, s.telegramWorker.ifEmpty { null }).start() else null
            telegram = tg
            TpwsProcess.start(this, buildConfig(r.port, d.port, tg?.port), app.log).also {
                tpws = it
                d.useEngine(it.config.socksPort)
                tg?.enginePort = it.config.socksPort
                EngineState.socksPort = it.config.socksPort
            }
        } catch (e: Exception) {
            app.log.add("engine failed: ${e.message}")
            fail(FailReason.ENGINE, e.message ?: e.toString())
            return
        }
        val fd = try {
            establish(s.appsMode, s.apps)
        } catch (e: Exception) {
            app.log.add("tunnel failed: ${e.message}")
            fail(FailReason.TUNNEL, e.message ?: e.toString())
            return
        }
        if (fd == null) {
            fail(FailReason.NO_PERMISSION, "VPN permission is not granted")
            return
        }
        tun = fd
        val cfg = File(filesDir, "tunnel.yml")
        cfg.writeText(hevConfig(engine.config.socksPort))
        if (!TProxyService.TProxyStartService(cfg.absolutePath, fd.fd)) {
            fail(FailReason.TUNNEL, "tunnel did not start")
            return
        }
        val strategy = Strategies.byId(s.strategyId)
        EngineState.set(EngineStatus.Running(System.currentTimeMillis(), strategy.id))
        app.log.add("running: strategy ${strategy.id}, lists ${s.listMode}, udp relay ${relay?.port}, telegram bridge ${telegram?.port ?: "off"}, secure dns ${if (s.secureDns) "on" else "off"}")
        updateNotification()
        startWatchers()
        requestTileUpdate()
    }

    private fun buildConfig(udpPort: Int, dnsPort: Int, telegramPort: Int?): TpwsConfig {
        val s = app.settings.value
        val hostlists = if (s.listMode == ListMode.SERVICES) {
            app.bundle.hostlistFiles(s.services) + listOfNotNull(app.bundle.writeUserList("user.txt", DomainList.parse(s.userDomains)))
        } else {
            emptyList()
        }
        val excludes = listOfNotNull(app.bundle.excludeFile(), app.bundle.writeUserList("user-exclude.txt", DomainList.parse(s.userExcludes)))
        return TpwsConfig(
            socksPort = TpwsProcess.freePort(),
            udpRelayPort = udpPort,
            strategy = Strategies.byId(s.strategyId),
            mode = s.listMode,
            hostlists = hostlists,
            excludeLists = excludes,
            debug = s.debugLog,
            telegramPort = telegramPort,
            telegramWorker = s.telegramWorker.ifEmpty { null },
            dnsPort = dnsPort,
        )
    }

    private fun establish(appsMode: AppsMode, apps: Set<String>): ParcelFileDescriptor? {
        val b = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(MTU)
            .addAddress(TUN_IPV4, 30)
            .addRoute("0.0.0.0", 0)
            .addAddress(TUN_IPV6, 126)
            .addRoute("::", 0)
            .addDnsServer(MAPDNS_IPV4)
            .setConfigureIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) b.setMetered(false)
        val pm = packageManager
        fun installed(p: String) = runCatching { pm.getPackageInfo(p, 0) }.isSuccess
        when (appsMode) {
            AppsMode.ALL_EXCEPT -> {
                b.addDisallowedApplication(packageName)
                apps.filter { it != packageName && installed(it) }.forEach { runCatching { b.addDisallowedApplication(it) } }
            }
            AppsMode.ONLY_SELECTED -> {
                val chosen = apps.filter { it != packageName && installed(it) }
                if (chosen.isEmpty()) {
                    b.addDisallowedApplication(packageName)
                } else {
                    chosen.forEach { runCatching { b.addAllowedApplication(it) } }
                }
            }
        }
        return b.establish()
    }

    private fun hevConfig(socksPort: Int): String = """
        tunnel:
          mtu: $MTU
          ipv4: $TUN_IPV4
          ipv6: '$TUN_IPV6'
        socks5:
          port: $socksPort
          address: 127.0.0.1
          udp: 'udp'
        mapdns:
          address: $MAPDNS_IPV4
          port: 53
          network: 100.64.0.0
          netmask: 255.192.0.0
          cache-size: 10000
        misc:
          task-stack-size: 81920
          connect-timeout: 10000
          log-level: warn
    """.trimIndent() + "\n"

    private fun startWatchers() {
        val t = tpws ?: return
        Thread({
            val code = t.waitFor()
            if (stopping || tpws !== t) return@Thread
            app.log.add("tpws exited unexpectedly (code $code)")
            worker.execute { onEngineDied() }
        }, "tpws-watch").apply { isDaemon = true }.start()
        var last = LongArray(4)
        var lastAt = System.currentTimeMillis()
        statsTask = worker.scheduleWithFixedDelay({
            val st = runCatching { TProxyService.TProxyGetStats() }.getOrNull() ?: return@scheduleWithFixedDelay
            if (st.size < 4) return@scheduleWithFixedDelay
            val now = System.currentTimeMillis()
            val dt = ((now - lastAt).coerceAtLeast(1)) / 1000.0
            EngineState.setTraffic(Traffic(st[1], st[3], ((st[1] - last[1]) / dt).toLong(), ((st[3] - last[3]) / dt).toLong()))
            last = st
            lastAt = now
            updateNotification()
        }, 1, 2, TimeUnit.SECONDS)
    }

    private fun onEngineDied() {
        val now = System.currentTimeMillis()
        while (restarts.isNotEmpty() && now - restarts.first() > 60_000) restarts.removeFirst()
        if (restarts.size >= 3) {
            fail(FailReason.ENGINE, getString(R.string.err_engine_crashloop))
            return
        }
        restarts.addLast(now)
        restartEngine()
    }

    /** Applies new settings: the tunnel is rebuilt so app exclusions and lists take effect. */
    private fun restartEngine() {
        if (tun == null) {
            startAll()
            return
        }
        stopAll(keepService = true)
        startAll()
    }

    private fun fail(reason: FailReason, detail: String) {
        stopAll(EngineStatus.Failed(reason, detail))
    }

    private fun stopAll(finalStatus: EngineStatus?, keepService: Boolean = false) {
        stopping = true
        if (!keepService) EngineState.set(EngineStatus.Stopping)
        statsTask?.cancel(false)
        statsTask = null
        runCatching { TProxyService.TProxyStopService() }
        runCatching { tun?.close() }
        tun = null
        runCatching { tpws?.close() }
        tpws = null
        EngineState.socksPort = null
        runCatching { telegram?.close() }
        telegram = null
        runCatching { relay?.close() }
        relay = null
        runCatching { dns?.close() }
        dns = null
        if (keepService) return
        EngineState.set(finalStatus ?: EngineStatus.Stopped)
        if (finalStatus is EngineStatus.Failed) notifyFailure(finalStatus)
        requestTileUpdate()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopAll(keepService: Boolean) = stopAll(null, keepService)

    override fun onRevoke() {
        app.log.add("VPN revoked by the system or another VPN app")
        app.settings.update { it.copy(wantRunning = false) }
        worker.execute { stopAll(EngineStatus.Failed(FailReason.REVOKED, "revoked")) }
    }

    override fun onDestroy() {
        if (tun != null || tpws != null) stopAll(null, keepService = true)
        if (EngineState.isActive) EngineState.set(EngineStatus.Stopped)
        worker.shutdown()
        super.onDestroy()
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ZaprettVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, ZaprettApp.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_zaprett)
            .setContentTitle(getString(R.string.notif_title_on))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColor(ContextCompat.getColor(this, R.color.brand_teal))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.action_turn_off), stop)
            .build()
    }

    private fun updateNotification() {
        val st = EngineState.flow.value as? EngineStatus.Running ?: return
        val strategy = Strategies.byId(st.strategyId).name(getString(R.string.data_lang))
        val t = EngineState.trafficFlow.value
        val text = getString(R.string.notif_running, strategy, formatBytes(this, t.rxRate), formatBytes(this, t.txRate))
        val nm = getSystemService(android.app.NotificationManager::class.java)
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            nm.notify(NOTIF_ID, buildNotification(text))
        }
    }

    private fun notifyFailure(f: EngineStatus.Failed) {
        if (f.reason == FailReason.REVOKED) return
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, ZaprettApp.CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_stat_zaprett)
            .setContentTitle(getString(R.string.notif_failed))
            .setContentText(f.detail.take(200))
            .setStyle(NotificationCompat.BigTextStyle().bigText(f.detail.take(600)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(android.app.NotificationManager::class.java).notify(NOTIF_FAIL_ID, n)
    }

    private fun requestTileUpdate() {
        runCatching { TileService.requestListeningState(this, ComponentName(this, ToggleTileService::class.java)) }
    }

    companion object {
        const val ACTION_START = "io.github.romankern89.zaprett.START"
        const val ACTION_STOP = "io.github.romankern89.zaprett.STOP"
        const val ACTION_RESTART = "io.github.romankern89.zaprett.RESTART"
        private const val NOTIF_ID = 1
        private const val NOTIF_FAIL_ID = 2
        private const val MTU = 8500
        const val TUN_IPV4 = "198.18.0.1"
        const val TUN_IPV6 = "fd6e:7a70:7265::1"
        const val MAPDNS_IPV4 = "198.18.0.2"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ZaprettVpnService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ZaprettVpnService::class.java).setAction(ACTION_STOP))
        }

        fun restart(context: Context) {
            if (!EngineState.isActive) return
            ContextCompat.startForegroundService(context, Intent(context, ZaprettVpnService::class.java).setAction(ACTION_RESTART))
        }

        /** Short size in the app's language ("1.9 MB", "1,9 МБ", "1.9 MB"); units follow the per-app locale. */
        fun formatBytes(context: Context, v: Long): String = android.text.format.Formatter.formatShortFileSize(context, v)
    }
}
