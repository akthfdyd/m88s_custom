package com.evey.m88s

import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** 안경 음량. 블루투스 절대 음량으로 폰의 미디어 음량과 연동된다. */
@Composable
fun VolumeSlider() {
    val context = LocalContext.current
    val audio = remember { context.getSystemService(AudioManager::class.java) }
    val max = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
    var volume by remember { mutableStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    var bluetooth by remember { mutableStateOf(false) }
    // 안경 버튼으로 바꾼 값도 따라간다.
    LaunchedEffect(Unit) {
        while (true) {
            bluetooth = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            delay(500)
        }
    }
    // 블루투스 출력이 없으면 폰 음량이 바뀌므로 막는다.
    if (!bluetooth) return
    Text(stringResource(R.string.volume, volume * 100 / max), style = MaterialTheme.typography.bodyMedium)
    Slider(
        value = volume.toFloat(),
        onValueChange = {
            volume = it.roundToInt()
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
        },
        valueRange = 0f..max.toFloat(),
    )
}
