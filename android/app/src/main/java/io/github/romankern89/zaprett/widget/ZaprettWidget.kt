package io.github.romankern89.zaprett.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.widget.RemoteViews
import io.github.romankern89.zaprett.MainActivity
import io.github.romankern89.zaprett.R
import io.github.romankern89.zaprett.ZaprettApp
import io.github.romankern89.zaprett.engine.Strategies
import io.github.romankern89.zaprett.vpn.EngineState
import io.github.romankern89.zaprett.vpn.EngineStatus
import io.github.romankern89.zaprett.vpn.ZaprettVpnService

/**
 * Home screen widget: one tap turns the bypass on or off. The tap action is chosen when the widget is
 * drawn: stop the service, start it, or open the app when the VPN permission is still needed (the
 * permission dialog needs an activity). The widget is redrawn on every state change.
 */
class ZaprettWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { draw(context, manager, it) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle) {
        draw(context, manager, id)
    }

    companion object {
        fun updateAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(context, ZaprettWidget::class.java)) }.getOrNull() ?: return
            ids.forEach { draw(context, manager, it) }
        }

        private fun draw(context: Context, manager: AppWidgetManager, id: Int) {
            val status = EngineState.flow.value
            val full = views(context, R.layout.widget_full, status)
            val small = views(context, R.layout.widget_small, status)
            val rv = if (Build.VERSION.SDK_INT >= 31) {
                RemoteViews(mapOf(SizeF(40f, 40f) to small, SizeF(150f, 40f) to full))
            } else {
                val minWidth = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180)
                if (minWidth < 140) small else full
            }
            runCatching { manager.updateAppWidget(id, rv) }
        }

        private fun views(context: Context, layout: Int, status: EngineStatus): RemoteViews {
            val rv = RemoteViews(context.packageName, layout)
            val on = status is EngineStatus.Running
            val busy = status == EngineStatus.Starting || status == EngineStatus.Stopping
            rv.setImageViewResource(
                R.id.widget_button,
                when {
                    on -> R.drawable.widget_power_on
                    busy -> R.drawable.widget_power_busy
                    else -> R.drawable.widget_power_off
                },
            )
            val stateText = context.getString(
                when (status) {
                    is EngineStatus.Running -> R.string.widget_on
                    EngineStatus.Starting -> R.string.status_starting
                    EngineStatus.Stopping -> R.string.status_stopping
                    is EngineStatus.Failed -> R.string.widget_failed
                    EngineStatus.Stopped -> R.string.widget_off
                },
            )
            rv.setContentDescription(R.id.widget_button, context.getString(if (on) R.string.action_turn_off else R.string.action_turn_on) + ". " + stateText)
            if (layout == R.layout.widget_full) {
                rv.setTextViewText(R.id.widget_state, stateText)
                val lang = context.getString(R.string.data_lang)
                val strategyId = (status as? EngineStatus.Running)?.strategyId ?: ZaprettApp.instance.settings.value.strategyId
                rv.setTextViewText(R.id.widget_detail, Strategies.byId(strategyId).name(lang))
            }
            // The whole widget is the switch: a tap anywhere toggles; the app opens from its own icon.
            val toggle = toggleIntent(context, status)
            rv.setOnClickPendingIntent(android.R.id.background, toggle)
            rv.setOnClickPendingIntent(R.id.widget_button, toggle)
            return rv
        }

        private fun toggleIntent(context: Context, status: EngineStatus): PendingIntent {
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val svc = Intent(context, ZaprettVpnService::class.java)
            return when {
                status is EngineStatus.Running || status == EngineStatus.Starting ->
                    PendingIntent.getService(context, 11, svc.setAction(ZaprettVpnService.ACTION_STOP), flags)
                VpnService.prepare(context) == null ->
                    PendingIntent.getForegroundService(context, 12, svc.setAction(ZaprettVpnService.ACTION_START), flags)
                else -> PendingIntent.getActivity(
                    context,
                    13,
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_REQUEST_START, true),
                    flags,
                )
            }
        }
    }
}
