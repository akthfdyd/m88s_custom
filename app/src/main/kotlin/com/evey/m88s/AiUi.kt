package com.evey.m88s

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

/** 메인 화면의 AI 카드. 키가 있을 때만 보인다. */
@Composable
fun AiCard() {
    val context = LocalContext.current
    val service = { action: String -> Intent(context, GlassesService::class.java).setAction(action) }
    Section(stringResource(R.string.ai_title)) {
        listOf(
            Triple(AiMode.VISION, R.string.vision_start, R.string.vision_stop),
            Triple(AiMode.LIVE, R.string.live_start, R.string.live_stop),
            Triple(AiMode.TRANSLATE, R.string.translate_start, R.string.translate_stop),
            Triple(AiMode.INTERPRET, R.string.interpret_start, R.string.interpret_stop),
            Triple(AiMode.DUPLEX, R.string.duplex_start, R.string.duplex_stop),
            Triple(AiMode.MEMO, R.string.memo_start, R.string.memo_stop),
        ).forEach { (mode, start, stop) ->
            val running = Glasses.aiMode == mode
            Button(
                onClick = {
                    context.startForegroundService(
                        if (running) service(GlassesService.AI_END)
                        else service(GlassesService.AI_START).putExtra(GlassesService.EXTRA_MODE, mode.name))
                },
                enabled = Glasses.connected,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val label = when {
                    !running -> start
                    mode != AiMode.VISION -> stop
                    else -> when (Glasses.vision) {
                        VisionStage.SHOOTING -> R.string.taking_photo
                        VisionStage.LISTENING -> stop
                        VisionStage.WAITING -> R.string.vision_waiting
                        VisionStage.ANSWERING -> R.string.vision_answering
                    }
                }
                Text(stringResource(label))
            }
            if (running && mode == AiMode.LIVE && AiSettings(context).photoInterval < 0) {
                OutlinedButton(
                    onClick = { context.startForegroundService(service(GlassesService.LIVE_PHOTO)) },
                    enabled = !Glasses.sendingPhoto,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(if (Glasses.sendingPhoto) R.string.live_photo_sending else R.string.live_photo)) }
            }
        }
        if (Glasses.memo.isNotEmpty()) {
            Text(Glasses.memo, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Glasses.memo)
                context.startActivity(Intent.createChooser(send, null))
            }) { Text(stringResource(R.string.share)) }
        }
    }
}

