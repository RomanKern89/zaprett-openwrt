package io.github.romankern89.zaprett.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import io.github.romankern89.zaprett.ZaprettApp

/**
 * Turns the bypass back on after a reboot or an app update when the user enabled "start on boot" and the
 * bypass was on. Only possible when the VPN permission was granted earlier (no dialog can be shown here).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val s = ZaprettApp.instance.settings.value
        val wanted = if (action == Intent.ACTION_BOOT_COMPLETED) s.startOnBoot && s.wantRunning else s.wantRunning
        if (!wanted) return
        if (VpnService.prepare(context) != null) return
        ZaprettApp.instance.log.add("auto start after ${action.substringAfterLast('.')}")
        runCatching { ZaprettVpnService.start(context) }
    }
}
