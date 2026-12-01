package com.hfreebuds.app

import java.util.Locale

private val bluetoothAddress = Regex("[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}")

internal fun batteryCacheKey(address: String): String? =
    address.takeIf(bluetoothAddress::matches)?.uppercase(Locale.ROOT)?.let { "battery:$it:" }

internal fun isSelectedAudioRoute(expectedAddress: String, routedAddress: String?, bluetooth: Boolean): Boolean {
    val selected = batteryCacheKey(expectedAddress) ?: return false
    return bluetooth && routedAddress != null && selected == batteryCacheKey(routedAddress)
}

/** Call under the owning player's lock when publishing state. */
internal class ToneOwnership {
    private var generation = 0L
    fun replace(): Long = ++generation
    fun owns(token: Long): Boolean = generation == token
    fun invalidate() { generation++ }
}

internal const val TONE_UNAVAILABLE_MESSAGE = "Earbud test sounds need Android 9 or newer to verify the audio output."
internal fun supportsVerifiedAudioRoute(sdk: Int) = sdk >= 28

internal enum class ToneStep { PRIME_SILENTLY, PLAY, STOP }
internal fun toneStep(active: Boolean, matchingRoute: Boolean, priming: Boolean): ToneStep = when {
    !active -> ToneStep.STOP
    matchingRoute -> ToneStep.PLAY
    priming -> ToneStep.PRIME_SILENTLY
    else -> ToneStep.STOP
}
