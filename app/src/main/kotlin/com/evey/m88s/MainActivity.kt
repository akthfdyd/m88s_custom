package com.evey.m88s

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button as FilledButton
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Chat.load(this)
        val prefs = getSharedPreferences(GlassesService.PREFS, MODE_PRIVATE)
        // "연결 유지"가 켜져 있는데 서비스가 죽어 있으면 앱을 여는 순간 복구한다.
        if (prefs.getBoolean(GlassesService.WANTED, true) && hasBluetooth(this)) command(this, null)
        setContent {
            var theme by remember { mutableStateOf(prefs.getString(GlassesService.THEME, "system")!!) }
            val dark = when (theme) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
            val view = LocalView.current
            SideEffect {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            // 언어 변경은 액티비티를 다시 만들지 않고 화면이 읽는 리소스만 바꿔 끼운다.
            var lang by remember { mutableStateOf(Lang.code(this@MainActivity)) }
            val localized = remember(lang) {
                val res = Lang.wrap(this@MainActivity, lang).resources
                object : ContextWrapper(this@MainActivity) { override fun getResources() = res }
            }
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides localized.resources.configuration,
            ) {
                MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                    Surface(Modifier.fillMaxSize()) {
                        var screen by rememberSaveable { mutableStateOf("main") }
                        if (screen == "chat") {
                            BackHandler { screen = "main" }
                            ChatScreen(onBack = { screen = "main" })
                        } else if (screen == "log") {
                            BackHandler { screen = "main" }
                            LogScreen(onBack = { screen = "main" })
                        } else if (screen == "settings") {
                            BackHandler { screen = "main" }
                            SettingsScreen(
                                theme = theme,
                                lang = lang,
                                onTheme = {
                                    theme = it
                                    prefs.edit().putString(GlassesService.THEME, it).apply()
                                },
                                onLang = {
                                    lang = it
                                    prefs.edit().putString(GlassesService.LANG, it).apply()
                                    // 알림 문구도 바꾼다.
                                    if (Glasses.connected || Glasses.searching) command(this@MainActivity, null)
                                },
                                onBack = { screen = "main" },
                            )
                        } else {
                            MainScreen(
                                onSettings = { screen = "settings" },
                                onLog = { screen = "log" },
                                onChat = { screen = "chat" },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun hasBluetooth(context: Context) =
    context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

private fun command(context: Context, action: String?) {
    context.startForegroundService(Intent(context, GlassesService::class.java).setAction(action))
}

@Composable
private fun MainScreen(onSettings: () -> Unit, onLog: () -> Unit, onChat: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(GlassesService.PREFS, Context.MODE_PRIVATE) }
    var permitted by remember { mutableStateOf(hasBluetooth(context)) }
    var wanted by remember { mutableStateOf(prefs.getBoolean(GlassesService.WANTED, true)) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = hasBluetooth(context)
        if (permitted && wanted) command(context, null)
    }

    Screen {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("M88S", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = onLog) {
                Icon(painterResource(R.drawable.ic_log), contentDescription = stringResource(R.string.log_title))
            }
            IconButton(onClick = onChat) {
                Icon(painterResource(R.drawable.ic_chat), contentDescription = stringResource(R.string.chat_title))
            }
            IconButton(onClick = onSettings) {
                Icon(painterResource(R.drawable.ic_settings), contentDescription = stringResource(R.string.settings_title))
            }
        }

        Section {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            Glasses.connected -> stringResource(R.string.status_connected)
                            Glasses.searching -> stringResource(R.string.status_connecting)
                            else -> stringResource(R.string.status_off)
                        },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    listOfNotNull(
                        Glasses.battery?.let {
                            stringResource(R.string.glass_battery, it) +
                                if (Glasses.charging) stringResource(R.string.charging) else ""
                        },
                        Glasses.mediaCount?.let { stringResource(R.string.media_count, it) },
                        Glasses.firmware?.let { stringResource(R.string.firmware, it) },
                    ).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
                Switch(
                    checked = wanted,
                    enabled = permitted,
                    onCheckedChange = { on ->
                        wanted = on
                        prefs.edit().putBoolean(GlassesService.WANTED, on).apply()
                        if (on) command(context, null)
                        else context.stopService(Intent(context, GlassesService::class.java))
                    },
                )
            }
            if (Glasses.connected) VolumeSlider()
            Text(stringResource(R.string.keep_hint), style = MaterialTheme.typography.bodySmall)
            if (!permitted) {
                Text(stringResource(R.string.bt_need), style = MaterialTheme.typography.bodySmall)
                FilledButton(onClick = {
                    permissions.launch(
                        arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS))
                }) { Text(stringResource(R.string.bt_allow)) }
            } else if (wanted && !Glasses.connected) {
                OutlinedButton(onClick = { command(context, GlassesService.RECONNECT) }) { Text(stringResource(R.string.retry_now)) }
            }
        }

        Section(stringResource(R.string.capture_title)) {
            val connected = Glasses.connected
            FilledButton(
                onClick = { command(context, GlassesService.PHOTO) },
                enabled = connected, modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(if (Glasses.takingPhoto) R.string.taking_photo else R.string.action_photo)) }
            FilledButton(
                onClick = { command(context, GlassesService.RECORD) },
                enabled = connected, modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(if (Glasses.recordingAudio) R.string.record_stop else R.string.record_start)) }
            FilledButton(
                onClick = { command(context, GlassesService.VIDEO) },
                enabled = connected, modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(if (Glasses.recordingVideo) R.string.video_stop else R.string.video_start)) }
            val progress = Glasses.importProgress
            OutlinedButton(
                onClick = { command(context, GlassesService.IMPORT) },
                enabled = progress != null || (connected && Glasses.aiMode == null),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (progress == null) stringResource(R.string.import_files)
                    else stringResource(R.string.importing, progress))
            }
            Text(stringResource(R.string.import_note), style = MaterialTheme.typography.bodySmall)
        }

        if (AiSettings(context).hasKey) AiCard()

        Button.entries.forEach { ButtonCard(it) }

        Section(stringResource(R.string.tips_title)) {
            Text(
                stringResource(R.string.tips_body),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }) { Text(stringResource(R.string.battery_opt)) }
        }
    }
}

