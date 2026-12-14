package io.github.romankern89.zaprett.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.romankern89.zaprett.MainActivity
import io.github.romankern89.zaprett.R

/** Quick Settings tile: turns the bypass on and off without opening the app. */
class ToggleTileService : TileService() {
    override fun onStartListening() {
        refresh()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (EngineState.isActive) {
            ZaprettVpnService.stop(this)
        } else if (VpnService.prepare(this) == null) {
            ZaprettVpnService.start(this)
        } else {
            // The VPN permission dialog needs an activity.
            val intent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_REQUEST_START, true)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
        refresh(optimisticOn = !EngineState.isActive)
    }

    private fun refresh(optimisticOn: Boolean? = null) {
        val tile = qsTile ?: return
        val on = optimisticOn ?: EngineState.isActive
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(if (on) R.string.tile_on else R.string.tile_off)
        }
        tile.updateTile()
    }
}
