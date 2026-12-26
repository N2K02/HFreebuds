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

internal const val LOW_BATTERY_PERCENT = 20

/** Low and not on charge: the only state worth a warning color. */
internal fun batteryIsLow(level: Int?, charging: Boolean) = level != null && level <= LOW_BATTERY_PERCENT && !charging
