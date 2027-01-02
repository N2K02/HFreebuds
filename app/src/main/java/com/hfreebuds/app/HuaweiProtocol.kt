package com.hfreebuds.app

/**
 * Huawei earbuds speak a small binary protocol over Bluetooth RFCOMM (serial port profile).
 *
 * Packet: `5A | length (2 bytes, big endian) | 00 | service | command | params… | CRC16`
 * - length counts the `00`, the two command bytes and the params.
 * - params are TLV: `type (1 byte) | length (1 byte) | value`.
 * - CRC16-XMODEM over everything before it.
 *
 * Example (FreeBuds 5, wear detection on): `5A 0006 00 2B10 01 01 01 A956`.
 * A read request lists the wanted param types with empty values (`01 00 02 00 …`);
 * the earbuds answer with the same command and filled-in values.
 */
class HuaweiPacket(val command: Int, val params: LinkedHashMap<Int, ByteArray> = LinkedHashMap()) {

    val service: Int get() = command shr 8
    val id: Int get() = command and 0xFF

    fun param(vararg types: Int): ByteArray? = types.asList().firstNotNullOfOrNull { params[it] }

    /** Single byte param as a signed number (Huawei uses -1 for "off"). */
    fun byte(type: Int): Int? = params[type]?.takeIf { it.size == 1 }?.get(0)?.toInt()

    var lastEncodingUsedRust = false
        private set

    fun toBytes(): ByteArray = encode(true)
    internal fun toBytesManaged(): ByteArray = encode(false)

    private fun encode(allowNative: Boolean): ByteArray {
        lastEncodingUsedRust = false
        require(command in 0..0xffff)
        var len = 3 // reserved byte and command
        for ((type, value) in params) {
            require(type in 0..255 && value.size <= 255) { "Parameter exceeds one-byte TLV field" }
            len += 2 + value.size
            require(len <= MAX_BODY) { "Packet too large" }
        }
        val frame = ByteArray(len + FRAME_OVERHEAD)
        var offset = 6
        for ((type, value) in params) {
            frame[offset++] = type.toByte()
            frame[offset++] = value.size.toByte()
            value.copyInto(frame, offset)
            offset += value.size
        }
        if (allowNative && NativeApp.AVAILABLE) {
            val success = try { NativeApp.completeFrame(frame, command) == 0 }
            catch (_: LinkageError) { false } catch (_: SecurityException) { false }
            if (success) {
                lastEncodingUsedRust = true
                return frame
            }
        }
        frame[0] = 0x5A
        frame[1] = (len shr 8).toByte()
        frame[2] = len.toByte()
        frame[3] = 0
        frame[4] = (command shr 8).toByte()
        frame[5] = command.toByte()
        val crc = crc16(frame, 0, offset)
        frame[offset] = (crc shr 8).toByte()
        frame[offset + 1] = crc.toByte()
        return frame
    }

    override fun toString(): String =
        "%04X ".format(command) + params.entries.joinToString(" ") { (t, v) -> "$t=${v.hex()}" }

