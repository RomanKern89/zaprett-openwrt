package io.github.romankern89.zaprett.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface EngineStatus {
    data object Stopped : EngineStatus
    data object Starting : EngineStatus
    data class Running(val since: Long, val strategyId: String) : EngineStatus
    data object Stopping : EngineStatus
    data class Failed(val reason: FailReason, val detail: String) : EngineStatus
}

enum class FailReason { NO_PERMISSION, ENGINE, TUNNEL, REVOKED }

data class Traffic(val txBytes: Long = 0, val rxBytes: Long = 0, val txRate: Long = 0, val rxRate: Long = 0)

/** Process-wide state of the bypass, observed by the UI, the tile and the notification. */
object EngineState {
    private val status = MutableStateFlow<EngineStatus>(EngineStatus.Stopped)
    val flow: StateFlow<EngineStatus> = status.asStateFlow()

    private val traffic = MutableStateFlow(Traffic())
    val trafficFlow: StateFlow<Traffic> = traffic.asStateFlow()

    /** SOCKS port of the running engine, for the connection check. */
    @Volatile var socksPort: Int? = null

    fun set(s: EngineStatus) {
        status.value = s
        if (s !is EngineStatus.Running) traffic.value = Traffic()
    }

    fun setTraffic(t: Traffic) {
        traffic.value = t
    }

    val isActive: Boolean get() = status.value.let { it is EngineStatus.Running || it is EngineStatus.Starting }
}
