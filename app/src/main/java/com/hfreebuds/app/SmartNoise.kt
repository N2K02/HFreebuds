package com.hfreebuds.app

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.Calendar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the person picks in one part of the day. One vote per day, the last pick wins, so tapping
 * through the modes on the tile does not count as three choices. Old votes fade.
 */
internal data class NoiseHabit(
    val day: Int = -1,
    val before: List<Float> = NONE,
    val now: List<Float> = NONE,
) {
    fun learn(today: Int, mode: Int): NoiseHabit {
        if (mode !in 0 until MODES) return this
        val base = if (today == day) before else now
        return NoiseHabit(today, base, base.mapIndexed { i, w -> w * FADE + if (i == mode) 1f else 0f })
    }

    /** The mode to expect, or null until several days clearly agree. */
    fun expected(): Int? {
        val total = now.sum()
        val best = now.indices.maxByOrNull { now[it] } ?: return null
        return best.takeIf { total >= ENOUGH && now[it] / total >= CLEAR }
    }

    fun encode(): String = (listOf(day) + before + now).joinToString(",")

    companion object {
        const val MODES = 3
        private const val FADE = 0.85f
        /** Three agreeing days weigh 2.57. */
        private const val ENOUGH = 2.5f
        private const val CLEAR = 0.75f
        private val NONE = List(MODES) { 0f }

        fun decode(text: String?): NoiseHabit {
            val parts = text?.split(',') ?: return NoiseHabit()
            val day = parts.firstOrNull()?.toIntOrNull() ?: return NoiseHabit()
            val weights = parts.drop(1).map { it.toFloatOrNull()?.takeIf { w -> w.isFinite() && w >= 0f } ?: return NoiseHabit() }
            if (weights.size != MODES * 2) return NoiseHabit()
            return NoiseHabit(day, weights.take(MODES), weights.drop(MODES))
        }

        /** Four-hour parts of the day, weekdays and weekends apart. */
        fun slot(weekend: Boolean, hour: Int): Int = (if (weekend) 6 else 0) + hour.coerceIn(0, 23) / 4
    }
}

/** Learns on this phone only. It acts by itself only after the person turns it on. */
internal object SmartNoise {
    private const val HABITS = "noise_habits"
    private const val ENABLED = "smart_noise"
    private const val DECLINED = "smart_noise_declined"

    private fun settings(context: Context) = context.getSharedPreferences("hfreebuds", Context.MODE_PRIVATE)
    private fun habits(context: Context) = context.getSharedPreferences(HABITS, Context.MODE_PRIVATE)

    fun enabled(context: Context) = settings(context).getBoolean(ENABLED, false)
    fun setEnabled(context: Context, on: Boolean) =
        settings(context).edit().putBoolean(ENABLED, on).putBoolean(DECLINED, !on).apply()
    fun declined(context: Context) = settings(context).getBoolean(DECLINED, false)
    fun forget(context: Context) = habits(context).edit().clear().apply()

    private fun key(address: String, time: Calendar): String {
        val day = time.get(Calendar.DAY_OF_WEEK)
        return address + "/" + NoiseHabit.slot(day == Calendar.SATURDAY || day == Calendar.SUNDAY, time.get(Calendar.HOUR_OF_DAY))
    }

    fun learn(context: Context, address: String, mode: Int, time: Calendar = Calendar.getInstance()) {
        val key = key(address, time)
        val today = time.get(Calendar.YEAR) * 1000 + time.get(Calendar.DAY_OF_YEAR)
        val learned = NoiseHabit.decode(habits(context).getString(key, null)).learn(today, mode)
        habits(context).edit().putString(key, learned.encode()).apply()
    }

    fun expected(context: Context, address: String, time: Calendar = Calendar.getInstance()): Int? =
        NoiseHabit.decode(habits(context).getString(key(address, time), null)).expected()
}

/** Which mode to set when the earbuds connect, or null to leave them alone. */
internal fun smartNoiseChange(expected: Int?, current: Int?, awareness: Boolean): Int? =
    expected?.takeIf { current != null && it != current && (it != 2 || awareness) }

/**
 * Android delivers this one even when the app is closed. With Smart noise control on, it connects
 * for a few seconds, sets the usual mode, keeps the fresh battery reading for the tile, and lets go.
 */
class EarbudsConnectedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val app = context.applicationContext
        if (!SmartNoise.enabled(app) ||
            app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val device = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        } ?: return
        val address = app.getSharedPreferences("hfreebuds", Context.MODE_PRIVATE).getString("address", null)
        if (address == null || device.address != address) return
        Earbuds.init(app)
        Earbuds.expectSmartNoise(address)
        // The open app connects by itself and applies the mode on the way.
        if (Earbuds.screenOpen) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            val connectedBefore = Earbuds.isConnected
            try {
                withTimeoutOrNull(RECEIVER_LIMIT_MS) {
                    delay(RECONNECT_DELAYS_MS.first())
                    Earbuds.connect(address)
                    Earbuds.awaitSmartNoise()
                }
            } finally {
                Earbuds.cancelSmartNoise()
                if (!Earbuds.screenOpen && !connectedBefore) Earbuds.disconnect()
                pending.finish()
            }
        }
    }

    private companion object {
        /** Android gives a receiver ten seconds. */
        const val RECEIVER_LIMIT_MS = 9_000L
    }
}
