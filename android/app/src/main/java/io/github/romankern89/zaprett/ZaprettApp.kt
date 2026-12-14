package io.github.romankern89.zaprett

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import io.github.romankern89.zaprett.data.AppSettings
import io.github.romankern89.zaprett.data.BundleRepository
import io.github.romankern89.zaprett.engine.EngineLog
import io.github.romankern89.zaprett.vpn.EngineState
import io.github.romankern89.zaprett.widget.ZaprettWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ZaprettApp : Application() {
    lateinit var settings: AppSettings
        private set
    lateinit var bundle: BundleRepository
        private set
    val log = EngineLog()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = AppSettings(this)
        bundle = BundleRepository(this)
        createChannels()
        // Widgets follow the bypass state and the chosen strategy.
        scope.launch {
            combine(EngineState.flow, settings.flow.map { it.strategyId }.distinctUntilChanged()) { st, id -> st to id }
                .distinctUntilChanged()
                .collect { ZaprettWidget.updateAll(this@ZaprettApp) }
        }
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, getString(R.string.channel_service), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_EVENTS, getString(R.string.channel_events), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    companion object {
        const val CHANNEL_SERVICE = "service"
        const val CHANNEL_EVENTS = "events"
        lateinit var instance: ZaprettApp
            private set
    }
}
