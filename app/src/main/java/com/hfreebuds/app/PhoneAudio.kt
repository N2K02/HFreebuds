package com.hfreebuds.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import java.io.IOException
import kotlin.math.PI
import kotlin.math.sin

/**
 * Find my earbuds: plays a loud chirping tone on the left, right or both earbuds.
 * It goes out through the phone's media audio, so it works while they're connected.
 * The same tone checks left/right balance.
 */
object FindTone {
    enum class Side { LEFT, RIGHT, BOTH }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private val ownership = ToneOwnership()
    private var job: Job? = null
    private val _playing = MutableStateFlow<Side?>(null)
    val playing: StateFlow<Side?> = _playing
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private fun owns(token: Long): Boolean = synchronized(lock) { ownership.owns(token) }

    val routeVerificationAvailable get() = supportsVerifiedAudioRoute(Build.VERSION.SDK_INT)

    private fun matches(device: AudioDeviceInfo?, address: String): Boolean {
        if (device == null || Build.VERSION.SDK_INT < 28) return false
        val bluetooth = device.type in listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
        )
        return isSelectedAudioRoute(address, device.address, bluetooth)
    }

    /** Play only after the selected pair is verified as the track's actual media route. */
    fun play(context: Context, side: Side, seconds: Int = 60, rising: Boolean = true) {
        val active = Earbuds.state.value
        val address = active.address?.takeIf { active.link == Link.CONNECTED }
        synchronized(lock) {
            job?.cancel()
            job = null
            val token = ownership.replace()
            _playing.value = null
            _error.value = null
            if (!routeVerificationAvailable) {
                _error.value = TONE_UNAVAILABLE_MESSAGE
                return
            }
            if (address == null) {
                _error.value = "Connect your earbuds first."
                return
            }
            _playing.value = side
            job = scope.launch(start = CoroutineStart.LAZY) {
                var track: AudioTrack? = null
                try {
                    val manager = context.getSystemService(AudioManager::class.java)
                    val preferred = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        .firstOrNull { matches(it, address) }
                    val rate = 44_100
                    val format = AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                    val minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT)
                    val output = AudioTrack.Builder()
                        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                        .setAudioFormat(format).setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(maxOf(minimum, rate / 10 * 4)).build()
                    track = output
                    if (preferred != null) output.setPreferredDevice(preferred)
                    if (!owns(token)) return@launch
                    output.play()
                    val silence = ShortArray(rate / 100 * 2)
                    val routeDeadline = SystemClock.elapsedRealtime() + 900
                    fun rightRoute(): Boolean {
                        val current = Earbuds.state.value
                        return current.link == Link.CONNECTED && current.address == address &&
                            matches(output.routedDevice, address)
                    }
                    // Some Android routes are not reported until the track receives PCM.
                    // Prime with silence only. Never use the speaker as a fallback.
                    while (toneStep(isActive && owns(token), rightRoute(),
                            SystemClock.elapsedRealtime() < routeDeadline) == ToneStep.PRIME_SILENTLY
                    ) {
                        if (output.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING) < 0) break
                        delay(15)
                    }
                    if (!isActive || !owns(token)) return@launch
                    if (!rightRoute()) {
                        synchronized(lock) {
                            if (ownership.owns(token)) _error.value = "Select these earbuds as your media output and try again."
                        }
                        return@launch
                    }
                    val chunk = ShortArray(rate / 100 * 2) // 10 ms stereo
                    val started = SystemClock.elapsedRealtime()
                    val duration = seconds.coerceAtLeast(1) * 1000L
                    var sample = 0L
                    var offset = chunk.size
                    while (isActive && owns(token) && SystemClock.elapsedRealtime() - started < duration) {
                        if (toneStep(isActive && owns(token), rightRoute(), false) != ToneStep.PLAY) {
                            synchronized(lock) {
                                if (ownership.owns(token)) _error.value = "Media output changed. Sound stopped."
                            }
                            break
                        }
                        if (offset >= chunk.size) {
                            val elapsed = (SystemClock.elapsedRealtime() - started).toFloat() / duration
                            val gain = if (rising) (0.10f + elapsed * 3f).coerceAtMost(0.85f) else 0.35f
                            for (i in 0 until chunk.size / 2) {
                                val pos = (sample % (rate / 5)).toDouble() / (rate / 5)
                                val f = 2400 + 1000 * pos
                                val value = if (pos < 0.7) (sin(2 * PI * f * sample / rate) * 32767 * gain).toInt().toShort() else 0.toShort()
                                chunk[i * 2] = if (side != Side.RIGHT) value else 0.toShort()
                                chunk[i * 2 + 1] = if (side != Side.LEFT) value else 0.toShort()
                                sample++
                            }
                            offset = 0
                        }
                        val written = output.write(chunk, offset, chunk.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                        if (written < 0) throw IOException("AudioTrack write: $written")
                        offset += written
                        if (written == 0) delay(5)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    synchronized(lock) {
                        if (ownership.owns(token)) _error.value = "Couldn’t play the sound."
                    }
                } finally {
                    // Pause and flush before release so queued chirps are not drained on Stop.
                    track?.let {
                        runCatching { it.pause() }
                        runCatching { it.flush() }
                        runCatching { it.release() }
                    }
                    synchronized(lock) {
                        if (ownership.owns(token)) {
                            job = null
                            _playing.value = null
                        }
                    }
                }
            }.also { it.start() }
        }
    }

    fun stop() = synchronized(lock) {
        ownership.invalidate()
        job?.cancel()
        job = null
        _playing.value = null
        _error.value = null
    }
}