    companion object {
        /** A read request: the wanted param types with empty values. */
        fun read(command: Int, vararg types: Int) =
            HuaweiPacket(command, LinkedHashMap(types.associateWith { ByteArray(0) }))

        /** A write request; Int values become one signed byte. */
        fun write(command: Int, vararg params: Pair<Int, Any>) = HuaweiPacket(
            command,
            LinkedHashMap(params.associate { (t, v) ->
                t to when (v) {
                    is ByteArray -> v
                    is Int -> byteArrayOf(v.toByte())
                    is Boolean -> byteArrayOf(if (v) 1 else 0)
                    is String -> v.toByteArray(Charsets.UTF_8)
                    else -> error("Unsupported param $v")
                }
            }),
        )

        internal const val MAX_BODY = 4096
        internal const val FRAME_OVERHEAD = 5

        /** Parses one complete frame (checksum already checked). Never accept partial TLV values. */
        fun parse(frame: ByteArray): HuaweiPacket? {
            if (NativeApp.AVAILABLE) {
                val ranges = try { NativeApp.indexTlvs(frame) }
                catch (_: LinkageError) { null }
                catch (_: SecurityException) { null }
                if (ranges != null) decodeTlvs(frame, ranges)?.let { return it }
            }
            return parseKotlin(frame)
        }

        /** Native output is checked before indexing or copying any value. */
        internal fun decodeTlvs(frame: ByteArray, ranges: IntArray): HuaweiPacket? {
            if (frame.size !in 8..(MAX_BODY + FRAME_OVERHEAD) || frame[0] != 0x5A.toByte() ||
                ((frame[1].u8() shl 8) or frame[2].u8()) + FRAME_OVERHEAD != frame.size ||
                ranges.size > 768 || ranges.size % 3 != 0) return null
            val params = LinkedHashMap<Int, ByteArray>()
            for (i in ranges.indices step 3) {
                val type = ranges[i]
                val start = ranges[i + 1]
                val len = ranges[i + 2]
                if (type !in 0..255 || start < 8 || len !in 0..255 ||
                    start > frame.size - 2 - len || params.containsKey(type) ||
                    frame[start - 2].u8() != type || frame[start - 1].u8() != len) return null
                params[type] = frame.copyOfRange(start, start + len)
            }
            return HuaweiPacket((frame[4].u8() shl 8) or frame[5].u8(), params)
        }

        internal fun parseKotlin(frame: ByteArray): HuaweiPacket? {
            if (frame.size !in 8..(MAX_BODY + FRAME_OVERHEAD) || frame[0] != 0x5A.toByte()) return null
            val declared = (frame[1].u8() shl 8) or frame[2].u8()
            if (declared + FRAME_OVERHEAD != frame.size) return null
            val command = (frame[4].u8() shl 8) or frame[5].u8()
            val params = LinkedHashMap<Int, ByteArray>()
            var i = 6
            val end = frame.size - 2
            while (i < end) {
                if (end - i < 2) return null
                val type = frame[i].u8()
                val len = frame[i + 1].u8()
                if (i + 2 + len > end) return null
                params[type] = frame.copyOfRange(i + 2, i + 2 + len)
                i += 2 + len
            }
            return HuaweiPacket(command, params)
        }

        private val crcTable = IntArray(256) { index ->
            var crc = index shl 8
            repeat(8) {
                crc = (if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1) and 0xffff
            }
            crc
        }

        fun crc16(data: ByteArray): Int = crc16(data, 0, data.size)

        internal fun crc16(data: ByteArray, start: Int, endExclusive: Int): Int {
            require(start >= 0 && endExclusive in start..data.size)
            var crc = 0
            for (i in start until endExclusive) {
                crc = ((crc shl 8) xor crcTable[((crc ushr 8) xor data[i].u8()) and 255]) and 0xffff
            }
            return crc
        }
    }
}

/** Collects bytes from the socket and cuts them into complete, checksum-valid frames. */
class FrameReader(private val allowNative: Boolean = true) {
    // One bounded scratch buffer per Bluetooth session. No prefix/remainder
    // copying for each stray byte or CRC check; only accepted frames escape.
    private val buf = ByteArray(HuaweiPacket.MAX_BODY + HuaweiPacket.FRAME_OVERHEAD)
    private var used = 0
    private val nativeRanges by lazy { IntArray(1026) }
    private val packetWords by lazy { IntArray(2052) }
    var lastBatchUsedRust = false
        private set

