package com.hfreebuds.app

internal data class AncReport(val mode: Int, val level: Int)
internal data class TapReport(val gesture: Gesture, val options: List<Int>?)

internal fun parseAncReport(packet: HuaweiPacket): AncReport? {
    if (packet.command != Cmd.ANC_READ) return null
    val value = packet.params[1]?.takeIf { it.size == 2 } ?: return null
    return AncReport(mode = value[1].u8(), level = value[0].toInt())
}

internal fun parseTapReport(packet: HuaweiPacket): TapReport? {
    if (packet.command != Cmd.DOUBLE_TAP_READ && packet.command != Cmd.TRIPLE_TAP_READ) return null
    val left = packet.byte(1)
    val right = packet.byte(2)
    val inCall = packet.byte(4)
    if (left == null && right == null && inCall == null) return null
    return TapReport(Gesture(left, right, inCall),
        packet.params[3]?.takeIf { it.isNotEmpty() }?.map { it.toInt() })
}
