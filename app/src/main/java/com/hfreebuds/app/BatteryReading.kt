package com.hfreebuds.app

internal fun encodeBatteryReading(address: String, battery: Battery, at: Long): Map<String, Number>? {
    val key = batteryCacheKey(address) ?: return null
    if (listOf(battery.left, battery.right, battery.case, battery.global).none { it != null && it in 0..100 } || at <= 0) return null
    return mapOf<String, Number>(
        "${key}Left" to (battery.left ?: -1), "${key}Right" to (battery.right ?: -1),
        "${key}Case" to (battery.case ?: -1), "${key}Global" to (battery.global ?: -1), "${key}At" to at,
    )
}

internal fun decodeBatteryReading(
    address: String, readInt: (String) -> Int, readLong: (String) -> Long,
): Pair<Battery, Long>? {
    val key = batteryCacheKey(address) ?: return null
    val at = readLong("${key}At").takeIf { it > 0 } ?: return null
    fun read(part: String) = readInt(key + part).takeIf { it in 0..100 }
    return Battery(left = read("Left"), right = read("Right"), case = read("Case"), global = read("Global")) to at
}

internal data class BatteryTileDisplay(val subtitle: String, val checkedAt: Long?)

internal fun batteryTileDisplay(
    selectedAddress: String?, note: String? = null, load: (String) -> Pair<Battery, Long>?,
): BatteryTileDisplay {
    val reading = selectedAddress?.let(load)
    val subtitle = reading?.first?.let { b ->
        val parts = listOfNotNull(b.left?.let { "L $it%" }, b.right?.let { "R $it%" }, b.case?.let { "Case $it%" })
        if (parts.isNotEmpty()) parts.joinToString(" · ") else b.global?.let { "$it%" }
    }
    return BatteryTileDisplay(note ?: subtitle ?: "Tap to check", reading?.second)
}

/** Folds one battery packet into the last reading. A part the packet leaves out keeps its value. */
internal fun mergeBattery(
    previous: Battery?, global: ByteArray?, levels: ByteArray?, charging: ByteArray?, tws: Boolean,
): Battery {
    val old = previous ?: Battery()
    return BatteryReportDecoder.mergeNative(old,global,levels,charging,tws)
        ?: mergeBatteryManaged(old,global,levels,charging,tws)
}
internal fun mergeBatteryManaged(
    old: Battery,global: ByteArray?,levels:ByteArray?,charging:ByteArray?,tws:Boolean,
):Battery{
    val parts = levels?.takeIf { tws && it.size >= 3 }
    fun level(index: Int, before: Int?) = if (parts != null) parts[index].u8().takeIf { it in 1..100 } else before
    fun flag(index: Int, before: Boolean) = charging?.getOrNull(index)?.let { it.toInt() == 1 } ?: before
    return Battery(
        global = global?.takeIf { it.size == 1 }?.get(0)?.u8() ?: old.global,
        left = level(0, old.left), right = level(1, old.right), case = level(2, old.case),
        leftCharging = flag(0, old.leftCharging), rightCharging = flag(1, old.rightCharging),
        caseCharging = flag(2, old.caseCharging),
    )
}

/** Actual app report entry, with fixed numeric packing and no address/device identity. */
internal object BatteryReportDecoder {
    @JvmStatic fun mergeNative(old:Battery,global:ByteArray?,levels:ByteArray?,charging:ByteArray?,tws:Boolean):Battery? {
        if(!NativeApp.AVAILABLE)return null
        var packed=0L
        fun pack(value:Int?,index:Int):Boolean {
            if(value!=null&&value !in 0..255)return false
            packed=packed or (((value?:-1)+1).toLong() shl (9*index))
            return true
        }
        if(!pack(old.left,0)||!pack(old.right,1)||!pack(old.case,2)||!pack(old.global,3))return null
        if(old.leftCharging)packed=packed or (1L shl 36)
        if(old.rightCharging)packed=packed or (1L shl 37)
        if(old.caseCharging)packed=packed or (1L shl 38)
        val g=if(global?.size==1)global[0].u8() else -1
        val l=if(tws&&levels!=null&&levels.size>=3)
            levels[0].u8() or (levels[1].u8() shl 8) or (levels[2].u8() shl 16) else -1
        var c=0
        for(i in 0..2)if(charging!=null&&i<charging.size){
            c=c or (1 shl i)
            if(charging[i].toInt()==1)c=c or (1 shl (3+i))
        }
        val result=try{NativeApp.mergeBatteryNative(packed,g,l,c)}
            catch (_:LinkageError){-1L} catch (_:SecurityException){-1L}
        if(result<0||result ushr 39!=0L)return null
        for(i in 0..3)if(((result ushr (9*i)) and 511)>256)return null
        fun value(i:Int):Int?=(((result ushr (9*i)) and 511).toInt()-1).takeIf{it>=0}
        return Battery(value(0),value(1),value(2),value(3),result and (1L shl 36)!=0L,
            result and (1L shl 37)!=0L,result and (1L shl 38)!=0L)
    }
}