@Composable
private fun LogScreen(onBack: () -> Unit) {
    Screen {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(
                stringResource(R.string.log_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        Section {
            Glasses.log.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (Glasses.log.isEmpty()) Text(stringResource(R.string.none), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ButtonCard(button: Button) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(GlassesService.PREFS, Context.MODE_PRIVATE) }
    val actions = button.actions(AiSettings(context).hasKey)
    var selected by remember {
        val saved = prefs.getString(button.name, null)
        mutableStateOf(button.assigned(saved, AiSettings(context).hasKey))
    }
    var open by remember { mutableStateOf(false) }

    Section(stringResource(button.title)) {
        Text(stringResource(button.note), style = MaterialTheme.typography.bodySmall)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(selected.label), Modifier.weight(1f))
                Text("▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                actions.forEach { action ->
                    DropdownMenuItem(
                        text = { Text(stringResource(action.label)) },
                        onClick = {
                            selected = action
                            open = false
                            prefs.edit().putString(button.name, action.name).apply()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    theme: String,
    lang: String,
    onTheme: (String) -> Unit,
    onLang: (String) -> Unit,
    onBack: () -> Unit,
) {
    Screen {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text(stringResource(R.string.back)) }
            Text(
                stringResource(R.string.settings_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        Section(stringResource(R.string.theme_title)) {
            listOf(
                "system" to R.string.theme_system,
                "light" to R.string.theme_light,
                "dark" to R.string.theme_dark,
            ).forEach { (code, label) ->
                OptionRow(theme == code, stringResource(label)) { onTheme(code) }
            }
        }
        Section(stringResource(R.string.language_title)) {
            Lang.supported.forEach { (code, name) -> OptionRow(lang == code, name) { onLang(code) } }
        }
        GeminiSection()
    }
}

@Composable
fun OptionRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, Modifier.padding(start = 4.dp))
    }
}

@Composable
private fun Screen(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
fun Section(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            content()
        }
    }
}
