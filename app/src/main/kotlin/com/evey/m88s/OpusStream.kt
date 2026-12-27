package com.evey.m88s

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 안경 마이크의 Opus 패킷(40바이트, 20ms)을 16kHz PCM 으로 바꾼다. 별도 스레드에서 동작한다. */
class OpusStream(private val onPcm: (ShortArray) -> Unit) {
    private val thread = HandlerThread("opus").apply { start() }
    private val handler = Handler(thread.looper)
    private var codec: MediaCodec? = null
    private var factor = 3
    private var pending = ByteArray(0)
    private var time = 0L

    init {
        handler.post {
            val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
                .put("OpusHead".toByteArray()).put(1).put(1).putShort(0).putInt(Pcm.RATE).putShort(0).put(0)
            head.flip()
            val zero = { ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0).apply { flip() } }
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, Pcm.RATE, 1)
            format.setByteBuffer("csd-0", head)
            format.setByteBuffer("csd-1", zero())
            format.setByteBuffer("csd-2", zero())
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).apply {
                configure(format, null, null, 0)
                start()
            }
        }
    }

    /** 패킷이 프레임 경계에서 나뉘어 올 수 있어 남는 바이트는 다음에 붙인다. */
    fun feed(payload: ByteArray) {
        handler.post {
            var data = pending + payload
            while (data.size >= PACKET) {
                decode(data.copyOfRange(0, PACKET))
                data = data.copyOfRange(PACKET, data.size)
            }
            pending = data
        }
    }

    private fun decode(packet: ByteArray) {
        val decoder = codec ?: return
        val input = decoder.dequeueInputBuffer(20_000)
        if (input >= 0) {
            decoder.getInputBuffer(input)!!.put(packet)
            decoder.queueInputBuffer(input, 0, packet.size, time, 0)
            time += 20_000
        }
        val info = MediaCodec.BufferInfo()
        while (true) {
            val output = decoder.dequeueOutputBuffer(info, 5_000)
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                factor = decoder.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) / Pcm.RATE
                continue
            }
            if (output < 0) return
            val buffer = decoder.getOutputBuffer(output)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
            val pcm = ShortArray(info.size / 2)
            buffer.get(pcm)
            decoder.releaseOutputBuffer(output, false)
            onPcm(Pcm.downsample(pcm, factor))
        }
    }

    fun release() {
        handler.post {
            codec?.release()
            codec = null
        }
        thread.quitSafely()
    }

    private companion object {
        const val PACKET = 40
    }
}
