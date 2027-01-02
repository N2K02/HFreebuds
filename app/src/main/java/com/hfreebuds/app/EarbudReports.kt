package com.hfreebuds.app

internal data class AncReport(val mode: Int, val level: Int)
internal data class TapReport(val gesture: Gesture, val options: List<Int>?)

internal fun parseAncReport(packet: HuaweiPacket): AncReport? {
    if (packet.command != Cmd.ANC_READ) return null
    val value = packet.params[1]?.takeIf { it.size == 2 } ?: return null
    val code=numericReport(0,value[0].toInt(),value[1].u8(),0)
    return if(code!=null && code in 0..65535) AncReport(mode=code ushr 8,level=(code and 255)-128)
        else AncReport(mode = value[1].u8(), level = value[0].toInt())
}

internal fun parseTapReport(packet: HuaweiPacket): TapReport? {
    if (packet.command != Cmd.DOUBLE_TAP_READ && packet.command != Cmd.TRIPLE_TAP_READ) return null
    val gesture = decodeGesture(packet,1) ?: return null
    return TapReport(gesture,packet.params[3]?.takeIf { it.isNotEmpty() }?.map { it.toInt() })
}

private fun numericReport(kind:Int,a:Int,b:Int,c:Int):Int? =
    if(NativeApp.AVAILABLE)try{ NativeApp.numericReportNative(kind,a,b,c).takeIf{it>=-2 && it!=-1} }
        catch (_:LinkageError){null} catch (_:SecurityException){null} else null

/** All numeric gestures preserve signed byte values and missing fields. */
internal fun decodeGesture(packet:HuaweiPacket,kind:Int):Gesture? {
    val left=packet.byte(1)
    val right=packet.byte(2)
    val call=packet.byte(4)
    val code=numericReport(kind,left?:-129,right?:-129,call?:-129)
    if(code==-2)return null
    if(code!=null&&code>=0&&code ushr 27==0) {
        fun part(i:Int):Int?=(((code ushr (i*9)) and 511)-129).takeIf{it in -128..127}
        return Gesture(part(0),part(1),part(2))
    }
    if(left==null&&right==null&&(kind!=1||call==null))return null
    return Gesture(left,right,if(kind==3)null else call)
}
