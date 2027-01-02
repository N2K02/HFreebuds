package com.hfreebuds.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class NativeOutgoingFrameTest {
    @Test fun exactWireAcrossUniqueTypesLargeFramesAndEmptyRequests() {
        val rng=Random(220)
        val cases=mutableListOf(HuaweiPacket.read(0x2b10,1,2),HuaweiPacket.write(0x2b10,1 to true))
        for (n in 0..256) {
            val params=LinkedHashMap<Int,ByteArray>()
            repeat(n){ i->params[i]=ByteArray(rng.nextInt(0,9)){rng.nextInt(256).toByte()} }
            cases+=HuaweiPacket(rng.nextInt(65536),params)
        }
        val max=LinkedHashMap<Int,ByteArray>(); var bytes=4093;var tag=0
        while(bytes>0) {val count=minOf(255,bytes-2);max[tag++]=ByteArray(count){rng.nextInt(256).toByte()};bytes-=count+2}
        cases+=HuaweiPacket(0xffff,max)
        for(p in cases){
            val a=p.toBytesManaged()
            val b=p.toBytes()
            assertArrayEquals(a,b)
            if(java.lang.Boolean.getBoolean("n2k02.native.required")) assertTrue(p.lastEncodingUsedRust)
            val decoded=FrameReader().feedPackets(b,b.size).single()
            assertEquals(p.command,decoded.command)
            assertEquals(p.params.keys.toList(),decoded.params.keys.toList())
            p.params.forEach { (k,v)-> assertArrayEquals(v,decoded.params[k]) }
        }
        assertArrayEquals(byteArrayOf(0x5a,0,6,0,0x2b,0x10,1,1,1,0xa9.toByte(),0x56),
            HuaweiPacket.write(0x2b10,1 to true).toBytes())
    }
    @Test fun malformedAndInvalidInputNeverPartiallyFrames() {
        val invalid=HuaweiPacket(-1)
        assertThrows(IllegalArgumentException::class.java){invalid.toBytes()}
        assertThrows(IllegalArgumentException::class.java){HuaweiPacket(1,linkedMapOf(1 to ByteArray(256))).toBytes()}
        if (!NativeApp.AVAILABLE) return
        for(f in listOf(ByteArray(7),ByteArray(4102),byteArrayOf(0,0,0,0,0,0,1,2,9,0,0),
            byteArrayOf(0,0,0,0,0,0,1,0,1,0,0,0))) {
            val original=f.clone();assertEquals(-1,NativeApp.completeFrame(f,1));assertArrayEquals(original,f)
        }
    }
    @Test fun measureSmallAndLargeCompleteWireFrames() {
        if (!NativeApp.AVAILABLE) return
        val small=HuaweiPacket.read(0x2b10,1,2,3)
        val large=HuaweiPacket(0x2b10,LinkedHashMap<Int,ByteArray>().apply{repeat(12){put(it,ByteArray(250){4})}})
        val bean=java.lang.management.ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val id=Thread.currentThread().id
        for(p in listOf(small,large)){
            val expected=p.toBytesManaged()
            repeat(5000){p.toBytes();p.toBytesManaged()}
            fun sample(native:Boolean): Pair<Long,Long>{
                val begin=bean?.currentThreadCpuTime ?: System.nanoTime()
                val alloc=bean?.getThreadAllocatedBytes(id) ?: 0
                repeat(8000){check((if(native)p.toBytes() else p.toBytesManaged()).contentEquals(expected))}
                return ((bean?.currentThreadCpuTime ?: System.nanoTime())-begin)/8000 to
                    ((bean?.getThreadAllocatedBytes(id) ?: 0)-alloc)/8000
            }
            println("HFreebuds outgoing ${expected.size}B host CPU ns/frame and JVM bytes/frame Kotlin=${sample(false)} Rust=${sample(true)}")
        }
    }
}
