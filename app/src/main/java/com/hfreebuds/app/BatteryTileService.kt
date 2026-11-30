package com.hfreebuds.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date

/**
 * Quick Settings tile: shows the last left / right / case battery reading. Tap to read it again
 * (connects for a moment if the app isn't open, then lets go).
 */
class BatteryTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watchJob: Job? = null
    private var releaseJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        render()
        // While the panel is open, follow live readings.
        watchJob?.cancel()
        watchJob = scope.launch { Earbuds.state.collect { if (it.battery != null) render() } }
    }

    override fun onStopListening() {
        watchJob?.cancel()
        watchJob = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    private fun selectedAddress() =
        getSharedPreferences("hfreebuds", Context.MODE_PRIVATE).getString("address", null)

    override fun onClick() {
        super.onClick()
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val address = selectedAddress() ?: return
        Earbuds.init(this)
        qsTile?.apply { subtitle = "Checking…"; updateTile() }
        scope.launch {
            val before = BatteryCache.load(this@BatteryTileService, address)?.second ?: 0L
            val initial = Earbuds.state.value
            if (initial.link == Link.CONNECTED && initial.address == address) Earbuds.refreshBattery(address)
            else if (!Earbuds.screenOpen) Earbuds.connect(address)

            val fresh = withTimeoutOrNull(10_000) {
                while (selectedAddress() == address) {
                    val state = Earbuds.state.value
                    if (state.link == Link.FAILED && state.address == address) break
                    if (state.link == Link.CONNECTED && state.address == address &&
                        (BatteryCache.load(this@BatteryTileService, address)?.second ?: 0L) > before
                    ) return@withTimeoutOrNull true
                    delay(200)
                }
                false
            } == true
            if (selectedAddress() == address) {
                val cached = BatteryCache.load(this@BatteryTileService, address)
                render(if (!fresh && cached == null) "Not connected" else null)
            } else render()
            releaseLater(address)
        }
    }

    /** Lets go of the earbuds after a while unless the app is open. */
    private fun releaseLater(address: String) {
        val release = Earbuds.idleRelease(address) ?: return
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(20_000)
            release()
        }
    }

    private fun render(note: String? = null) {
        val tile = qsTile ?: return
        val saved = selectedAddress()?.let { BatteryCache.load(this, it) }
        tile.label = "Earbuds battery"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_battery)
        tile.state = Tile.STATE_INACTIVE
        tile.subtitle = note ?: saved?.first?.let(BatteryCache::summary) ?: "Tap to check"
        tile.stateDescription = saved?.second?.let {
            "Checked " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it))
        }
        tile.updateTile()
    }
}

/** The last battery reading, kept so the tile can show it without connecting. */
object BatteryCache {
    private const val PREFS = "hfreebuds"

    fun save(context: Context, address: String, b: Battery) {
        val key = batteryCacheKey(address) ?: return
        if (b.left == null && b.right == null && b.case == null && b.global == null) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("${key}Left", b.left ?: -1)
            .putInt("${key}Right", b.right ?: -1)
            .putInt("${key}Case", b.case ?: -1)
            .putInt("${key}Global", b.global ?: -1)
            .putLong("${key}At", System.currentTimeMillis())
            .apply()
    }

    /** The reading and when it was taken, or null if there's none yet. */
    fun load(context: Context, address: String): Pair<Battery, Long>? {
        val key = batteryCacheKey(address) ?: return null
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = p.getLong("${key}At", 0L).takeIf { it > 0 } ?: return null
        fun level(key: String) = p.getInt(key, -1).takeIf { it in 0..100 }
        return Battery(
            left = level("${key}Left"),
            right = level("${key}Right"),
            case = level("${key}Case"),
            global = level("${key}Global"),
        ) to at
    }

    /** e.g. "L 80% · R 75% · Case 60%" (parts that weren't reported are left out). */
    fun summary(b: Battery): String? {
        val parts = listOfNotNull(
            b.left?.let { "L $it%" },
            b.right?.let { "R $it%" },
            b.case?.let { "Case $it%" },
        )
        return when {
            parts.isNotEmpty() -> parts.joinToString(" · ")
            b.global != null -> "${b.global}%"
            else -> null
        }
    }
}
