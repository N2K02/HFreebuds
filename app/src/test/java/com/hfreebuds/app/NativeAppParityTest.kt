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

    @Test fun nativeTlvIndexMatchesOriginalAcrossAllTypesAndRepeatedValues() {
        if (java.lang.Boolean.getBoolean("n2k02.native.required")) assertTrue("native required", NativeApp.AVAILABLE)
        assumeTrue(NativeApp.AVAILABLE)
        val rng = kotlin.random.Random(14031)
        fun frame(tlvs: ByteArray): ByteArray {
            val len = tlvs.size + 3
            val raw = byteArrayOf(0x5a, (len shr 8).toByte(), len.toByte(), 0, 1, 8) + tlvs
            val crc = HuaweiPacket.crc16(raw)
            return raw + byteArrayOf((crc shr 8).toByte(), crc.toByte())
        }
        val corpus = mutableListOf(
            frame(byteArrayOf()), frame(byteArrayOf(3,1,9,1,0,3,2,4,5)),
            frame((0..255).flatMap { listOf(it.toByte(),0.toByte()) }.toByteArray()),
            frame(byteArrayOf(1)), frame(byteArrayOf(1,2,9))
        )
        repeat(300) {
            val size = rng.nextInt(1, 500)
            val fields = java.io.ByteArrayOutputStream()
            while (fields.size() < size) {
                val bytes = rng.nextBytes(rng.nextInt(0, 25))
                fields.write(rng.nextInt(256))
                fields.write(bytes.size)
                fields.write(bytes)
            }
            corpus += frame(fields.toByteArray())
        }
        for (raw in corpus) {
            val expected = HuaweiPacket.parseKotlin(raw)
            val indices = NativeApp.indexTlvs(raw)
            if (expected == null) {
                assertNull(indices)
                assertNull(HuaweiPacket.parse(raw))
                continue
            }
            assertNotNull(indices)
            val actual = HuaweiPacket.decodeTlvs(raw, indices!!)!!
            val production = HuaweiPacket.parse(raw)!!
            for (packet in listOf(actual, production)) {
                assertEquals(expected.command, packet.command)
                assertEquals(expected.params.keys.toList(), packet.params.keys.toList())
                for (type in expected.params.keys) {
                    assertArrayEquals(expected.params[type], packet.params[type])
                }
            }
        }
        assertNull(HuaweiPacket.decodeTlvs(corpus[1], intArrayOf(256, 8, 1)))
        assertNull(HuaweiPacket.decodeTlvs(corpus[1], intArrayOf(3, Int.MAX_VALUE, 2)))
        assertNull(HuaweiPacket.decodeTlvs(corpus[1], intArrayOf(3, 13, 255)))
        val fixture = corpus[2]
        val count = 3_000
        fun measure(native: Boolean): Pair<Long, Int> {
            var checksum = 0
            val start = System.nanoTime()
            repeat(count) { checksum += (if (native) HuaweiPacket.parse(fixture) else HuaweiPacket.parseKotlin(fixture))!!.params.size }
            return (System.nanoTime() - start) / count to checksum
        }
        measure(true); measure(false)
        val kotlin = measure(false); val rust = measure(true)
        assertEquals(kotlin.second, rust.second)
        println("TLV_HOST_BENCH allTypes Kotlin ns/call=${kotlin.first}, RustJNI ns/call=${rust.first}, includes map reconstruction; no device claim")
    }
}
