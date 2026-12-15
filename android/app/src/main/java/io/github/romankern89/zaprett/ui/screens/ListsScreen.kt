package io.github.romankern89.zaprett.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.romankern89.zaprett.R
import io.github.romankern89.zaprett.data.DomainList
import io.github.romankern89.zaprett.engine.ListMode
import io.github.romankern89.zaprett.ui.MainViewModel
import io.github.romankern89.zaprett.ui.components.ListRow
import io.github.romankern89.zaprett.ui.components.SectionCard
import io.github.romankern89.zaprett.ui.components.SectionTitle
import io.github.romankern89.zaprett.ui.components.StatusPill
import io.github.romankern89.zaprett.ui.lang
import io.github.romankern89.zaprett.ui.theme.LocalStatusColors

@Composable
fun ListsScreen(vm: MainViewModel, padding: PaddingValues) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val status = LocalStatusColors.current
    val lang = lang()
    var editor by rememberSaveable { mutableStateOf<String?>(null) }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            SectionCard {
                Column {
                    Text(stringResource(R.string.mode_title), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.padding(4.dp))
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        val modes = listOf(ListMode.SERVICES to R.string.mode_services, ListMode.ALL to R.string.mode_all)
                        modes.forEachIndexed { i, (m, label) ->
                            SegmentedButton(
                                selected = settings.listMode == m,
                                onClick = { vm.setListMode(m) },
                                shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                            ) { Text(stringResource(label)) }
                        }
                    }
                    Spacer(Modifier.padding(4.dp))
                    Text(
                        stringResource(if (settings.listMode == ListMode.SERVICES) R.string.mode_services_hint else R.string.mode_all_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (settings.listMode == ListMode.SERVICES) {
            item { SectionTitle(stringResource(R.string.services_title)) }
            items(vm.services, key = { it.id }) { s ->
                val on = s.id in settings.services
                SectionCard(Modifier.toggleable(value = on, role = Role.Switch, onValueChange = { vm.toggleService(s.id, it) })) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(s.name(lang), style = MaterialTheme.typography.titleMedium)
                                if (s.works != "yes") {
                                    Spacer(Modifier.width(8.dp))
                                    StatusPill(stringResource(R.string.works_partial), status.warn)
                                }
                            }
                            Text(
                                // The catalog text describes the router, where the Telegram app is not covered.
                                if (s.id == "telegram") stringResource(R.string.telegram_sites_note) else s.description(lang),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = on, onCheckedChange = null)
                    }
                }
            }
            item {
                val n = DomainList.parse(settings.userDomains).size
                SectionCard(onClick = { editor = "include" }) {
                    ListRow(Icons.Rounded.EditNote, stringResource(R.string.user_domains_title), stringResource(R.string.user_domains_count, n)) {
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                    }
                }
            }
        }
        item { SectionTitle(stringResource(R.string.excludes_section)) }
        item {
            val n = DomainList.parse(settings.userExcludes).size
            SectionCard(onClick = { editor = "exclude" }) {
                ListRow(Icons.Rounded.Block, stringResource(R.string.user_excludes_title), stringResource(R.string.user_excludes_hint, n)) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                }
            }
        }
    }

    editor?.let { which ->
        val include = which == "include"
        DomainEditor(
            title = stringResource(if (include) R.string.user_domains_title else R.string.user_excludes_title),
            initial = if (include) settings.userDomains else settings.userExcludes,
            onDismiss = { editor = null },
            onSave = {
                if (include) vm.saveUserDomains(it) else vm.saveUserExcludes(it)
                editor = null
            },
        )
    }
}

@Composable
private fun DomainEditor(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val parsed = DomainList.parse(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(stringResource(R.string.domains_editor_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.padding(4.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp),
                    placeholder = { Text("example.com\nvideo.example.org") },
                    supportingText = { Text(stringResource(R.string.domains_valid_count, parsed.size)) },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
