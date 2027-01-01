package com.hfreebuds.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.util.Log
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Left / right / case battery. null = not reported (e.g. earbud in the case with the lid closed). */
data class Battery(
    val left: Int? = null, val right: Int? = null, val case: Int? = null, val global: Int? = null,
    val leftCharging: Boolean = false, val rightCharging: Boolean = false, val caseCharging: Boolean = false,
)

data class Gesture(val left: Int? = null, val right: Int? = null, val inCall: Int? = null)

data class DualDevice(
    val mac: String, val name: String, val connected: Boolean, val playing: Boolean,
    val preferred: Boolean, val autoConnect: Boolean?,
)

data class DeviceInfo(
    val model: String? = null, val subModel: String? = null, val hardware: String? = null,
    val firmware: String? = null, val serial: String? = null, val leftSerial: String? = null,
    val rightSerial: String? = null,
)

enum class Link { DISCONNECTED, CONNECTING, CONNECTED, FAILED }

/** Everything the app knows about the connected earbuds. null = not supported / not answered. */
data class EarbudsState(
    val link: Link = Link.DISCONNECTED,
    val error: String? = null,
    val deviceName: String? = null,
    val address: String? = null,
    val profile: DeviceProfile? = null,
    val battery: Battery? = null,
    val inEar: Boolean? = null,
    /** 0 off, 1 noise cancelling, 2 awareness. */
    val ancMode: Int? = null,
    val ancLevel: Int? = null,
    val autoPause: Boolean? = null,
    /** true = sound quality first (HD / LDAC), false = connection first. */
    val hdAudio: Boolean? = null,
    val hdCalls: Boolean? = null,
    val hdCallsPending: Boolean = false,
    val lowLatency: Boolean? = null,
    val eqPreset: Int? = null,
    val eqAvailable: List<Int>? = null,
    val doubleTap: Gesture? = null,
    val doubleTapOptions: List<Int>? = null,
    val tripleTap: Gesture? = null,
    val tripleTapOptions: List<Int>? = null,
    val longTap: Gesture? = null,
    val longTapAnc: Gesture? = null,
    val swipe: Int? = null,
    val languages: List<String>? = null,
    val dualEnabled: Boolean? = null,
    val dualDevices: List<DualDevice>? = null,
    val info: DeviceInfo? = null,
    val productIdentity: ProductIdentity? = null,
)

/**
 * The connection to one pair of earbuds: an RFCOMM socket, a reader thread that turns bytes
 * into packets, request/answer matching, and [state] for the UI. One instance for the app.
 */
object Earbuds {
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(EarbudsState())
    val state: StateFlow<EarbudsState> = _state


    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var connectingSocket: BluetoothSocket? = null
    private var readerJob: Job? = null
    private var connectJob: Job? = null
    private var releaseJob: Job? = null
    /** From a tile tap until its link is let go. */
    private var tileHolds = false
    private val connectionLock = Any()
    private val connectionAttempt = LatestConnection()
    private val writeLock = Mutex()
    private val waiting = SessionReplies<BluetoothSocket, HuaweiPacket>()
    private val dualRows = ConcurrentHashMap<Int, DualDevice>()
    private var dualCount = 0
    private val voiceLanguageLock = Any()
    private var englishVoiceRequestSocket: BluetoothSocket? = null
    private lateinit var app: Context

    fun init(context: Context) {
        app = context.applicationContext
    }

    /** Off unless chosen: requesting English replaces whatever language the earbuds were set to. */
    var autoEnglish: Boolean
        get() = prefs.getBoolean("auto_english", false)
        set(value) = prefs.edit().putBoolean("auto_english", value).apply()

    /** The voice prompt language picked in the app for this device; the earbuds don't report theirs. */
    fun savedLanguage(address: String?): String? = prefs.getString("language_$address", null)

    private fun saveLanguage(address: String, locale: String) = prefs.edit().putString("language_$address", locale).apply()