    fun feed(bytes: ByteArray, n: Int): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        ingest(bytes,n) { drain(out) }
        return out
    }

    /** The production RFCOMM reader avoids allocating intermediate complete
     * frames or crossing JNI again for each frame's TLV index. */
    fun feedPackets(bytes: ByteArray,n:Int): List<HuaweiPacket> {
        val out=ArrayList<HuaweiPacket>()
        lastBatchUsedRust=n>0
        ingest(bytes,n) {
            if (!drainPackets(out)) {
                lastBatchUsedRust=false
                val frames=ArrayList<ByteArray>()
                drain(frames)
                frames.forEach { f ->
                    (if (allowNative) HuaweiPacket.parse(f) else HuaweiPacket.parseKotlin(f))?.let(out::add)
                }
            }
        }
        return out
    }

    private inline fun ingest(bytes:ByteArray,n:Int,drainBatch:()->Unit) {
        require(n in 0..bytes.size)
        var offset = 0
        while (offset < n) {
            val count = minOf(n - offset, buf.size - used)
            bytes.copyInto(buf, used, offset, offset + count)
            used += count
            offset += count
            drainBatch()
            check(used < buf.size) { "Full frame buffer did not advance" }
        }
    }

    private fun drainPackets(out:MutableList<HuaweiPacket>): Boolean {
        if (!allowNative || !NativeApp.AVAILABLE) return false
        val words=packetWords
        val packed=try { NativeApp.scanPackets(buf,used,words) }
            catch (_:LinkageError) { -1 } catch (_:SecurityException) { -1 }
        if(packed<0)return false
        val count=packed ushr 16
        val consumed=packed and 0xffff
        if(count>words.size||consumed>used)return false
        val first=out.size
        fun reject():Boolean {
            // No partial publication or buffer consumption on invalid metadata.
            while(out.size>first)out.removeAt(out.lastIndex)
            return false
        }
        var cursor=0
        var previousEnd=0
        while(cursor<count){
            if(count-cursor<3)return reject()
            val start=words[cursor++]
            val size=words[cursor++]
            val params=words[cursor++]
            if(start<previousEnd||size !in 8..buf.size||start>consumed-size||
                params !in 0..256||params>count-cursor)return reject()
            val end=start+size
            if(buf[start]!=0x5a.toByte()||((buf[start+1].u8() shl 8) or buf[start+2].u8())+HuaweiPacket.FRAME_OVERHEAD!=size)
                return reject()
            val map=LinkedHashMap<Int,ByteArray>()
            repeat(params){
                val word=words[cursor++]
                val valueStart=word ushr 16
                val type=(word ushr 8) and 255
                val len=word and 255
                if(valueStart<start+8||valueStart>end-2-len||map.containsKey(type)||
                    buf[valueStart-2].u8()!=type||buf[valueStart-1].u8()!=len)return reject()
                map[type]=buf.copyOfRange(valueStart,valueStart+len)
            }
            val command=(buf[start+4].u8() shl 8) or buf[start+5].u8()
            out+=HuaweiPacket(command,map)
            previousEnd=end
        }
        if(consumed>0){
            buf.copyInto(buf,destinationOffset=0,startIndex=consumed,endIndex=used)
            used-=consumed
        }
        return true
    }

    private fun drain(out: MutableList<ByteArray>) {
        if (allowNative && NativeApp.AVAILABLE) {
            val ranges = nativeRanges
            val result = try { NativeApp.scanFrames(buf, used, ranges) } catch (_: LinkageError) { -1 }
            if (result >= 0) {
                val count = result ushr 16
                val consumed = result and 0xffff
                // Validate native output before mutating the reader or returning frames.
                if (count <= ranges.size / 2 && consumed <= used &&
                    (0 until count).all { i ->
                        val start = ranges[i * 2]
                        val size = ranges[i * 2 + 1]
                        start >= 0 && size in 8..buf.size && start <= consumed - size &&
                            (i == 0 || start >= ranges[i * 2 - 2] + ranges[i * 2 - 1])
                    }) {
                    repeat(count) { i ->
                        val start = ranges[i * 2]
                        out += buf.copyOfRange(start, start + ranges[i * 2 + 1])
                    }
                    if (consumed > 0) {
                        buf.copyInto(buf, destinationOffset = 0, startIndex = consumed, endIndex = used)
                        used -= consumed
                    }
                    return
                }
            }
        }
        var start = 0
        while (start < used) {
            while (start < used && buf[start] != 0x5A.toByte()) start++
            if (used - start < 4) break
            val len = (buf[start + 1].u8() shl 8) or buf[start + 2].u8()
            val total = len + HuaweiPacket.FRAME_OVERHEAD
            if (len !in 3..HuaweiPacket.MAX_BODY) { start++; continue }
            if (used - start < total) {
                // Same resync rule as before: a stray 5A may precede an
                // entire valid frame that is already available.
                var next = start + 1
                while (next < used && (buf[next] != 0x5A.toByte() || !validAt(next))) next++
                if (next == used) break
                start = next
                continue
            }
            if (validAt(start)) {
                out += buf.copyOfRange(start, start + total)
                start += total
            } else start++
        }
        if (start > 0) {
            buf.copyInto(buf, destinationOffset = 0, startIndex = start, endIndex = used)
            used -= start
        }
    }

    private fun validAt(j: Int): Boolean {
        if (used - j < 4) return false
        val len = (buf[j + 1].u8() shl 8) or buf[j + 2].u8()
        val total = len + HuaweiPacket.FRAME_OVERHEAD
        if (len !in 3..HuaweiPacket.MAX_BODY || used - j < total) return false
        val end = j + total - 2
        val crc = (buf[end].u8() shl 8) or buf[end + 1].u8()
        return HuaweiPacket.crc16(buf, j, end) == crc
    }
}

