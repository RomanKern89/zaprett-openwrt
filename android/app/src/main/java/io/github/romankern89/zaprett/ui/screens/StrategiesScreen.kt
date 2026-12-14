package io.github.romankern89.zaprett.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.romankern89.zaprett.R
import io.github.romankern89.zaprett.ui.MainViewModel
import io.github.romankern89.zaprett.ui.components.IconBadge
import io.github.romankern89.zaprett.ui.components.SectionCard
import io.github.romankern89.zaprett.ui.components.SectionTitle
import io.github.romankern89.zaprett.ui.components.StatusPill
import io.github.romankern89.zaprett.ui.lang
import io.github.romankern89.zaprett.ui.theme.LocalStatusColors

@Composable
fun StrategiesScreen(vm: MainViewModel, padding: PaddingValues) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val ap by vm.autoPick.collectAsStateWithLifecycle()
    val status = LocalStatusColors.current
    val lang = lang()

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            SectionCard {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(Icons.Rounded.AutoAwesome, MaterialTheme.colorScheme.onSecondaryContainer, MaterialTheme.colorScheme.secondaryContainer)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.autopick_title), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.autopick_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    if (ap.running) {
                        LinearProgressIndicator(progress = { if (ap.total == 0) 0f else ap.done / ap.total.toFloat() }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        val cur = ap.current?.let { id -> if (id == "baseline") stringResource(R.string.autopick_baseline) else vm.strategies.firstOrNull { it.id == id }?.name(lang) } ?: ""
                        Text(stringResource(R.string.autopick_progress, ap.done, ap.total, cur), style = MaterialTheme.typography.bodyMedium)
                    }
                    ap.baseline?.let { Text(stringResource(R.string.autopick_baseline_result, it.ok, it.total), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (ap.finished) {
                        val best = ap.best?.let { id -> vm.strategies.firstOrNull { it.id == id } }
                        Spacer(Modifier.height(4.dp))
                        if (ap.noBlocking) {
                            // Every strategy "wins" when nothing is blocked; naming one would only invite a pointless switch.
                            Text(stringResource(R.string.autopick_no_blocking), fontWeight = FontWeight.SemiBold, color = status.on)
                        } else if (best != null) {
                            val r = ap.results[best.id]
                            Text(stringResource(R.string.autopick_best, best.name(lang), r?.ok ?: 0, r?.total ?: 0), fontWeight = FontWeight.SemiBold)
                            if (best.id == settings.strategyId) {
                                Text(stringResource(R.string.autopick_current_best), style = MaterialTheme.typography.bodyMedium, color = status.on)
                            }
                        } else {
                            Text(stringResource(R.string.autopick_none), color = status.warn)
                        }
                    }
                    ap.error?.let { Text(it, color = status.error) }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (ap.running) {
                            OutlinedButton(onClick = vm::stopAutoPick) { Text(stringResource(R.string.action_stop)) }
                        } else {
                            Button(onClick = vm::startAutoPick) { Text(stringResource(if (ap.finished) R.string.autopick_again else R.string.autopick_start)) }
                        }
                        if (ap.finished && ap.best != null && ap.best != settings.strategyId && !ap.noBlocking) {
                            Button(onClick = vm::applyBest) { Text(stringResource(R.string.autopick_apply)) }
                        }
                    }
                }
            }
        }
        item { SectionTitle(stringResource(R.string.strategies_all)) }
        items(vm.strategies, key = { it.id }) { st ->
            val selected = st.id == settings.strategyId
            val result = ap.results[st.id]
            SectionCard(
                modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = { vm.selectStrategy(st.id) }),
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(top = 2.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(st.name(lang), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            when {
                                ap.current == st.id -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                result != null -> StatusPill(
                                    "${result.ok}/${result.total}",
                                    when {
                                        result.total > 0 && result.ok == result.total -> status.on
                                        result.ok > 0 -> status.warn
                                        else -> status.error
                                    },
                                )
                            }
                        }
                        Text(st.description(lang), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Text(st.args.joinToString(" "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        }
    }
}
