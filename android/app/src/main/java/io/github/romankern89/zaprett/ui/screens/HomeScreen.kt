package io.github.romankern89.zaprett.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.romankern89.zaprett.R
import io.github.romankern89.zaprett.telegram.TelegramProbe
import io.github.romankern89.zaprett.engine.ListMode
import io.github.romankern89.zaprett.engine.Strategies
import io.github.romankern89.zaprett.ui.CheckState
import io.github.romankern89.zaprett.ui.MainViewModel
import io.github.romankern89.zaprett.ui.UpdateState
import io.github.romankern89.zaprett.ui.components.IconBadge
import io.github.romankern89.zaprett.ui.components.PowerButton
import io.github.romankern89.zaprett.ui.components.PowerState
import io.github.romankern89.zaprett.ui.components.SectionCard
import io.github.romankern89.zaprett.ui.components.StatusPill
import io.github.romankern89.zaprett.ui.lang
import io.github.romankern89.zaprett.ui.theme.LocalStatusColors
import io.github.romankern89.zaprett.vpn.EngineStatus
import io.github.romankern89.zaprett.vpn.FailReason
import io.github.romankern89.zaprett.vpn.ZaprettVpnService
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    vm: MainViewModel,
    padding: PaddingValues,
    onToggle: () -> Unit,
    openStrategies: () -> Unit,
    openLists: () -> Unit,
    openSettings: () -> Unit,
) {
    val engine by vm.engine.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val traffic by vm.traffic.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val check by vm.check.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val status = LocalStatusColors.current
    val lang = lang()

    val power = when (engine) {
        is EngineStatus.Running -> PowerState.ON
        EngineStatus.Starting, EngineStatus.Stopping -> PowerState.STARTING
        is EngineStatus.Failed -> PowerState.ERROR
        EngineStatus.Stopped -> PowerState.OFF
    }
    val (headline, pillColor) = when (val e = engine) {
        is EngineStatus.Running -> stringResource(R.string.status_on) to status.on
        EngineStatus.Starting -> stringResource(R.string.status_starting) to MaterialTheme.colorScheme.primary
        EngineStatus.Stopping -> stringResource(R.string.status_stopping) to status.off
        is EngineStatus.Failed -> stringResource(
            when (e.reason) {
                FailReason.NO_PERMISSION -> R.string.fail_permission
                FailReason.ENGINE -> R.string.fail_engine
                FailReason.TUNNEL -> R.string.fail_tunnel
                FailReason.REVOKED -> R.string.fail_revoked
            },
        ) to status.error
        EngineStatus.Stopped -> stringResource(R.string.status_off) to status.off
    }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(engine) {
        while (engine is EngineStatus.Running) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(padding)
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        StatusPill(headline, pillColor)
        PowerButton(
            state = power,
            label = stringResource(if (power == PowerState.ON) R.string.action_turn_off else R.string.action_turn_on),
            stateLabel = headline,
            onClick = onToggle,
        )
        val sub = when (val e = engine) {
            is EngineStatus.Running -> stringResource(R.string.home_running_for, formatDuration((now - e.since) / 1000))
            is EngineStatus.Failed -> e.detail.take(160)
            EngineStatus.Stopped -> stringResource(R.string.home_tap_to_start)
            else -> ""
        }
        Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)

        AnimatedVisibility(engine is EngineStatus.Running) {
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TrafficValue(Icons.Rounded.ArrowDownward, stringResource(R.string.traffic_down), stringResource(R.string.rate_per_second, ZaprettVpnService.formatBytes(ctx, traffic.rxRate)), ZaprettVpnService.formatBytes(ctx, traffic.rxBytes))
                    TrafficValue(Icons.Rounded.ArrowUpward, stringResource(R.string.traffic_up), stringResource(R.string.rate_per_second, ZaprettVpnService.formatBytes(ctx, traffic.txRate)), ZaprettVpnService.formatBytes(ctx, traffic.txBytes))
                }
            }
        }

        if (update is UpdateState.Available) {
            val u = update as UpdateState.Available
            SectionCard(onClick = openSettings) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(Icons.Rounded.Update, MaterialTheme.colorScheme.onSecondaryContainer, MaterialTheme.colorScheme.secondaryContainer)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.update_available_title, u.info.version.toString()), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.update_available_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                }
            }
        }

        val strategy = Strategies.byId(settings.strategyId)
        SectionCard(onClick = openStrategies) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Rounded.Tune, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.home_strategy), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(strategy.name(lang), style = MaterialTheme.typography.titleMedium)
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
            }
        }

        SectionCard(onClick = openLists) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(Icons.Rounded.Public, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.home_sites), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            if (settings.listMode == ListMode.ALL) stringResource(R.string.mode_all_title) else stringResource(R.string.home_services_count, settings.services.size),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                }
                if (settings.listMode == ListMode.SERVICES && settings.services.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        vm.services.filter { it.id in settings.services }.forEach { s ->
                            AssistChip(onClick = openLists, label = { Text(s.name(lang)) })
                        }
                    }
                }
            }
        }

        SectionCard {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBadge(Icons.Rounded.NetworkCheck, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.check_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(if (engine is EngineStatus.Running) R.string.check_hint_on else R.string.check_hint_off),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                when (val c = check) {
                    CheckState.Running -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.check_running))
                    }
                    is CheckState.Done -> {
                        Text(
                            stringResource(if (c.viaBypass) R.string.check_result_bypass else R.string.check_result_direct, c.result.ok, c.result.total),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(6.dp))
                        c.result.services.forEach { r ->
                            val svc = vm.services.firstOrNull { it.id == r.serviceId }
                            val good = r.ok == r.total
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
                                Icon(
                                    if (good) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    null,
                                    tint = if (good) status.on else if (r.ok > 0) status.warn else status.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("${svc?.name(lang) ?: stringResource(R.string.check_telegram_app)}: ${r.ok}/${r.total}", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (c.viaBypass && settings.telegramBridge && c.result.services.any(TelegramProbe::onlyMediaBlocked)) {
                            Text(
                                stringResource(R.string.check_telegram_media),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    is CheckState.Error -> Text(c.message, color = status.error, style = MaterialTheme.typography.bodyMedium)
                    CheckState.Idle -> Unit
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::runCheck, enabled = check != CheckState.Running) { Text(stringResource(R.string.check_run)) }
                    if (check is CheckState.Done && (check as CheckState.Done).result.ok < (check as CheckState.Done).result.total) {
                        FilledTonalButton(onClick = openStrategies) { Text(stringResource(R.string.autopick_open)) }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun TrafficValue(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, rate: String, total: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(rate, style = MaterialTheme.typography.titleLarge)
        Text(total, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

fun formatDuration(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