    private val prefs get() = app.getSharedPreferences("hfreebuds", Context.MODE_PRIVATE)

    private fun log(line: String) {
        AppLog.add("BT", line)
    }

    val isConnected get() = _state.value.link == Link.CONNECTED

    /** True while the app screen is open (the Quick Settings tile then leaves the link alone). */
    @Volatile
    var screenOpen = false

    // ---------------------------------------------------------------- connection

    @SuppressLint("MissingPermission")
    fun connect(address: String) {
        synchronized(connectionLock) {
            if (sessionTarget(address) != null || connectionAttempt.pendingAddress == address) return
            disconnect()
            val attempt = connectionAttempt.start(address)
            _state.value = EarbudsState(link = Link.CONNECTING, address = address)
            connectJob = scope.launch(start = CoroutineStart.LAZY) {
                val device = runCatching {
                    app.getSystemService(BluetoothManager::class.java).adapter?.getRemoteDevice(address)
                }.getOrNull()
                if (device == null) {
                    failConnection(attempt, "Unknown device")
                    return@launch
                }
                val name = runCatching { device.alias ?: device.name }.getOrNull()
                val profile = DeviceProfile.forName(runCatching { device.name }.getOrNull() ?: name)
                synchronized(connectionLock) {
                    if (!connectionAttempt.owns(attempt)) return@launch
                    _state.value = EarbudsState(link = Link.CONNECTING, deviceName = name, address = address, profile = profile)
                }
                log("Connecting to $name ($address) as ${profile.name}")
                val sock = openSocket(device, attempt)
                if (sock == null) {
                    failConnection(attempt, "Couldn't reach the earbuds. Make sure they're out of the case and connected to this phone.")
                    return@launch
                }
                // A cancelled connect can unblock after socket.close().
                if (!currentCoroutineContext().isActive) {
                    runCatching { sock.close() }
                    return@launch
                }
                synchronized(connectionLock) {
                    if (!connectionAttempt.finish(attempt)) {
                        runCatching { sock.close() }
                        return@launch
                    }
                    socket = sock
                    _state.update { it.copy(link = Link.CONNECTED, error = null) }
                    log("Connected")
                    readerJob = scope.launch { readLoop(sock) }
                    scope.launch { refreshAll(sock) }
                }
            }.also { it.start() }
        }
    }

    private fun failConnection(attempt: Long, message: String): Unit = synchronized(connectionLock) {
        if (connectionAttempt.finish(attempt)) {
            _state.update { it.copy(link = Link.FAILED, error = message) }
        }
    }