/** What the phone is sending to the earbuds: Bluetooth codec, sample rate, bit depth, LDAC mode. */
data class CodecInfo(val codec: String, val sampleRate: String?, val bits: String?, val ldacMode: String?)

object PhoneCodec {
    /** Why the last read gave nothing, shown in the app. */
    @Volatile var lastError: String? = null

    private var exempted = false
    private fun allowBluetoothReflection() {
        if (exempted) return
        exempted = true
        runCatching { org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("Landroid/bluetooth/") }
    }

    /**
     * Reads the active A2DP codec. Android lets apps read it but only system apps change it,
     * so changing goes through Developer options. Never throws; null if unknown.
     */
    @SuppressLint("MissingPermission")
    suspend fun read(context: Context, address: String?): CodecInfo? {
        lastError = null
        allowBluetoothReflection()
        val bm = context.getSystemService(BluetoothManager::class.java) ?: run { lastError = "no Bluetooth"; return null }
        val a2dp = suspendCancellableCoroutine<BluetoothA2dp?> { cont ->
            val ok = bm.adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (cont.isActive) cont.resume(proxy as BluetoothA2dp)
                }
                override fun onServiceDisconnected(profile: Int) {
                    if (cont.isActive) cont.resume(null)
                }
            }, BluetoothProfile.A2DP)
            if (!ok && cont.isActive) cont.resume(null)
        } ?: return null
        return try {
            val device: BluetoothDevice = a2dp.connectedDevices.firstOrNull { address == null || it.address == address }
                ?: run { lastError = "earbuds not connected for audio"; return null }
            val status = a2dp.javaClass.getMethod("getCodecStatus", BluetoothDevice::class.java).invoke(a2dp, device)
                ?: run { lastError = "Android returned no codec status"; return null }
            val config = status.javaClass.getMethod("getCodecConfig").invoke(status)
                ?: run { lastError = "no codec config"; return null }
            fun int(m: String) = runCatching { config.javaClass.getMethod(m).invoke(config) as Number }.getOrNull()
            val type = int("getCodecType")?.toInt()
            val codec = when (type) {
                0 -> "SBC"; 1 -> "AAC"; 2 -> "aptX"; 3 -> "aptX HD"; 4 -> "LDAC"; 5 -> "LC3"; 6 -> "Opus"
                else -> "Codec $type"
            }
            val rate = when (int("getSampleRate")?.toInt()) {
                0x1 -> "44.1 kHz"; 0x2 -> "48 kHz"; 0x4 -> "88.2 kHz"; 0x8 -> "96 kHz"; 0x10 -> "176.4 kHz"; 0x20 -> "192 kHz"
                else -> null
            }
            val bits = when (int("getBitsPerSample")?.toInt()) {
                0x1 -> "16-bit"; 0x2 -> "24-bit"; 0x4 -> "32-bit"; else -> null
            }
            val ldac = if (type == 4) when (int("getCodecSpecific1")?.toLong()) {
                1000L -> "Best audio quality (990 kbps)"
                1001L -> "Balanced (660 kbps)"
                1002L -> "Best connection (330 kbps)"
                1003L -> "Adaptive"
                else -> null
            } else null
            CodecInfo(codec, rate, bits, ldac)
        } catch (e: Throwable) {
            lastError = (e.cause ?: e).let { it.javaClass.simpleName + (it.message?.let { m -> ": " + m.take(60) } ?: "") }
            null
        } finally {
            runCatching { bm.adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp) }
        }
    }
}
