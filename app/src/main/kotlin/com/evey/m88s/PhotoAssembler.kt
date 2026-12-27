package com.evey.m88s

import java.io.ByteArrayOutputStream

/**
 * aa15 로 오는 AI 사진 조각을 모은다. 프레임: 52 58 | LEN(2) | CMD | PAYLOAD | SUM | 2바이트 트레일러.
 * CMD 151=시작, 152=조각(payload 앞 4바이트 제외), 153=끝.
 */
class PhotoAssembler {
    private var buffer: ByteArrayOutputStream? = null

    /** 사진이 완성되면 그 바이트를, 아니면 null 을 돌려준다. */
    fun accept(frame: ByteArray): ByteArray? {
        if (frame.size < 8 || frame[0] != 0x52.toByte() || frame[1] != 0x58.toByte()) return null
        when (frame[4].toInt() and 0xFF) {
            151 -> buffer = ByteArrayOutputStream()
            152 -> {
                val from = 5 + 4
                val until = frame.size - 3
                if (until > from) buffer?.write(frame, from, until - from)
            }
            153 -> return buffer?.toByteArray().also { buffer = null }
        }
        return null
    }
}
