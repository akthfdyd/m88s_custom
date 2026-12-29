package com.evey.m88s

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class Dest { GLASSES, PHONE }

/**
 * Gemini 가 보내는 24kHz PCM 을 안경 또는 폰 스피커로 재생한다.
 * 이 폰은 두 곳에 동시에 열면 둘 다 폰 스피커로 나가므로(실측), 출력은 한 번에 하나만 열고 번갈아 낸다.
 */
class AudioOut(context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val queue = OutputQueue()

    @Volatile
    private var running = true

    private val heard = LongArray(Dest.entries.size)

    /** 그 출력에서 소리가 나는 중이거나 막 끝났는지. 마이크 되울림을 막는 데 쓴다. */
    fun playing(dest: Dest): Boolean = synchronized(heard) {
        heard[dest.ordinal] != 0L && SystemClock.elapsedRealtime() - heard[dest.ordinal] < ECHO_TAIL_MS
    }

    fun play(dest: Dest, pcm: ByteArray) = synchronized(queue) { queue.add(dest, pcm, isAudible(pcm)) }

    /** 사용자가 말을 끊었을 때 남은 음성을 버린다. */
    fun flush(dest: Dest) = synchronized(queue) { queue.clear(dest) }

    fun release() {
        running = false
    }

    private fun open(dest: Dest): AudioTrack {
        val phone = dest == Dest.PHONE
        val track = AudioTrack.Builder()
            // 폰 스피커는 통화 용도라야 들렸다(귀로 확인).
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(if (phone) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(RATE)
            .build()
        // 버퍼가 다 차기 전에도 재생이 시작되게 한다. 짧은 말이 남지 않는다.
        track.setStartThresholdInFrames(RATE / 50)
        val wanted = if (phone) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == wanted }
            ?.let { track.setPreferredDevice(it) }
        track.play()
        return track
    }

    private val thread = Thread {
        var track: AudioTrack? = null
        var current: Dest? = null
        var pending = ByteArray(0)
        var written = 0L
        var drainedAt = 0L
        var head = 0
        var headMovedAt = 0L
        while (running) {
            val now = SystemClock.elapsedRealtime()
            val open = track
            val position = open?.playbackHeadPosition ?: 0
            val drained = open == null || (pending.isEmpty() && position >= written)
            // 재생이 멈춘 채로 두면 계속 "소리 나는 중"이 되어 마이크가 막힌다. 장치를 새로 연다.
            if (drained || position != head) {
                head = position
                headMovedAt = now
            } else if (now - headMovedAt > STALL_MS) {
                Log.w("M88", "audio out stalled")
                track?.release()
                track = null
                current = null
                pending = ByteArray(0)
                continue
            }
            if (!drained) {
                drainedAt = 0
                synchronized(heard) { heard[current!!.ordinal] = now }
            } else if (drainedAt == 0L) {
                drainedAt = now
            }
            if (pending.isEmpty()) {
                val next = synchronized(queue) { queue.next(current, drained && now - drainedAt >= SWITCH_MS) }
                if (next != null) {
                    if (next.first != current) {
                        track?.release()
                        track = open(next.first)
                        current = next.first
                        written = 0
                        Log.i("M88", "audio out ${next.first}")
                    }
                    pending = next.second
                }
            }
            if (pending.isNotEmpty()) {
                val sent = track!!.write(pending, 0, pending.size, AudioTrack.WRITE_NON_BLOCKING)
                if (sent > 0) {
                    written += sent / 2
                    pending = pending.copyOfRange(sent, pending.size)
                } else if (sent < 0) {
                    Log.w("M88", "audio out write $sent")
                    track?.release()
                    track = null
                    current = null
                    pending = ByteArray(0)
                }
            }
            Thread.sleep(10)
        }
        track?.release()
    }.apply { start() }

    companion object {
        /** 16bit PCM 에 귀에 들릴 만한 소리가 있는지. */
        fun isAudible(pcm: ByteArray): Boolean {
            val samples = ShortArray(pcm.size / 2)
            ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
            return Pcm.rms(samples) > 150
        }

        private const val RATE = 24000
        private const val ECHO_TAIL_MS = 1200
        private const val STALL_MS = 3_000L

        /** 출력을 바꾸기 전에 기다리는 시간. 블루투스에 남은 소리(약 0.7초)가 잘리지 않게 한다. */
        private const val SWITCH_MS = 800
    }
}

/** 출력별 대기열과 다음에 낼 조각을 고르는 규칙. */
class OutputQueue {
    private val chunks = Dest.entries.associateWith { ArrayDeque<ByteArray>() }
    private val silence = IntArray(Dest.entries.size) { MAX_GAP }

    /** 통역 모델은 말이 없어도 무음을 보낸다. 말 사이의 짧은 쉼만 남기고 버린다. */
    fun add(dest: Dest, pcm: ByteArray, audible: Boolean) {
        val i = dest.ordinal
        silence[i] = if (audible) 0 else minOf(MAX_GAP, silence[i] + pcm.size)
        if (audible || silence[i] < MAX_GAP) chunks.getValue(dest).add(pcm)
    }

    fun clear(dest: Dest) = chunks.getValue(dest).clear()

    /** 지금 출력의 것을 먼저 낸다. canSwitch 일 때만 다른 출력으로 넘어간다. */
    fun next(current: Dest?, canSwitch: Boolean): Pair<Dest, ByteArray>? {
        current?.let { dest -> chunks.getValue(dest).removeFirstOrNull()?.let { return dest to it } }
        if (current != null && !canSwitch) return null
        Dest.entries.forEach { dest -> chunks.getValue(dest).removeFirstOrNull()?.let { return dest to it } }
        return null
    }

    private companion object {
        const val MAX_GAP = 24000 // 0.5초
    }
}
