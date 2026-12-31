package com.hfreebuds.app

import org.junit.Assert.*
import org.junit.Test

/** Synthetic native-load test runs against the actual signed release APK, without phone data. */
class NativeAppDeviceTest {
    @Test fun nativeKernelLoadsAndMatchesExpectedOutput() {
        assertTrue("native library must load in minified Android app", NativeApp.AVAILABLE)
        // Independently generate a synthetic valid frame, followed by a partial one.
        val body = byteArrayOf(0x5a, 0, 3, 0, 1, 8)
        var crc = 0
        for (b in body) {
            crc = crc xor ((b.toInt() and 255) shl 8)
            repeat(8) { crc = (if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1) and 0xffff }
        }
        val frame = body + byteArrayOf((crc shr 8).toByte(), crc.toByte())
        val data = byteArrayOf(0x5a, 0x0f, 0xff.toByte(), 0) + frame + frame.copyOf(4)
        val pairs = IntArray(1026)
        assertEquals((1 shl 16) or 12, NativeApp.scanFrames(data, data.size, pairs))
        assertEquals(4, pairs[0]); assertEquals(8, pairs[1])
        assertEquals(-1, NativeApp.scanFrames(data, data.size + 1, pairs))
    }
}
