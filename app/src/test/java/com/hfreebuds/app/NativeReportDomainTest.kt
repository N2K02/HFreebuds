package com.hfreebuds.app

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.random.Random
import java.lang.management.ManagementFactory

class NativeReportDomainTest {
    private fun requireNative(){
        if(java.lang.Boolean.getBoolean("n2k02.native.required"))assertTrue(NativeApp.AVAILABLE)
        else assumeTrue(NativeApp.AVAILABLE)
    }
    @Test fun batteryFoldExactForPartialAndMalformedReports() {
        requireNative()
        val rng=Random(773)
        var old=Battery()
        repeat(12000){
            fun bytes():ByteArray?=if(rng.nextBoolean()) null else rng.nextBytes(rng.nextInt(7))
            val g=bytes();val l=bytes();val c=bytes();val tws=rng.nextBoolean()
            val expected=mergeBatteryManaged(old,g,l,c,tws)
            val native=BatteryReportDecoder.mergeNative(old,g,l,c,tws)
            assertEquals(expected,native)
            assertEquals(expected,mergeBattery(old,g,l,c,tws))
            old=expected
        }
        assertNull(BatteryReportDecoder.mergeNative(Battery(left=-5),null,null,null,false))
        assertEquals(-1L,NativeApp.mergeBatteryNative(511,0,-1,0))
        assertEquals(-1L,NativeApp.mergeBatteryNative(0,-1,-1,8))
    }

    @Test fun numericReportSignedAndMissingSemantics() {
        requireNative()
        for (kind in 1..3) for(a in listOf(-129,-128,-1,0,127)) for(b in listOf(-129,-1,2)) for(c in listOf(-129,-1,127)){
            val params=linkedMapOf<Int,ByteArray>()
            for((k,v) in listOf(1 to a,2 to b,4 to c))if(v!=-129)params[k]=byteArrayOf(v.toByte())
            val p=HuaweiPacket(Cmd.DOUBLE_TAP_READ,params)
            val expected=if(a==-129&&b==-129&&(kind!=1||c==-129))null
                else Gesture(a.takeUnless{it==-129},b.takeUnless{it==-129},c.takeUnless{it==-129||kind==3})
            assertEquals(expected,decodeGesture(p,kind))
        }
        assertEquals(-1,NativeApp.numericReportNative(0,-129,0,0))
    }

    @Test fun completeSmartTurnTracesMatchManagedConsentAndManualPicks() {
        requireNative()
        val rng=Random(909)
        var time=0L
        val a=SmartNoiseTurn(false){time}
        val b=SmartNoiseTurn{time}
        val addresses=listOf("AA:AA:AA:AA:AA:AA","BB:BB:BB:BB:BB:BB","bb:bb:bb:bb:bb:bb")
        repeat(6000){
            time+=rng.nextLong(0,60000)
            val address=addresses[rng.nextInt(addresses.size)]
            val mode=rng.nextInt(3)
            when(rng.nextInt(7)){
                0->{a.expect(address,mode);b.expect(address,mode)}
                1->{a.reported(address,mode);b.reported(address,mode)}
                2->{a.personChose(address);b.personChose(address)}
                3->{val allowed=rng.nextBoolean();assertEquals(a.claim(address){allowed},b.claim(address){allowed})}
                4->{a.end();b.end()}
                5->{a.expect(address);b.expect(address)}
                6->assertEquals(a.stillClaimed(address),b.stillClaimed(address))
            }
            for(addr in addresses){
                assertEquals(a.isOpen(addr),b.isOpen(addr));assertEquals(a.stillClaimed(addr),b.stillClaimed(addr))
            }
        }
        for(day in 0..28){
            val state=NoiseHabit(day=day,now=listOf(3.0f,0.0f,0.0f))
            assertEquals(state.expectedManaged(day+28),state.expected(day+28))
            assertEquals(state.expectedManaged(day+29),state.expected(day+29))
        }
    }

