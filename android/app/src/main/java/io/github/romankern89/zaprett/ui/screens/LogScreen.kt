package io.github.romankern89.zaprett.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.romankern89.zaprett.R
import io.github.romankern89.zaprett.ui.MainViewModel
import kotlinx.coroutines.delay

@Composable
fun LogScreen(vm: MainViewModel, padding: PaddingValues) {
    val ctx = LocalContext.current
    var lines by remember { mutableStateOf(vm.log.all()) }
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        while (true) {
            val now = vm.log.all()
            if (now != lines) lines = now
            delay(1000)
        }
    }
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) listState.scrollToItem(lines.size - 1) }

    Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = {
                val text = "zaprett ${vm.currentVersion}\n" + lines.joinToString("\n")
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                ctx.startActivity(Intent.createChooser(send, null))
            }) { Text(stringResource(R.string.log_share)) }
            OutlinedButton(onClick = {
                vm.log.clear()
                lines = emptyList()
            }) { Text(stringResource(R.string.log_clear)) }
        }
        if (lines.isEmpty()) {
            Text(stringResource(R.string.log_empty), modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SelectionContainer {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = padding.calculateBottomPadding() + 16.dp),
            ) {
                items(lines) { l -> Text(l, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp) }
            }
        }
    }
}
