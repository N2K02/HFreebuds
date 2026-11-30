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
