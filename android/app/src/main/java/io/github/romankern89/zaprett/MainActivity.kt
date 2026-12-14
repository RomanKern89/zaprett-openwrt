package io.github.romankern89.zaprett

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.romankern89.zaprett.ui.MainViewModel
import io.github.romankern89.zaprett.ui.components.ZMark
import io.github.romankern89.zaprett.ui.screens.AppsScreen
import io.github.romankern89.zaprett.ui.screens.HomeScreen
import io.github.romankern89.zaprett.ui.screens.ListsScreen
import io.github.romankern89.zaprett.ui.screens.LogScreen
import io.github.romankern89.zaprett.ui.screens.SettingsScreen
import io.github.romankern89.zaprett.ui.screens.StrategiesScreen
import io.github.romankern89.zaprett.ui.theme.BrandBlue
import io.github.romankern89.zaprett.ui.theme.BrandTeal
import io.github.romankern89.zaprett.ui.theme.ZaprettTheme
import io.github.romankern89.zaprett.vpn.EngineState
import io.github.romankern89.zaprett.vpn.EngineStatus
import io.github.romankern89.zaprett.vpn.FailReason

enum class Tab(val title: Int, val icon: ImageVector) {
    HOME(R.string.tab_home, Icons.Rounded.Home),
    STRATEGIES(R.string.tab_strategies, Icons.Rounded.Tune),
    LISTS(R.string.tab_lists, Icons.Rounded.Public),
    SETTINGS(R.string.tab_settings, Icons.Rounded.Settings),
}

enum class Sub(val title: Int) { APPS(R.string.apps_title), LOG(R.string.log_title) }

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (VpnService.prepare(this) == null) {
            vm.start()
        } else {
            EngineState.set(EngineStatus.Failed(FailReason.NO_PERMISSION, getString(R.string.fail_permission_detail)))
        }
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            ZaprettTheme {
                val settings by vm.settings.collectAsStateWithLifecycle()
                if (!settings.firstRunDone) {
                    Onboarding(onDone = {
                        vm.change(restart = false) { it.copy(firstRunDone = true) }
                        askNotifications()
                    })
                } else {
                    AppRoot(vm, onToggle = ::toggle)
                }
            }
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.recheckInstallPermission()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_TOGGLE) {
            intent.action = Intent.ACTION_MAIN
            toggle()
            return
        }
        if (intent?.getBooleanExtra(EXTRA_REQUEST_START, false) == true) {
            intent.removeExtra(EXTRA_REQUEST_START)
            if (!EngineState.isActive) requestStart()
        }
    }

    private fun toggle() {
        if (EngineState.isActive) vm.stop() else requestStart()
    }

    private fun requestStart() {
        askNotifications()
        val prepare = VpnService.prepare(this)
        if (prepare == null) vm.start() else vpnPermission.launch(prepare)
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        const val EXTRA_REQUEST_START = "request_start"
        const val ACTION_TOGGLE = "io.github.romankern89.zaprett.TOGGLE"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(vm: MainViewModel, onToggle: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var sub by rememberSaveable { mutableStateOf<Sub?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val engine by vm.engine.collectAsStateWithLifecycle()

    BackHandler(enabled = sub != null || tab != Tab.HOME) {
        if (sub != null) sub = null else tab = Tab.HOME
    }
    val failed = engine as? EngineStatus.Failed
    val failText = failed?.let { stringResource(R.string.fail_snackbar) }
    LaunchedEffect(failed) { if (failed != null && failed.reason != FailReason.REVOKED && failText != null) snackbar.showSnackbar(failText) }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(stringResource(sub?.title ?: if (tab == Tab.HOME) R.string.app_name else tab.title))
                },
                navigationIcon = {
                    if (sub != null) {
                        IconButton(onClick = { sub = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.action_back)) }
                    }
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            if (sub == null) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = { Icon(t.icon, null) },
                            label = { Text(stringResource(t.title)) },
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        AnimatedContent(targetState = sub to tab, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "screen") { (s, t) ->
            when (s) {
                Sub.APPS -> AppsScreen(vm, padding)
                Sub.LOG -> LogScreen(vm, padding)
                null -> when (t) {
                    Tab.HOME -> HomeScreen(
                        vm,
                        padding,
                        onToggle = onToggle,
                        openStrategies = { tab = Tab.STRATEGIES },
                        openLists = { tab = Tab.LISTS },
                        openSettings = { tab = Tab.SETTINGS },
                    )
                    Tab.STRATEGIES -> StrategiesScreen(vm, padding)
                    Tab.LISTS -> ListsScreen(vm, padding)
                    Tab.SETTINGS -> SettingsScreen(vm, padding, openApps = { sub = Sub.APPS }, openLog = { sub = Sub.LOG })
                }
            }
        }
    }
}

@Composable
private fun Onboarding(onDone: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(0) }
    val pages = listOf(
        R.string.onb1_title to R.string.onb1_text,
        R.string.onb2_title to R.string.onb2_text,
        R.string.onb3_title to R.string.onb3_text,
    )
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Spacer(Modifier.height(24.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(112.dp).clip(RoundedCornerShape(32.dp)).background(Brush.linearGradient(listOf(BrandTeal, BrandBlue))),
                    contentAlignment = Alignment.Center,
                ) { ZMark(Modifier.size(64.dp), Color.White) }
                Spacer(Modifier.height(32.dp))
                AnimatedContent(targetState = page, label = "onb") { p ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(pages[p].first), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(pages[p].second),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
                androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pages.indices.forEach { i ->
                        Box(
                            Modifier.size(width = if (i == page) 24.dp else 8.dp, height = 8.dp).clip(RoundedCornerShape(4.dp))
                                .background(if (i == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                                .clickable { page = i },
                        )
                    }
                }
            }
            Button(
                onClick = { if (page < pages.lastIndex) page++ else onDone() },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(if (page < pages.lastIndex) R.string.action_next else R.string.action_start)) }
        }
    }
}