/** Command ids (service << 8 | command). Names follow what each one does. */
object Cmd {
    const val DEVICE_INFO = 0x0107
    const val BATTERY_READ = 0x0108
    const val BATTERY_NOTIFY = 0x0127
    const val DOUBLE_TAP_WRITE = 0x011F
    const val DOUBLE_TAP_READ = 0x0120
    const val TRIPLE_TAP_WRITE = 0x0125
    const val TRIPLE_TAP_READ = 0x0126
    const val LANGUAGE_WRITE = 0x0C01
    const val LANGUAGE_READ = 0x0C02
    const val STATE_EVENT = 0x2B03 // in-ear / button events
    const val ANC_WRITE = 0x2B04
    const val AUTO_PAUSE_WRITE = 0x2B10
    const val AUTO_PAUSE_READ = 0x2B11
    const val LONG_TAP_WRITE = 0x2B16
    const val LONG_TAP_READ = 0x2B17
    const val LONG_TAP_ANC_WRITE = 0x2B18
    const val LONG_TAP_ANC_READ = 0x2B19
    const val SWIPE_WRITE = 0x2B1E
    const val SWIPE_READ = 0x2B1F
    const val ANC_READ = 0x2B2A
    const val DUAL_WRITE = 0x2B2E
    const val DUAL_READ = 0x2B2F
    const val DUAL_LIST = 0x2B31
    const val DUAL_PREFERRED = 0x2B32
    const val DUAL_EXECUTE = 0x2B33
    const val DUAL_CHANGED = 0x2B36
    const val HD_CALLS_WRITE = 0x2B45
    const val HD_CALLS_REPORT = 0x2B46
    const val EQ_WRITE = 0x2B49
    const val EQ_READ = 0x2B4A
    const val LOW_LATENCY = 0x2B6C
    const val QUALITY_WRITE = 0x2BA2
    const val QUALITY_READ = 0x2BA3
}

internal fun Byte.u8() = toInt() and 0xFF
internal fun ByteArray.hex() = joinToString("") { "%02X".format(it) }
internal fun String.unhex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/** FreeBuds 5 HD calls frames confirmed by AI Life capture. */
internal object HdCallsProtocol {
    fun set(enabled: Boolean) = HuaweiPacket.write(Cmd.HD_CALLS_WRITE, 1 to enabled)
    fun reported(packet: HuaweiPacket): Boolean? = if (packet.command != Cmd.HD_CALLS_REPORT) null else when (packet.byte(1)) {
        0 -> false
        1 -> true
        else -> null
    }
}

/** Prefer British or US English, otherwise use an advertised English locale. */
internal fun chooseEnglishVoiceLanguage(languages: List<String>): String? {
    val candidates = languages.map { it.trim() }
        .filter { it.matches(Regex("(?i)^en(?:[-_][a-z0-9]+)*$")) }
    return candidates.firstOrNull { it.equals("en-GB", true) || it.equals("en-US", true) }
        ?: candidates.firstOrNull()
}
