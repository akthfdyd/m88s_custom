package com.evey.m88s

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder

/** 폰 내장 마이크를 16kHz PCM 으로 읽는다. 권한은 만들기 전에 확인한다. */
@SuppressLint("MissingPermission")
class PhoneMic(context: Context, private val onPcm: (ShortArray) -> Unit) {
    private val record = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION, Pcm.RATE, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT, Pcm.RATE)

    @Volatile
    private var running = true

    init {
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            ?.let { record.setPreferredDevice(it) }
        record.startRecording()
    }

    private val thread = Thread {
        val buffer = ShortArray(Pcm.RATE / 50)
        while (running) {
            val read = record.read(buffer, 0, buffer.size)
            if (read <= 0) break
            onPcm(buffer.copyOf(read))
        }
        record.release()
    }.apply { start() }

    fun release() {
        running = false
    }
}
