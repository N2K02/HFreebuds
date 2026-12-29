package com.hfreebuds.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Quick Settings tile: tap to cycle noise control (Off → Noise cancelling → Awareness when the
 * model has it). Connects for a moment if the app isn't open, then lets go again.
 */
class NoiseTileService : TileService() {
    // Not cancelled with the tile: closing the panel must not undo the tap. Each tap ends in seconds.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartListening() {
        super.onStartListening()
        render(Earbuds.state.value)
    }

    override fun onClick() {
        super.onClick()
        val allowed = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val address = getSharedPreferences("hfreebuds", Context.MODE_PRIVATE).getString("address", null)
        tileBlocker(allowed, address)?.let { qsTile?.apply { subtitle = it; updateTile() }; return }
        address ?: return
        Earbuds.init(this)
        Earbuds.holdForTile()
        Earbuds.holdSmartNoise(address)
        qsTile?.apply { subtitle = "Connecting…"; state = Tile.STATE_UNAVAILABLE; updateTile() }
        scope.launch {
            val active = Earbuds.state.value
            if ((active.address != address || active.link != Link.CONNECTED) && !Earbuds.screenOpen) {
                Earbuds.connect(address)
            }
            val s = withTimeoutOrNull(10_000) {
                Earbuds.state.first {
                    it.address == address && (it.link == Link.FAILED ||
                        it.link == Link.CONNECTED && it.ancMode != null)
                }
            }
            if (s == null || s.ancMode == null) {
                qsTile?.apply { subtitle = "Not connected"; state = Tile.STATE_INACTIVE; updateTile() }
                Earbuds.releaseAfterTile(address)
                return@launch
            }
            val modes = if (s.profile?.awareness == true) listOf(0, 1, 2) else listOf(0, 1)
            val next = modes[(modes.indexOf(s.ancMode).coerceAtLeast(0) + 1) % modes.size]
            Earbuds.setAnc(next, expectedAddress = address)
            delay(300)
            render(Earbuds.state.value)
            Earbuds.releaseAfterTile(address)
        }
    }

    private fun render(s: EarbudsState) {
        val tile = qsTile ?: return
        tile.label = "Noise control"
        val selected = getSharedPreferences("hfreebuds", Context.MODE_PRIVATE).getString("address", null)
        val mode = s.ancMode.takeIf { selected != null && s.address == selected && s.link == Link.CONNECTED }
        tile.subtitle = when (mode) {
            0 -> "Off"
            1 -> "Noise cancelling"
            2 -> "Awareness"
            else -> "Tap to switch"
        }
        tile.state = if (mode == 1 || mode == 2) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        tile.updateTile()
    }
}
