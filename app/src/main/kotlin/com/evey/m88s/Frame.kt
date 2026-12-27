package com.evey.m88s

/** 폰→안경 AB 55, 안경→폰 AC 55 | LEN(2) | CMD | PAYLOAD | SUM. PROTOCOL.md 3절. */
class Frame(val cmd: Int, val payload: ByteArray) {
    companion object {
        fun encode(cmd: Int, vararg payload: Int): ByteArray {
            val body = byteArrayOf(cmd.toByte()) + ByteArray(payload.size) { payload[it].toByte() }
            val length = body.size + 1
            return byteArrayOf(0xAB.toByte(), 0x55, (length shr 8).toByte(), length.toByte()) +
                body + checksum(body)
        }

        /** 헤더, 길이, 체크섬이 맞지 않으면 null. */
        fun decode(bytes: ByteArray): Frame? {
            if (bytes.size < 6 || bytes[0] != 0xAC.toByte() || bytes[1] != 0x55.toByte()) return null
            val length = (bytes[2].toInt() and 0xFF shl 8) or (bytes[3].toInt() and 0xFF)
            if (length != bytes.size - 4) return null
            val body = bytes.copyOfRange(4, bytes.size - 1)
            if (checksum(body) != bytes.last()) return null
            return Frame(body[0].toInt() and 0xFF, body.copyOfRange(1, body.size))
        }

        private fun checksum(body: ByteArray): Byte = body.sumOf { it.toInt() and 0xFF }.toByte()
    }
}
