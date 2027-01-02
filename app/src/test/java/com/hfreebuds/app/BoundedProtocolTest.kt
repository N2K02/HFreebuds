package com.hfreebuds.app

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class BoundedProtocolTest {
    private val base = HuaweiPacket.write(Cmd.AUTO_PAUSE_WRITE, 1 to true).toBytes()

    private fun referenceCrc(bytes: ByteArray): Int {
        var crc = 0
        for (b in bytes) {
            crc = crc xor (b.u8() shl 8)
            repeat(8) {
                crc = (if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1) and 0xffff
            }
        }
        return crc
    }

    private fun rawFrame(vararg params: Int): ByteArray {
        val len = params.size + 3
        val body = byteArrayOf(0x5A, (len ushr 8).toByte(), len.toByte(), 0, 0x2B, 0x10) +
            params.map(Int::toByte).toByteArray()
        val crc = referenceCrc(body)
        return body + byteArrayOf((crc ushr 8).toByte(), crc.toByte())
    }

    @Test fun malformedTlvNeverProducesPartialSettings() {
        // First parameter is valid, then a second truncated header/value.
        for (bad in listOf(rawFrame(1, 1, 1, 2), rawFrame(1, 1, 1, 2, 2, 9))) {
            val frames = FrameReader().feed(bad + base, bad.size + base.size)
            assertEquals(2, frames.size) // checksums really do match
            assertNull(HuaweiPacket.parse(frames[0]))
            assertEquals(1, HuaweiPacket.parse(frames[1])!!.byte(1))
        }
        val wrongLength = base.clone().apply { this[2] = 3 }
        assertNull(HuaweiPacket.parse(wrongLength))
        assertThrows(IllegalArgumentException::class.java) { HuaweiPacket.write(1, 1 to ByteArray(256)).toBytes() }
        assertThrows(IllegalArgumentException::class.java) { HuaweiPacket.write(1, 256 to 1).toBytes() }
        assertThrows(IllegalArgumentException::class.java) { HuaweiPacket(65536).toBytes() }
    }

    @Test fun crcMatchesIndependentBitwiseReferenceForEveryRange() {
        val data = Random(825).nextBytes(4096)
        for (i in 0..64) for (n in 0..64) {
            assertEquals(referenceCrc(data.copyOfRange(i, i+n)), HuaweiPacket.crc16(data, i, i+n))
        }
        assertEquals(referenceCrc(data), HuaweiPacket.crc16(data))
        assertEquals(0x31c3, HuaweiPacket.crc16("123456789".toByteArray()))
    }

    @Test fun maxFrameFragmentationAndCorruptionResync() {
        val params = linkedMapOf<Int, ByteArray>()
        repeat(15) { params[it] = ByteArray(255) { 0x11 } }
        params[15] = ByteArray(236) { 0x22 }
        val max = HuaweiPacket(0x2B10, params).toBytes()
        assertEquals(4101, max.size)
        val reader = FrameReader()
        val chunks = max.toList().chunked(137)
        val frames = chunks.flatMap { part -> reader.feed(part.toByteArray(), part.size) }
        assertEquals(1, frames.size)
        assertArrayEquals(max, frames.single())
        assertEquals(16, HuaweiPacket.parse(frames.single())!!.params.size)
        val oversized = LinkedHashMap(params).apply { put(16, byteArrayOf(1)) }
        assertThrows(IllegalArgumentException::class.java) { HuaweiPacket(0x2B10, oversized).toBytes() }
        assertThrows(IllegalArgumentException::class.java) { reader.feed(base, base.size + 1) }

        val corrupt = base.clone().apply { this[lastIndex] = (this[lastIndex].u8() xor 1).toByte() }
        val hostile = ByteArray(30_000) { 0xff.toByte() } + byteArrayOf(0x5a, 0x0f, 0xff.toByte()) +
            corrupt + base
        assertArrayEquals(base, FrameReader().feed(hostile, hostile.size).single())
    }

    /** Prior array-copy/bitwise implementation for independent parity and measured host burst cost. */
    private inner class PriorReader {
        private var buf = ByteArray(0)
        var copiedBytes = 0L
        private fun slice(start: Int, end: Int): ByteArray {
            copiedBytes += end - start
            return buf.copyOfRange(start, end)
        }
        fun feed(bytes: ByteArray): List<ByteArray> {
            copiedBytes += buf.size + 2L * bytes.size
            buf += bytes.copyOf(bytes.size)
            val out = ArrayList<ByteArray>()
            while (true) {
                val start = buf.indexOfFirst { it == 0x5A.toByte() }
                if (start < 0) { buf = ByteArray(0); break }
                if (start > 0) buf = slice(start, buf.size)
                if (buf.size < 4) break
                val len = (buf[1].u8() shl 8) or buf[2].u8()
                val total = len + 5
                if (len < 3 || len > 4096) { buf = slice(1, buf.size); continue }
                if (buf.size < total) {
                    val next = (1 until buf.size).firstOrNull { j -> buf[j] == 0x5A.toByte() && validAt(j) }
                    if (next != null) { buf = slice(next, buf.size); continue }
                    break
                }
                val frame = slice(0, total)
                val crc = (frame[total - 2].u8() shl 8) or frame[total - 1].u8()
                copiedBytes += total - 2
                if (referenceCrc(frame.copyOfRange(0, total - 2)) == crc) {
                    out += frame
                    buf = slice(total, buf.size)
                } else buf = slice(1, buf.size)
            }
            return out
        }

        private fun validAt(j: Int): Boolean {
            if (j + 4 > buf.size) return false
            val len = (buf[j + 1].u8() shl 8) or buf[j + 2].u8()
            val total = len + 5
            if (len < 3 || len > 4096 || j + total > buf.size) return false
            val crc = (buf[j + total - 2].u8() shl 8) or buf[j + total - 1].u8()
            return referenceCrc(slice(j, j + total - 2)) == crc
        }
    }

    @Test fun syntheticBluetoothBurstParityAndBenchmark() {
        val output = java.io.ByteArrayOutputStream()
        repeat(10_000) { i ->
            if (i % 37 == 0) output.write(byteArrayOf(1, 2, 3))
            output.write(HuaweiPacket.write(Cmd.BATTERY_NOTIFY, 1 to (i % 101), 2 to (i % 100)).toBytes())
        }
        val wire = output.toByteArray()
        val chunks = wire.toList().chunked(1024).map { it.toByteArray() }
        fun old() = PriorReader().let { r -> chunks.flatMap(r::feed) to r.copiedBytes }
        fun new() = FrameReader().let { r -> chunks.flatMap { r.feed(it, it.size) } }
        // Warm both JVM paths; no timing threshold or energy claim.
        repeat(2) { old(); new() }
        val before = System.nanoTime()
        val (prior, copied) = old()
        val oldMs = (System.nanoTime() - before) / 1e6
        val after = System.nanoTime()
        val actual = new()
        val newMs = (System.nanoTime() - after) / 1e6
        assertEquals(10_000, actual.size)
        assertEquals(prior.size, actual.size)
        prior.zip(actual).forEach { (a, b) -> assertArrayEquals(a, b) }
        println("Synthetic Bluetooth burst ${wire.size} B, 10000 frames: legacy $oldMs ms, $copied bytes copied; bounded reader $newMs ms with one 4101 B scratch + accepted frame copies. Host timing, no battery claim.")
    }
}
