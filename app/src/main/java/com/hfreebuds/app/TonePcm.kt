package com.hfreebuds.app

import kotlin.math.PI
import kotlin.math.sin

/** Pure 10 ms stereo PCM batch; never opens, owns or selects an audio route. */
internal object TonePcm {
    fun fill(out:ShortArray,start:Long,side:Int,gain:Float,allowNative:Boolean=true):Boolean {
        require(out.size==882 && start in 0..Long.MAX_VALUE-441 && side in 0..2 && gain.isFinite() && gain in 0f..0.85f)
        if(allowNative && NativeApp.AVAILABLE) {
            val ok=try{NativeApp.generateChirpNative(out,start,side,gain)==0}
                catch(_:LinkageError){false} catch(_:SecurityException){false}
            if(ok)return true
        }
        for(i in 0 until out.size/2) {
            val sample=start+i
            val pos=(sample%8820).toDouble()/8820
            val f=2400+1000*pos
            val value=if(pos<0.7)(sin(2*PI*f*sample/44100)*32767*gain).toInt().toShort() else 0.toShort()
            out[i*2]=if(side!=1)value else 0
            out[i*2+1]=if(side!=0)value else 0
        }
        return false
    }
}
