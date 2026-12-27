package com.evey.m88s

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 기대값은 PROTOCOL.md 3절의 실측 프레임. */
class FrameTest {
    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun encodesMeasuredFrames() {
        assertArrayEquals(hex("AB 55 00 03 22 30 52"), Frame.encode(34, 0x30))
        assertArrayEquals(hex("AB 55 00 02 64 64"), Frame.encode(100))
    }

    @Test
    fun decodesResponse() {
        val frame = Frame.decode(hex("AC 55 00 03 22 01 23"))!!
        assertEquals(34, frame.cmd)
        assertArrayEquals(byteArrayOf(1), frame.payload)
    }

    @Test
    fun rejectsBrokenFrames() {
        assertNull(Frame.decode(hex("AC 55 00 03 22 01 24")))
        assertNull(Frame.decode(hex("AC 55 00 04 22 01 23")))
        assertNull(Frame.decode(hex("AB 55 00 03 22 01 23")))
    }
}