    /** Tries the standard serial-port service first, then the fixed channel some models use. */
    @SuppressLint("MissingPermission")
    private fun openSocket(device: BluetoothDevice, attempt: Long): BluetoothSocket? {
        val attempts = listOf<Pair<String, () -> BluetoothSocket>>(
            "SPP secure" to { device.createRfcommSocketToServiceRecord(SPP) },
            "SPP insecure" to { device.createInsecureRfcommSocketToServiceRecord(SPP) },
            "channel 1" to {
                device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType).invoke(device, 1) as BluetoothSocket
            },
        )
        for ((label, make) in attempts) {
            val s = runCatching { make() }.getOrNull() ?: continue
            synchronized(connectionLock) {
                if (!connectionAttempt.owns(attempt)) {
                    runCatching { s.close() }
                    return null
                }
                connectingSocket = s
            }
            try {
                s.connect()
                log("Opened $label")
                return s
            } catch (e: Exception) {
                if (e !is IOException && e !is SecurityException) throw e
                log("$label failed: ${e.message}")
                runCatching { s.close() }
            } finally {
                synchronized(connectionLock) {
                    if (connectingSocket === s) connectingSocket = null
                }
            }
        }
        return null
    }

    /** Quit all app-owned asynchronous work before closing the activity. */
    fun quit() {
        screenOpen = false
        disconnect()
        scope.coroutineContext.cancelChildren()
        synchronized(connectionLock) { tileHolds = false }
    }

    fun disconnect(): Unit = synchronized(connectionLock) {
        connectionAttempt.cancel()
        synchronized(voiceLanguageLock) { englishVoiceRequestSocket = null }
        connectJob?.cancel()
        readerJob?.cancel()
        runCatching { connectingSocket?.close() }
        connectingSocket = null
        runCatching { socket?.close() }
        socket = null
        waiting.cancelAll()
        if (_state.value.link != Link.DISCONNECTED) {
            _state.update { it.copy(link = Link.DISCONNECTED, hdCalls = null, hdCallsPending = false) }
            log("Disconnected")
        }
    }

    private fun readLoop(sock: BluetoothSocket) {
        val reader = FrameReader()
        var received = false
        var decoded = false
        var failed = false
        val buf = ByteArray(1024)
        try {
            val input = sock.inputStream
            while (scope.isActive) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) received = true
                for (pkt in reader.feedPackets(buf, n)) {
                    decoded = true
                    synchronized(connectionLock) {
                        if (socket !== sock) return
                        // Raw packet formatting/redaction is expensive under bursty Bluetooth traffic.
                        if (Log.isLoggable("HFreebuds-BT", Log.VERBOSE)) log("← $pkt")
                        handle(sock, pkt)
                        waiting.complete(sock, pkt.command, pkt)
                    }
                }
            }
        } catch (e: IOException) {
            failed = true
        }
        synchronized(connectionLock) {
            if (socket === sock) {
                synchronized(voiceLanguageLock) { if (englishVoiceRequestSocket === sock) englishVoiceRequestSocket = null }
                socket = null
                waiting.cancelSession(sock)
                runCatching { sock.close() }
                _state.update { it.copy(link = Link.DISCONNECTED, hdCalls = null, hdCallsPending = false, error = "The earbuds disconnected.") }
            } else return
        }
        val status = try {
            if (NativeApp.AVAILABLE) NativeApp.linkEndNative(received, decoded, failed) else 0
        } catch (_: LinkageError) { 0 } catch (_: SecurityException) { 0 }
        val reason = when (status) {
            1 -> "RFCOMM closed before receiving bytes"
            2 -> "RFCOMM closed without a complete decoded packet"
            3 -> "RFCOMM end of stream after valid traffic"
            4 -> "RFCOMM read failed after valid traffic"
            else -> "RFCOMM disconnected"
        }
        log("Link closed: $reason")
    }

    private fun sessionTarget(expectedAddress: String? = null): BluetoothSocket? {
        val target = socket ?: return null
        val state = _state.value
        return target.takeIf { socket === it && state.link == Link.CONNECTED &&
            (expectedAddress == null || state.address == expectedAddress) }
    }

    /** A tile is about to use the link: don't let an earlier tap close it. */
    fun holdForTile() { synchronized(connectionLock) { releaseJob?.cancel(); releaseJob = null; tileHolds = true } }

    /** Lets go of the link a tile used, or the attempt it started, unless the app is open. */
    fun releaseAfterTile(address: String) {
        synchronized(connectionLock) {
            val used = sessionTarget(address)
            if (used == null && connectionAttempt.pendingAddress != address) {
                tileHolds = false
                return
            }
            releaseJob?.cancel()
            releaseJob = scope.launch {
                delay(TILE_RELEASE_MS)
                synchronized(connectionLock) {
                    tileHolds = false
                    if (mayReleaseTileLink(screenOpen, used, sessionTarget(address),
                            connectionAttempt.pendingAddress == address)) disconnect()
                }
            }
        }
    }

    private suspend fun sendRaw(target: BluetoothSocket, bytes: ByteArray, label: String): Boolean =
        writeLock.withLock {
            sendToSession(target, { sessionTarget() }) { writeToSocket(it, bytes, label) }
        }

    // Always use the socket passed by the caller, never a replacement connection.
    private suspend fun writeToSocket(target: BluetoothSocket, bytes: ByteArray, label: String): Boolean {
        return try {
            val out = target.outputStream
            withContext(Dispatchers.IO) {
                out.write(bytes)
                out.flush()
            }
            if (Log.isLoggable("HFreebuds-BT", Log.VERBOSE)) log("→ $label")
            true
        } catch (e: IOException) {
            log("Send failed: ${e.message}")
            false
        }
    }

    private suspend fun send(target: BluetoothSocket, p: HuaweiPacket) =
        sendRaw(target, p.toBytes(), p.toString())

    /** A response can only satisfy a request made on the same RFCOMM connection. */
    private suspend fun request(
        target: BluetoothSocket, answer: Int, transmit: suspend () -> Boolean,
    ): HuaweiPacket? {
        val deferred = synchronized(connectionLock) {
            if (sessionTarget() !== target) return null
            waiting.begin(target, answer)
        } ?: return null
        return try {
            if (!transmit()) null else withTimeoutOrNull(2500) { deferred.await() }
        } finally {
            waiting.remove(target, answer, deferred)
        }
    }

    private suspend fun read(target: BluetoothSocket, command: Int, vararg types: Int): HuaweiPacket? {
        if (sessionTarget() !== target) return null
        val raw = _state.value.profile?.rawReads?.get(command)
        return request(target, command) {
            if (raw != null) sendRaw(target, raw.unhex(), "%04X (captured request)".format(command))
            else send(target, HuaweiPacket.read(command, *types))
        }
    }

    // ---------------------------------------------------------------- reading everything

    /** Reads every setting the model may support. Unanswered ones stay null (hidden in the UI). */
    fun refreshAll() {
        val target = sessionTarget() ?: return
        scope.launch { refreshAll(target) }
    }

    private suspend fun refreshAll(target: BluetoothSocket) {
        val p = _state.value.profile ?: return
        // First, so that a change made on the earbuds while the rest is read can be told apart.
        if (p.anc) read(target, Cmd.ANC_READ, 1, 2)
        read(target, Cmd.DEVICE_INFO, *(0..31).toList().toIntArray())
        read(target, Cmd.BATTERY_READ, 1, 2, 3)
        applySmartNoise(target)
        if (p.autoPause) read(target, Cmd.AUTO_PAUSE_READ, 1)
        if (p.quality) read(target, Cmd.QUALITY_READ, 1)
        if (p.lowLatency) read(target, Cmd.LOW_LATENCY, 2)
        if (p.eqPresets.isNotEmpty()) read(target, Cmd.EQ_READ, 1, 2, 3, 4, 5, 6, 7, 8)
        if (p.doubleTap) read(target, Cmd.DOUBLE_TAP_READ, 1, 2)
        if (p.tripleTap) read(target, Cmd.TRIPLE_TAP_READ, 1, 2)
        if (p.longTap) {
            read(target, Cmd.LONG_TAP_READ, 1, 2)
            if (p.longTapAnc) read(target, Cmd.LONG_TAP_ANC_READ, 1, 2)
        }
        if (p.swipe) read(target, Cmd.SWIPE_READ, 1, 2)
        if (p.language) read(target, Cmd.LANGUAGE_READ, 1, 2)
        if (p.dualConnect) refreshDual(target)
    }

    // ---------------------------------------------------------------- smart noise control

    private val smartNoise = SmartNoiseTurn(now=SystemClock::elapsedRealtime)

    /** The earbuds have just connected: their usual mode may be set once. */
    fun expectSmartNoise(address: String) {
        val s = _state.value
        smartNoise.expect(address, s.ancMode.takeIf { s.link == Link.CONNECTED && s.address == address })
    }

    suspend fun awaitSmartNoise() = smartNoise.awaitEnd()

    fun cancelSmartNoise() = smartNoise.end()

    /** The person is about to pick a mode, so the automatic one stays away. */
    fun holdSmartNoise(address: String) = smartNoise.personChose(address)

    /** Ends the automatic turn and closes the link that was opened for it, unless it is in use. */
    fun releaseAfterSmartNoise(openedHere: Boolean): Unit = synchronized(connectionLock) {
        smartNoise.end()
        if (mayCloseAfterSmartNoise(openedHere, screenOpen, tileHolds)) disconnect()
    }

    private suspend fun applySmartNoise(target: BluetoothSocket) {
        val s = _state.value
        val address = s.address ?: return
        if (!SmartNoise.enabled(app)) { smartNoise.end(); return }
        if (!smartNoise.isOpen(address) || sessionTarget(address) !== target) return
        smartNoiseChange(SmartNoise.expected(app, address), s.ancMode, s.profile?.awareness == true)?.let { mode ->
            val packet = ancPacket(mode, null)
            // Decided while holding the writer lock: a pick made up to here cancels it, and a later
            // one is written after it.
            val sent = writeLock.withLock {
                sendToSession(target, { sessionTarget(address)?.takeIf { it === target && smartNoise.claim(address) { SmartNoise.enabled(app) } } }) {
                    writeToSocket(it, packet.toBytes(), packet.toString())
                }
            }
            if (sent) {
                log("Smart noise control: mode $mode")
                if (smartNoise.stillClaimed(address)) read(target, Cmd.ANC_READ, 1, 2)
            }
        }
        smartNoise.end()
    }

    fun refreshBattery(expectedAddress: String? = null) {
        val target = sessionTarget(expectedAddress) ?: return
        scope.launch { read(target, Cmd.BATTERY_READ, 1, 2, 3) }
    }

    private suspend fun refreshDual(target: BluetoothSocket) {
        read(target, Cmd.DUAL_READ, 1)
        if (sessionTarget() !== target) return
        dualRows.clear()
        dualCount = 0
        if (!send(target, HuaweiPacket.read(Cmd.DUAL_LIST, 1))) return
        // Rows arrive one packet per device.
        delay(1500)
        if (sessionTarget() !== target) return
        val rows = (0 until maxOf(dualCount, dualRows.size)).mapNotNull { dualRows[it] }
        if (rows.isNotEmpty()) _state.update { it.copy(dualDevices = rows) }
    }

    // ---------------------------------------------------------------- incoming packets

    private fun handle(sourceSocket: BluetoothSocket, p: HuaweiPacket) {
        if (sessionTarget() !== sourceSocket) return
        when (p.command) {
            Cmd.BATTERY_READ, Cmd.BATTERY_NOTIFY -> {
                val address = _state.value.address ?: return
                val lvl = p.params[2]
                val chg = p.params[3]
                val tws = _state.value.profile?.tws != false
                _state.update { s ->
                    if (s.address != address || socket !== sourceSocket || s.link != Link.CONNECTED) return@update s
                    s.copy(battery = mergeBattery(s.battery, p.params[1], lvl, chg, tws))
                }
                // Kept for the Quick Settings battery tile.
                val current = _state.value
                if (sessionTarget(address) === sourceSocket) {
                    current.battery?.let { BatteryCache.save(app, address, it) }
                }
            }
            Cmd.STATE_EVENT -> {
                p.param(8, 9)?.takeIf { it.size == 1 }?.let { v -> _state.update { it.copy(inEar = v[0].toInt() == 1) } }
                // Noise control changed with a gesture: read the new mode.
                p.param(1)?.takeIf { it.size == 1 }?.let { scope.launch { read(sourceSocket, Cmd.ANC_READ, 1, 2) } }
            }
            Cmd.ANC_READ -> parseAncReport(p)?.let { report ->
                _state.value.address?.let { smartNoise.reported(it, report.mode) }
                _state.update { it.copy(ancMode = report.mode, ancLevel = report.level) }
            }
            Cmd.AUTO_PAUSE_READ -> p.byte(1)?.let { v -> _state.update { it.copy(autoPause = v == 1) } }
            Cmd.QUALITY_READ -> p.byte(2)?.let { v -> _state.update { it.copy(hdAudio = v == 1) } }
            Cmd.HD_CALLS_REPORT -> HdCallsProtocol.reported(p)?.let { value -> _state.update { it.copy(hdCalls = value) } }
            Cmd.LOW_LATENCY -> p.byte(2)?.let { v -> _state.update { it.copy(lowLatency = v == 1) } }
            Cmd.EQ_READ -> _state.update { s ->
                s.copy(
                    eqPreset = p.byte(2) ?: s.eqPreset,
                    eqAvailable = p.params[3]?.takeIf { it.isNotEmpty() }?.map { it.toInt() } ?: s.eqAvailable,
                )
            }
            Cmd.DOUBLE_TAP_READ -> parseTapReport(p)?.let { report ->
                _state.update { it.copy(doubleTap = report.gesture, doubleTapOptions = report.options ?: it.doubleTapOptions) }
            }
            Cmd.TRIPLE_TAP_READ -> parseTapReport(p)?.let { report ->
                _state.update { it.copy(tripleTap = report.gesture, tripleTapOptions = report.options ?: it.tripleTapOptions) }
            }
            Cmd.LONG_TAP_READ -> decodeGesture(p,2)?.let { gesture ->
                _state.update { it.copy(longTap=gesture) }
            }
            Cmd.LONG_TAP_ANC_READ -> decodeGesture(p,3)?.let { gesture ->
                _state.update { it.copy(longTapAnc=gesture) }
            }
            Cmd.SWIPE_READ -> p.byte(1)?.let { v -> _state.update { it.copy(swipe = v) } }
            Cmd.LANGUAGE_READ -> p.params[3]?.takeIf { it.size > 1 }?.let { v ->
                val list = String(v, Charsets.UTF_8).split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (socket !== sourceSocket) return
                _state.update { it.copy(languages = list) }
                applyDefaultEnglish(sourceSocket, list)
            }
            Cmd.DUAL_READ -> p.byte(1)?.let { v -> _state.update { it.copy(dualEnabled = v == 1) } }
            Cmd.DUAL_LIST -> {
                val mac = p.params[4]?.takeIf { it.size == 6 } ?: return
                val index = p.byte(3) ?: return
                dualCount = p.byte(2) ?: dualCount
                val state = p.params[5]?.getOrNull(0)?.u8() ?: 0
                dualRows[index] = DualDevice(
                    mac = mac.joinToString(":") { "%02X".format(it) },
                    name = p.params[9]?.let { String(it, Charsets.UTF_8) }.orEmpty().ifBlank { "Unknown device" },
                    connected = state > 0,
                    playing = state == 9,
                    preferred = p.params[7]?.getOrNull(0)?.toInt() == 1,
                    autoConnect = if (_state.value.profile?.dualAutoConnect == true) p.params[8]?.getOrNull(0)?.toInt() == 1 else null,
                )
            }
            Cmd.DUAL_CHANGED -> scope.launch { refreshDual(sourceSocket) }
            Cmd.DEVICE_INFO -> {
                fun str(t: Int) = p.params[t]?.let { String(it, Charsets.UTF_8).trim { c -> c <= ' ' } }?.takeIf { it.isNotEmpty() }
                var ls: String? = null
                var rs: String? = null
                str(24)?.takeIf { it.startsWith("L-") }?.split(',')?.let { parts ->
                    ls = parts.getOrNull(0)?.removePrefix("L-")
                    rs = parts.getOrNull(1)?.removePrefix("R-")
                }
                _state.update {
                    it.copy(
                        productIdentity = ProductIdentity.fromPacket(p),
                        info = DeviceInfo(
                            model = str(15), subModel = str(10), hardware = str(3), firmware = str(7),
                            serial = str(9), leftSerial = ls, rightSerial = rs,
                        ),
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- settings

    private fun write(p: HuaweiPacket, target: BluetoothSocket? = sessionTarget(),
        then: (suspend (BluetoothSocket) -> Unit)? = null,
    ) {
        target ?: return
        scope.launch {
            writeThenRefresh(
                send = { send(target, p) },
                wait = { delay(400) },
                stillCurrent = { sessionTarget() === target },
                refresh = { then?.invoke(target) },
            )
        }
    }

    /** [mode] 0 off, 1 noise cancelling, 2 awareness. [level] null = the earbuds' default. */
    fun setAnc(mode: Int, level: Int? = null, expectedAddress: String? = null) {
        // Only the person's own picks come through here, from the app or the tile.
        (expectedAddress ?: _state.value.address)?.let(smartNoise::personChose)
        val target = sessionTarget(expectedAddress) ?: return
        _state.value.address?.let { SmartNoise.learn(app, it, mode) }
        _state.update { if (sessionTarget() === target) it.copy(ancMode = mode, ancLevel = if (mode == 0) it.ancLevel else level ?: it.ancLevel) else it }
        write(ancPacket(mode, level), target) { read(it, Cmd.ANC_READ, 1, 2) }
    }

    private fun ancPacket(mode: Int, level: Int?): HuaweiPacket {
        val second = when {
            mode == 0 -> 0x00
            level != null -> level
            else -> 0xFF
        }
        return HuaweiPacket.write(Cmd.ANC_WRITE, 1 to byteArrayOf(mode.toByte(), second.toByte()))
    }

    fun setAutoPause(on: Boolean) {
        val target = sessionTarget() ?: return
        _state.update { if (sessionTarget() === target) it.copy(autoPause = on) else it }
        write(HuaweiPacket.write(Cmd.AUTO_PAUSE_WRITE, 1 to on), target) { read(it, Cmd.AUTO_PAUSE_READ, 1) }
    }

    /** No startup query was observed; only the earbud's 2B46 report confirms the state. */
    fun setHdCalls(enabled: Boolean) {
        val target = sessionTarget() ?: return
        val before = _state.value
        if (before.link != Link.CONNECTED || before.profile != DeviceProfile.FREEBUDS_5 || before.hdCallsPending) return
        _state.update { if (sessionTarget() === target) it.copy(hdCalls = null, hdCallsPending = true) else it }
        scope.launch {
            try {
                request(target, Cmd.HD_CALLS_REPORT) { send(target, HdCallsProtocol.set(enabled)) }
            } finally {
                _state.update { current ->
                    if (sessionTarget(before.address) === target) current.copy(hdCallsPending = false) else current
                }
            }
        }
    }

    fun setHdAudio(on: Boolean) {
        val target = sessionTarget() ?: return
        _state.update { if (sessionTarget() === target) it.copy(hdAudio = on) else it }
        write(HuaweiPacket.write(Cmd.QUALITY_WRITE, 1 to on), target) { read(it, Cmd.QUALITY_READ, 1) }
    }

    fun setLowLatency(on: Boolean) {
        val target = sessionTarget() ?: return
        _state.update { if (sessionTarget() === target) it.copy(lowLatency = on) else it }
        write(HuaweiPacket.write(Cmd.LOW_LATENCY, 1 to on), target) { delay(600); read(it, Cmd.LOW_LATENCY, 2) }
    }

    fun setEq(preset: Int) {
        val target = sessionTarget() ?: return
        _state.update { if (sessionTarget() === target) it.copy(eqPreset = preset) else it }
        write(HuaweiPacket.write(Cmd.EQ_WRITE, 1 to preset), target) { read(it, Cmd.EQ_READ, 1, 2, 3, 4, 5, 6, 7, 8) }
    }

    /** [side] 1 left, 2 right, 4 in call. */
    fun setDoubleTap(side: Int, action: Int) =
        write(HuaweiPacket.write(Cmd.DOUBLE_TAP_WRITE, side to action)) { read(it, Cmd.DOUBLE_TAP_READ, 1, 2) }

    fun setTripleTap(side: Int, action: Int) =
        write(HuaweiPacket.write(Cmd.TRIPLE_TAP_WRITE, side to action)) { read(it, Cmd.TRIPLE_TAP_READ, 1, 2) }

    fun setLongTap(side: Int, action: Int) =
        write(HuaweiPacket.write(Cmd.LONG_TAP_WRITE, side to action)) { read(it, Cmd.LONG_TAP_READ, 1, 2) }

    fun setLongTapAnc(side: Int, cycle: Int) =
        write(HuaweiPacket.write(Cmd.LONG_TAP_ANC_WRITE, side to cycle)) { read(it, Cmd.LONG_TAP_ANC_READ, 1, 2) }

    fun setSwipe(action: Int) {
        val target = sessionTarget() ?: return
        _state.update { if (sessionTarget() === target) it.copy(swipe = action) else it }
        write(HuaweiPacket.write(Cmd.SWIPE_WRITE, 1 to action, 2 to action), target) { read(it, Cmd.SWIPE_READ, 1, 2) }
    }

    /**
     * Request English on the first language read of a connection, when the user opted in, the earbuds
     * advertise it, and no language was picked for this device. Later reads never trigger it.
     */
    private fun applyDefaultEnglish(target: BluetoothSocket, languages: List<String>) {
        val locale = chooseEnglishVoiceLanguage(languages) ?: return
        val address = _state.value.address ?: return
        if (socket !== target || !autoEnglish || savedLanguage(address) in languages) return
        synchronized(voiceLanguageLock) {
            if (englishVoiceRequestSocket === target) return
            englishVoiceRequestSocket = target
        }
        scope.launch {
            val sent = writeLock.withLock {
                writeVoiceLanguage(target, address, locale,
                    allowed = { autoEnglish && savedLanguage(address) !in languages },
                    onSent = {},
                )
            }
            if (!sent) synchronized(voiceLanguageLock) {
                if (englishVoiceRequestSocket === target) englishVoiceRequestSocket = null
            }
            if (sent) log("Requested English voice prompts")
        }
    }

    suspend fun setLanguage(address: String, locale: String): Boolean {
        val target = socket ?: return false
        if (!isVoiceLanguageTarget(target, address, locale)) return false
        return withContext(Dispatchers.IO) {
            writeLock.withLock {
                writeVoiceLanguage(target, address, locale, onSent = { saveLanguage(address, locale) })
            }
        }
    }

    private fun isVoiceLanguageTarget(target: BluetoothSocket, address: String, locale: String): Boolean {
        val current = _state.value
        return socket === target && current.link == Link.CONNECTED &&
            current.address == address && locale in current.languages.orEmpty()
    }

    private suspend fun writeVoiceLanguage(
        target: BluetoothSocket, address: String, locale: String,
        allowed: () -> Boolean = { true }, onSent: () -> Unit,
    ): Boolean = sendAndSaveVoiceLanguage(
        stillCurrent = { isVoiceLanguageTarget(target, address, locale) && allowed() },
        send = {
            val packet = HuaweiPacket.write(Cmd.LANGUAGE_WRITE, 1 to locale, 2 to 1)
            writeToSocket(target, packet.toBytes(), packet.toString())
        },
        save = onSent,
    )

    fun setDualEnabled(on: Boolean) {
        val target = sessionTarget() ?: return
        _state.update { if (sessionTarget() === target) it.copy(dualEnabled = on) else it }
        write(HuaweiPacket.write(Cmd.DUAL_WRITE, 1 to on), target) { refreshDual(it) }
    }

    private fun macBytes(mac: String) = mac.replace(":", "").unhex()

    fun setDualPreferred(mac: String) = write(HuaweiPacket.write(Cmd.DUAL_PREFERRED, 1 to macBytes(mac))) { delay(800); refreshDual(it) }

    /** 1 connect, 2 disconnect, 3 forget, 4 auto-connect on, 5 auto-connect off. */
    fun dualCommand(action: Int, mac: String) =
        write(HuaweiPacket.write(Cmd.DUAL_EXECUTE, action to macBytes(mac))) { delay(1500); refreshDual(it) }
}
