package com.evey.m88s

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** 16bit mono PCM 도우미. */
object Pcm {
    const val RATE = 16000

    fun rms(pcm: ShortArray): Double =
        if (pcm.isEmpty()) 0.0 else sqrt(pcm.sumOf { it.toDouble() * it } / pcm.size)

    /** 정수배 다운샘플(평균). 48000 → 16000. */
    fun downsample(pcm: ShortArray, factor: Int): ShortArray =
        if (factor <= 1) pcm
        else ShortArray(pcm.size / factor) { i -> (0 until factor).sumOf { pcm[i * factor + it].toInt() }.div(factor).toShort() }

    fun bytes(pcm: ShortArray): ByteArray =
        ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(pcm) }.array()

    /** 16kHz mono PCM 바이트에 WAV 헤더를 붙인다. */
    fun wav(data: ByteArray): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(data.size)
        return ByteArrayOutputStream().apply { write(header.array()); write(data) }.toByteArray()
    }
}
