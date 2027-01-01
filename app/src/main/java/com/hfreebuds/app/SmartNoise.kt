package com.hfreebuds.app

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.Calendar
import java.time.LocalDate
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
    val day: Int = -1, // civil epoch day, not a packed year/day integer
    val before: List<Float> = NONE,
    val now: List<Float> = NONE,
) {
    fun learn(today: Int, mode: Int): NoiseHabit {
        if (mode !in 0 until MODES || today < 0) return this
        val input = (before + now).toFloatArray()
        val result = if (NativeApp.AVAILABLE) try {
            NativeApp.learnNoiseHabit(day, today, mode, input) == 0
        } catch (_: LinkageError) { false } else false
        return if (result) NoiseHabit(today, input.take(MODES), input.drop(MODES))
        else learnManaged(today, mode)
    }

    internal fun learnManaged(today: Int, mode: Int): NoiseHabit {
        if (mode !in 0 until MODES || today < 0) return this
        val gap = today.toLong() - day
        val base = when {
            day < 0 || gap < 0 || gap > MAX_AGE_DAYS -> NONE
            gap == 0L -> before
            else -> now.map { weight ->
                var aged = weight
                repeat(((gap - 1) / 7).toInt()) { aged *= FADE }
                aged
            }
        }
        return NoiseHabit(today, base, base.mapIndexed { i, w -> w * FADE + if (i == mode) 1f else 0f })
    }

    /** Unknown, stale or backward civil clock cannot auto-apply an old habit. */
    fun expected(today: Int = day): Int? {
        if(NativeApp.AVAILABLE&&now.size==MODES){
            val selected=try{NativeApp.expectedHabitNative(day,today,now[0],now[1],now[2])}
                catch (_:LinkageError){-2} catch (_:SecurityException){-2}
            if(selected in -1..2)return selected.takeIf{it>=0}
        }
        return expectedManaged(today)
    }

    internal fun expectedManaged(today:Int):Int? {
        val age = today.toLong() - day
        if (day < 0 || age !in 0..MAX_AGE_DAYS) return null
        val total = now.sum()
        val best = now.indices.maxByOrNull { now[it] } ?: return null
        return best.takeIf { total >= ENOUGH && now[it] / total >= CLEAR }
    }

    fun encode(): String = (listOf("v2", day) + before + now).joinToString(",")

    companion object {
        const val MODES = 3
        private const val FADE = 0.85f
        private const val ENOUGH = 2.5f
        private const val CLEAR = 0.75f
        private const val MAX_AGE_DAYS = 28L
        private val NONE = List(MODES) { 0f }

        fun civilDay(time: Calendar): Int =
            LocalDate.ofYearDay(time.get(Calendar.YEAR), time.get(Calendar.DAY_OF_YEAR)).toEpochDay().toInt()

        fun decode(text: String?): NoiseHabit {
            if (text == null || text.length > 256) return NoiseHabit()
            val parts = text.split(',')
            val versioned = parts.firstOrNull() == "v2"
            val data = if (versioned) parts.drop(1) else parts
            val stored = data.firstOrNull()?.toIntOrNull() ?: return NoiseHabit()
            val day = if (versioned) stored else runCatching {
                LocalDate.ofYearDay(stored / 1000, stored % 1000).toEpochDay().toInt()
            }.getOrElse { return NoiseHabit() }
            if (day < 0) return NoiseHabit()
            val weights = data.drop(1).map { it.toFloatOrNull()?.takeIf { w -> w.isFinite() && w in 0f..7f } ?: return NoiseHabit() }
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
    fun setEnabled(context: Context, on: Boolean) {
        settings(context).edit().putBoolean(ENABLED, on).putBoolean(DECLINED, !on).apply()
        if (!on) Earbuds.cancelSmartNoise()
    }
    fun declined(context: Context) = settings(context).getBoolean(DECLINED, false)
    fun forget(context: Context) = habits(context).edit().clear().apply()

    private fun key(address: String, time: Calendar): String {
        val day = time.get(Calendar.DAY_OF_WEEK)
        return address + "/" + NoiseHabit.slot(day == Calendar.SATURDAY || day == Calendar.SUNDAY, time.get(Calendar.HOUR_OF_DAY))
    }

    fun learn(context: Context, address: String, mode: Int, time: Calendar = Calendar.getInstance()) {
        val key = key(address, time)
        val today = NoiseHabit.civilDay(time)
        val learned = NoiseHabit.decode(habits(context).getString(key, null)).learn(today, mode)
        habits(context).edit().putString(key, learned.encode()).apply()
    }

    fun expected(context: Context, address: String, time: Calendar = Calendar.getInstance()): Int? =
        NoiseHabit.decode(habits(context).getString(key(address, time), null)).expected(NoiseHabit.civilDay(time))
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
                Earbuds.releaseAfterSmartNoise(openedHere = !connectedBefore)
                pending.finish()
            }
        }
    }

    private companion object {
        /** Android gives a receiver ten seconds. */
        const val RECEIVER_LIMIT_MS = 9_000L
    }
}
