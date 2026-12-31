package com.hfreebuds.app

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class NativeAppParityTest {
    @Test fun batchedFramesResyncAndRetainPartial() {
        val frame = HuaweiPacket.read(Cmd.DEVICE_INFO, 1, 2).toBytes()
        val corrupted = frame.copyOf().also { it[4] = 9 }
        val data = byteArrayOf(0x5a, 0x0f, 0xff.toByte(), 0) + frame + corrupted + frame + frame.copyOf(4)
        val reader = FrameReader()
        val read = reader.feed(data, data.size)
        assertEquals(2, read.size)
        read.forEach { assertArrayEquals(frame, it) }
        val next = reader.feed(frame.copyOfRange(4, frame.size), frame.size - 4)
        assertEquals(1, next.size)
        assertArrayEquals(frame, next[0])
        if (java.lang.Boolean.getBoolean("n2k02.native.required")) assertTrue("native library must load", NativeApp.AVAILABLE)
        assumeTrue(NativeApp.AVAILABLE)
        assertEquals(-1, NativeApp.scanFrames(data, data.size + 1, IntArray(1026)))
        assertEquals(-1, NativeApp.scanFrames(data, data.size, IntArray(3)))
        val pairs = IntArray(1026)
        val result = NativeApp.scanFrames(data, data.size, pairs)
        assertEquals(2, result ushr 16)
        assertEquals(data.size - 4, result and 0xffff)
        assertEquals(4, pairs[0])
        assertEquals(frame.size, pairs[1])
    }
}
