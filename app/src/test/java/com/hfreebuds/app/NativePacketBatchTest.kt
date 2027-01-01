package com.hfreebuds.app

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.random.Random

class NativePacketBatchTest {
    private fun requireNative() {
        if(java.lang.Boolean.getBoolean("n2k02.native.required")) assertTrue(NativeApp.AVAILABLE)
        else assumeTrue(NativeApp.AVAILABLE)
    }
    private fun frame(command:Int,tlvs:ByteArray):ByteArray {
        val len=tlvs.size+3
        val raw=byteArrayOf(0x5a,(len shr 8).toByte(),len.toByte(),0,(command shr 8).toByte(),command.toByte())+tlvs
        val crc=HuaweiPacket.crc16(raw)
        return raw+byteArrayOf((crc shr 8).toByte(),crc.toByte())
    }
    private fun compare(a:List<HuaweiPacket>,b:List<HuaweiPacket>){
        assertEquals(a.size,b.size)
        a.zip(b).forEach{(x,y)->
            assertEquals(x.command,y.command)
            assertEquals(x.params.keys.toList(),y.params.keys.toList())
            x.params.keys.forEach{k->assertArrayEquals(x.params[k],y.params[k])}
        }
    }
    @Test fun arbitraryFragmentsNoiseMalformedDuplicatesLargeFramesAndFallback(){
        requireNative()
        val rng=Random(8812)
        val good=frame(Cmd.BATTERY_READ,byteArrayOf(3,1,9,1,0,3,2,4,5))
        val bad=frame(Cmd.ANC_READ,byteArrayOf(1,2,9))
        val unique=(0..255).flatMap{listOf(it.toByte(),0.toByte())}.toByteArray()
        val max=frame(Cmd.DEVICE_INFO,ByteArray(4092){if(it%2==0)1 else 0})
        val wire=java.io.ByteArrayOutputStream().apply{
            repeat(1000){i->
                if(i%7==0)write(byteArrayOf(0x5a,0x0f,0xff.toByte(),0))
                if(i%10==0)write(good.copyOf().also{it[4]=0})
                if(i%5==0)write(bad)
                write(if(i%101==0)max else if(i%33==0)frame(Cmd.DEVICE_INFO,unique) else good)
            }
            write(good.copyOf(5))
        }.toByteArray()
        val native=FrameReader()
        val legacy=FrameReader(false)
        var offset=0
        while(offset<wire.size){
            val n=minOf(wire.size-offset,rng.nextInt(1,1025))
            val data=wire.copyOfRange(offset,offset+n)
            val expected=legacy.feed(data,data.size).mapNotNull(HuaweiPacket::parseKotlin)
            val actual=native.feedPackets(data,data.size)
            assertTrue(native.lastBatchUsedRust)
            compare(expected,actual)
            offset+=n
        }
        val rest=good.copyOfRange(5,good.size)
        compare(legacy.feed(rest,rest.size).mapNotNull(HuaweiPacket::parseKotlin),native.feedPackets(rest,rest.size))
    }
    @Test fun fallbackProductionBatchWorksWithNoNative() {
        val good=frame(Cmd.DEVICE_INFO,byteArrayOf(1,0))
        val malformed=frame(Cmd.ANC_READ,byteArrayOf(1,2,9))
        val reader=FrameReader(false)
        val part=good+malformed+good.copyOf(4)
        val first=reader.feedPackets(part,part.size)
        assertEquals(1,first.size)
        assertEquals(Cmd.DEVICE_INFO,first.single().command)
        assertFalse(reader.lastBatchUsedRust)
        val rest=good.copyOfRange(4,good.size)
        assertEquals(1,reader.feedPackets(rest,rest.size).size)
        if(!NativeApp.AVAILABLE){
            val automatic=FrameReader()
            assertEquals(1,automatic.feedPackets(part,part.size).size)
            assertFalse(automatic.lastBatchUsedRust)
        }
    }
    @Test fun malformedNativeBoundsAndProductionFallback(){
        requireNative()
        val p=frame(Cmd.DEVICE_INFO,byteArrayOf(1,0))
        assertEquals(-1,NativeApp.scanPackets(p,p.size+1,IntArray(2052)))
        assertEquals(-1,NativeApp.scanPackets(p,p.size,IntArray(2051)))
        val reader=FrameReader(false)
        assertEquals(1,reader.feedPackets(p,p.size).size)
        assertFalse(reader.lastBatchUsedRust)
    }
    @Test fun actualBatchReducesFrameCopiesAndMeasuresSamePackets(){
        requireNative()
        val p=frame(Cmd.BATTERY_READ,byteArrayOf(3,1,9,1,0,3,2,4,5))
        val stream=ByteArray(p.size*60){p[it%p.size]}
        fun run(batch:Boolean):Pair<Long,Int>{
            val reader=FrameReader()
            var count=0
            val start=System.nanoTime()
            repeat(2000){
                val packets=if(batch)reader.feedPackets(stream,stream.size) else reader.feed(stream,stream.size).mapNotNull(HuaweiPacket::parse)
                count+=packets.size
            }
            return (System.nanoTime()-start)/2000 to count
        }
        run(false);run(true)
        val old=run(false);val now=run(true)
        assertEquals(old.second,now.second)
        println("PACKET_BATCH_HOST_BENCH old native scan+parse ns/call=${old.first}, unified ns/call=${now.first}; 60 synthetic frames")
    }
}