    @Test fun modelRecognitionMatchesManagedCatalog(){
        requireNative()
        val rng=Random(272)
        val keys=DeviceProfile.all.flatMap{it.keys}
        val packed=keys.joinToString("|")
        repeat(2000){i->
            val key=keys[rng.nextInt(keys.size)]
            val decorated=key.map{if(rng.nextBoolean())it.uppercaseChar()else it}
                .joinToString(if(i%3==0)" -" else "")
            val name=when(i%5){
                0->"HUAWEI $decorated"
                1->"$decorated ${keys[rng.nextInt(keys.size)]}"
                2->"unknown $i"
                3->"HONOR $decorated"
                else->decorated
            }
            val normalized=name.lowercase().filter{it.isLetterOrDigit()}
            val expected=keys.indices.filter{normalized.contains(keys[it])}.maxByOrNull{keys[it].length}?:-1
            assertEquals(expected,NativeApp.matchProfileNative(name,packed))
            assertEquals(DeviceProfile.forName(name,false),DeviceProfile.forName(name))
        }
        for(name in listOf(null,"É FreeBuds 5i","FreeBuds 5i\uD800","x".repeat(257)+"freebuds5")){
            assertEquals(DeviceProfile.forName(name,false),DeviceProfile.forName(name))
        }
        assertEquals(-2,NativeApp.matchProfileNative("é",packed))
        assertEquals(-2,NativeApp.matchProfileNative("freebuds5","freebuds5||freebuds5i"))
        assertEquals(-2,NativeApp.matchProfileNative("a".repeat(257),packed))
    }

    @Test fun chirpNativeMatchesManagedStereoAndSilence(){
        requireNative()
        val managed=ShortArray(882);val actual=ShortArray(882)
        val rng=Random(831)
        repeat(500){i->
            val start=if(i<8) listOf(0L,6173L,6174L,8819L,8820L,8821L,44100L,2646000L)[i]
                else rng.nextLong(44_100L*60*120)
            val gain=listOf(0f,0.10f,0.35f,0.85f)[i%4]
            for(side in 0..2){
                TonePcm.fill(managed,start,side,gain,false)
                assertEquals(0,NativeApp.generateChirpNative(actual,start,side,gain))
                for(j in actual.indices)
                    assertTrue("sample $start/$j",kotlin.math.abs(actual[j].toInt()-managed[j].toInt())<=1)
                assertTrue(TonePcm.fill(actual,start,side,gain))
            }
        }
        actual.fill(7)
        assertEquals(-1,NativeApp.generateChirpNative(actual,0,3,0.35f))
        assertEquals(-1,NativeApp.generateChirpNative(actual,0,2,Float.NaN))
        assertEquals(-1,NativeApp.generateChirpNative(actual,Long.MAX_VALUE,2,0.35f))
        assertArrayEquals(ShortArray(882){7},actual)
    }

    @Test fun batteryFoldHostBenchmarkIncludingPackingAndJni() {
        requireNative()
        val old=Battery(44,55,66,77,true,false,false)
        val l=byteArrayOf(80,90,40);val c=byteArrayOf(1,0,1)
        val cpu=ManagementFactory.getThreadMXBean();val alloc=cpu as? com.sun.management.ThreadMXBean
        fun run(native:Boolean):Triple<Long,Long,Int>{
            var sum=0
            val t=cpu.currentThreadCpuTime;val m=alloc?.currentThreadAllocatedBytes?:-1
            repeat(50000){
                val n=if(native)BatteryReportDecoder.mergeNative(old,null,l,c,true)!! else mergeBatteryManaged(old,null,l,c,true)
                sum+=n.left?:0
            }
            return Triple((cpu.currentThreadCpuTime-t)/50000,((alloc?.currentThreadAllocatedBytes?:-1)-m)/50000,sum)
        }
        run(false);run(true)
        val a=run(false);val b=run(true)
        assertEquals(a.third,b.third)
        println("BATTERY_FOLD_HOST_BENCH Kotlin CPU ns/op=${a.first}, JVM B/op=${a.second}; Rust JNI CPU ns/op=${b.first}, JVM B/op=${b.second}; no hardware gain claim")
    }
}
