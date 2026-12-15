package io.github.romankern89.zaprett.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import android.provider.Settings as SysSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.romankern89.zaprett.BuildConfig
import io.github.romankern89.zaprett.R
import io.github.romankern89.zaprett.data.AppsMode
import io.github.romankern89.zaprett.data.DomainList
import io.github.romankern89.zaprett.ui.MainViewModel
import io.github.romankern89.zaprett.ui.UpdateState
import io.github.romankern89.zaprett.ui.components.ListRow
import io.github.romankern89.zaprett.ui.components.SectionCard
import io.github.romankern89.zaprett.ui.components.SectionTitle
import io.github.romankern89.zaprett.ui.theme.LocalStatusColors

@Composable
fun SettingsScreen(vm: MainViewModel, padding: PaddingValues, openApps: () -> Unit, openLog: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val status = LocalStatusColors.current
    val workerGuide = stringResource(R.string.worker_guide_url)
    var editWorker by rememberSaveable { mutableStateOf(false) }

    fun open(intent: Intent) {
        try {
            ctx.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
        }
    }

    if (editWorker) {
        WorkerDialog(
            current = settings.telegramWorker,
            save = { if (vm.saveTelegramWorker(it)) editWorker = false },
            openGuide = { open(Intent(Intent.ACTION_VIEW, workerGuide.toUri())) },
            close = { editWorker = false },
        )
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ---- update ----
        item { SectionTitle(stringResource(R.string.settings_update)) }
        item {
            SectionCard {
                Column {
                    ListRow(Icons.Rounded.SystemUpdate, stringResource(R.string.update_title), stringResource(R.string.update_current, vm.currentVersion))
                    Spacer(Modifier.height(10.dp))
                    when (val u = update) {
                        UpdateState.Idle -> Unit
                        UpdateState.Checking -> Row {
                            CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.update_checking))
                        }
                        UpdateState.UpToDate -> Text(stringResource(R.string.update_up_to_date), color = status.on)
                        is UpdateState.Available -> {
                            Text(stringResource(R.string.update_available_title, u.info.version.toString()), style = MaterialTheme.typography.titleSmall)
                            if (u.info.notes.isNotBlank()) {
                                Text(u.info.notes.take(800), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        is UpdateState.Downloading -> {
                            Text(stringResource(R.string.update_downloading, u.info.version.toString()))
                            Spacer(Modifier.height(6.dp))
                            if (u.total > 0) {
                                LinearProgressIndicator(progress = { (u.done.toFloat() / u.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                        }
                        is UpdateState.ReadyToInstall -> Text(stringResource(R.string.update_ready, u.info.version.toString()), color = status.on)
                        is UpdateState.NeedsPermission -> Text(stringResource(R.string.update_need_permission))
                        is UpdateState.Error -> Text(stringResource(R.string.update_error, u.message), color = status.error)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when (val u = update) {
                            is UpdateState.Available -> Button(onClick = { vm.downloadUpdate(u.info) }) { Text(stringResource(R.string.update_download)) }
                            is UpdateState.ReadyToInstall -> Button(onClick = { vm.install(u.info, u.apk) }) { Text(stringResource(R.string.update_install)) }
                            is UpdateState.NeedsPermission -> Button(onClick = {
                                open(Intent(SysSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${ctx.packageName}".toUri()))
                            }) { Text(stringResource(R.string.update_allow)) }
                            is UpdateState.Downloading, UpdateState.Checking -> Unit
                            else -> FilledTonalButton(onClick = { vm.checkUpdate() }) { Text(stringResource(R.string.update_check)) }
                        }
                    }
                }
            }
        }
        item {
            ToggleCard(Icons.Rounded.SystemUpdate, stringResource(R.string.update_auto), stringResource(R.string.update_auto_hint), settings.checkUpdates) { on ->
                vm.change(restart = false) { it.copy(checkUpdates = on) }
            }
        }

        // ---- connection ----
        item { SectionTitle(stringResource(R.string.settings_connection)) }
        item {
            ToggleCard(Icons.Rounded.Speed, stringResource(R.string.quic_title), stringResource(R.string.quic_hint), settings.blockQuic) { on ->
                vm.change { it.copy(blockQuic = on) }
            }
        }
        item {
            ToggleCard(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.telegram_title), stringResource(R.string.telegram_hint), settings.telegramBridge) { on ->
                vm.change { it.copy(telegramBridge = on) }
            }
        }
        if (settings.telegramBridge) {
            item {
                SectionCard(onClick = { editWorker = true }) {
                    ListRow(
                        Icons.Rounded.Cloud,
                        stringResource(R.string.worker_title),
                        settings.telegramWorker.ifEmpty { stringResource(R.string.worker_hint) },
                    ) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) }
                }
            }
        }
        item {
            ToggleCard(Icons.Rounded.Dns, stringResource(R.string.dns_title), stringResource(R.string.dns_hint), settings.secureDns) { on ->
                vm.change { it.copy(secureDns = on) }
            }
        }
        item {
            val n = settings.apps.size
            SectionCard(onClick = openApps) {
                ListRow(
                    Icons.Rounded.Apps,
                    stringResource(R.string.apps_title),
                    when {
                        settings.appsMode == AppsMode.ALL_EXCEPT && n == 0 -> stringResource(R.string.apps_summary_all)
                        settings.appsMode == AppsMode.ALL_EXCEPT -> stringResource(R.string.apps_summary_except, n)
                        else -> stringResource(R.string.apps_summary_only, n)
                    },
                ) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) }
            }
        }
        item {
            ToggleCard(Icons.Rounded.PowerSettingsNew, stringResource(R.string.boot_title), stringResource(R.string.boot_hint), settings.startOnBoot) { on ->
                vm.change(restart = false) { it.copy(startOnBoot = on) }
            }
        }
        item {
            SectionCard(onClick = { open(Intent(SysSettings.ACTION_VPN_SETTINGS)) }) {
                ListRow(Icons.Rounded.VpnKey, stringResource(R.string.always_on_title), stringResource(R.string.always_on_hint)) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                }
            }
        }

        // ---- diagnostics ----
        item { SectionTitle(stringResource(R.string.settings_diagnostics)) }
        item {
            ToggleCard(Icons.Rounded.BugReport, stringResource(R.string.debug_title), stringResource(R.string.debug_hint), settings.debugLog) { on ->
                vm.change { it.copy(debugLog = on) }
            }
        }
        item {
            SectionCard(onClick = openLog) {
                ListRow(Icons.AutoMirrored.Rounded.ReceiptLong, stringResource(R.string.log_title), stringResource(R.string.log_hint)) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null)
                }
            }
        }

        // ---- about ----
        item { SectionTitle(stringResource(R.string.settings_about)) }
        item {
            SectionCard {
                Column {
                    ListRow(Icons.Rounded.Info, stringResource(R.string.app_name) + " " + vm.currentVersion, stringResource(R.string.about_text))
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { open(Intent(Intent.ACTION_VIEW, "https://github.com/${BuildConfig.UPDATE_REPO}".toUri())) }) {
                            Text(stringResource(R.string.about_github))
                        }
                        OutlinedButton(onClick = { open(Intent(Intent.ACTION_VIEW, "https://github.com/${BuildConfig.UPDATE_REPO}/issues".toUri())) }) {
                            Text(stringResource(R.string.about_report))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row {
                        Icon(Icons.Rounded.Shield, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp).width(16.dp).height(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.about_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(stringResource(R.string.about_licenses), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

@Composable
private fun WorkerDialog(current: String, save: (String) -> Unit, openGuide: () -> Unit, close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(current) }
    val valid = text.isBlank() || DomainList.parse(text).isNotEmpty()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.worker_title)) },
        text = {
            Column {
                Text(stringResource(R.string.worker_text), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = openGuide) { Text(stringResource(R.string.worker_guide)) }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = !valid,
                    label = { Text(stringResource(R.string.worker_field)) },
                    supportingText = { Text(stringResource(if (valid) R.string.worker_example else R.string.worker_invalid)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                )
            }
        },
        confirmButton = { TextButton(onClick = { save(text) }, enabled = valid) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
fun ToggleCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    SectionCard(Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onChange)) {
        ListRow(icon, title, subtitle) {
            Spacer(Modifier.width(8.dp))
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}