/** 설정 화면의 Gemini 항목. */
@Composable
fun GeminiSection() {
    val context = LocalContext.current
    val settings = remember { AiSettings(context) }
    var saved by remember { mutableStateOf(settings.hasKey) }
    var input by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf(settings.models) }
    fun load(key: String, done: (Result<ModelList>) -> Unit) =
        GeminiHttp.models(key, Handler(Looper.getMainLooper())) { result ->
            result.onSuccess {
                settings.models = it
                models = it
            }
            done(result)
        }
    // 설정을 열 때마다 모델 목록을 새로 받는다. 실패하면 지난 목록을 그대로 쓴다.
    LaunchedEffect(Unit) { if (settings.hasKey) load(settings.key) {} }
    // 유효한 키만 저장한다. 그래야 AI 기능이 나타난다.
    fun verifyAndSave(key: String) {
        error = null
        if (!AiSettings.isKeyText(key)) {
            error = context.getString(R.string.gemini_bad_text)
            return
        }
        checking = true
        load(key) { result ->
            checking = false
            result.onSuccess {
                settings.key = key
                saved = true
                input = ""
            }.onFailure { error = it.message }
        }
    }

    Section("Gemini") {
        Text(stringResource(R.string.gemini_note), style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text(stringResource(if (saved) R.string.gemini_key_saved else R.string.gemini_key)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !checking && input.isNotBlank(), onClick = { verifyAndSave(input.trim()) }) {
                Text(stringResource(if (checking) R.string.gemini_checking else R.string.save))
            }
            if (saved) OutlinedButton(onClick = {
                settings.key = ""
                saved = false
                error = null
            }) { Text(stringResource(R.string.delete)) }
        }
        error?.let {
            Text(stringResource(R.string.gemini_failed, it), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        if (saved) {
            val own = models
            key(own) {
                Choice(R.string.model_vision, own.chat.map { it to it }, settings.chatModel) { settings.chatModel = it }
                Choice(R.string.model_live, own.live.map { it to it }, settings.liveModel) { settings.liveModel = it }
                Choice(R.string.model_translate, own.translate.map { it to it }, settings.translateModel) {
                    settings.translateModel = it
                }
            }
            Choice(R.string.my_language, AiSettings.languages, settings.myLanguage) { settings.myLanguage = it }
            Choice(R.string.their_language, AiSettings.languages, settings.theirLanguage) { settings.theirLanguage = it }
            val female = stringResource(R.string.voice_female)
            val male = stringResource(R.string.voice_male)
            Choice(
                R.string.translate_voice,
                AiSettings.voices.mapIndexed { i, name -> name to "$name (${if (i < 4) female else male})" } +
                    (AiSettings.SPEAKER_VOICE to stringResource(R.string.voice_speaker)),
                settings.voiceChoice,
            ) { settings.voiceChoice = it }
            FullPhotoSwitch(settings)
            PhoneMicSwitch(settings)
            IntervalChoice(settings)
            VoicePhotoSwitch(settings)
            SearchSwitch(settings)
        }
    }
}

@Composable
private fun Choice(title: Int, options: List<Pair<String, String>>, initial: String, onPick: (String) -> Unit) {
    var selected by remember { mutableStateOf(initial) }
    var open by remember { mutableStateOf(false) }
    Text(stringResource(title), style = MaterialTheme.typography.labelMedium)
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(options.firstOrNull { it.first == selected }?.second ?: selected, Modifier.weight(1f))
            Text("▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (code, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    selected = code
                    open = false
                    onPick(code)
                })
            }
        }
    }
}

@Composable
private fun FullPhotoSwitch(settings: AiSettings) {
    var on by remember { mutableStateOf(settings.fullPhoto) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.full_photo), Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = {
            on = it
            settings.fullPhoto = it
        })
    }
    Text(stringResource(R.string.full_photo_note), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun VoicePhotoSwitch(settings: AiSettings) {
    var on by remember { mutableStateOf(settings.voicePhoto) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.voice_photo), Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = {
            on = it
            settings.voicePhoto = it
        })
    }
    Text(stringResource(R.string.voice_photo_note), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun SearchSwitch(settings: AiSettings) {
    var on by remember { mutableStateOf(settings.webSearch) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.web_search), Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = {
            on = it
            settings.webSearch = it
        })
    }
    Text(stringResource(R.string.web_search_note), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun PhoneMicSwitch(settings: AiSettings) {
    val context = LocalContext.current
    fun granted() =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    var on by remember { mutableStateOf(settings.phoneMic && granted()) }
    fun apply(value: Boolean) {
        on = value
        settings.phoneMic = value
        // 화면에 있는 지금, 서비스가 마이크 사용 자격을 얻도록 알린다.
        if (Glasses.connected) context.startForegroundService(Intent(context, GlassesService::class.java))
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { apply(it) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.phone_mic), Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = {
            if (it && !granted()) permission.launch(Manifest.permission.RECORD_AUDIO) else apply(it)
        })
    }
    Text(stringResource(R.string.phone_mic_note), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun IntervalChoice(settings: AiSettings) {
    var selected by remember { mutableStateOf(settings.photoInterval) }
    Text(stringResource(R.string.photo_interval), style = MaterialTheme.typography.labelMedium)
    Text(stringResource(R.string.live_press_note), style = MaterialTheme.typography.bodySmall)
    listOf(
        -1 to R.string.interval_none, 0 to R.string.interval_continuous,
        10 to R.string.interval_10, 30 to R.string.interval_30,
    ).forEach { (seconds, label) ->
        OptionRow(selected == seconds, stringResource(label)) {
            selected = seconds
            settings.photoInterval = seconds
        }
    }
}

