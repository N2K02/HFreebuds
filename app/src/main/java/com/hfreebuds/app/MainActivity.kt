package com.hfreebuds.app

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.luminance
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val hasPermission = mutableStateOf(false)
    private val prefs by lazy { getSharedPreferences("hfreebuds", Context.MODE_PRIVATE) }

    private val reconnectScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var reconnectJob: Job? = null
    private var watching = false

    /** Reconnects by itself when the saved earbuds come back (e.g. taken out of the case). */
    private val aclReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            } ?: return
            if (device.address != prefs.getString("address", null)) return
            reconnectJob?.cancel()
            reconnectJob = reconnectScope.launch {
                reconnectWithRetries(
                    wait = { delay(it) },
                    connect = { connectSaved() },
                    result = { Earbuds.state.first { it.link != Link.CONNECTING }.link },
                )
            }
        }
    }

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasPermission.value = granted
        if (granted) {
            watchBluetooth()
            connectSaved()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        LiveUpdater.init(this)
        Earbuds.init(this)
        AppLog.init(applicationContext)
        hasPermission.value = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        setContent {
            HFreebudsTheme {
                val background = MaterialTheme.colorScheme.background
                SideEffect {
                    val argb = background.toArgb()
                    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(argb))
                    window.decorView.setBackgroundColor(argb)
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = argb
                    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
                    WindowInsetsControllerCompat(window, window.decorView).apply {
                        isAppearanceLightStatusBars = background.luminance() > .5f
                        isAppearanceLightNavigationBars = background.luminance() > .5f
                    }
                }
                HFreebudsScreen(
                    hasPermission = hasPermission.value,
                    onAskPermission = { askPermission.launch(Manifest.permission.BLUETOOTH_CONNECT) },
                    savedAddress = { prefs.getString("address", null) },
                    onPick = { address ->
                        prefs.edit().putString("address", address).apply()
                        Earbuds.connect(address)
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        watchBluetooth()
    }

    /** Listens for the earbuds' Bluetooth link while the app is open (needs Nearby devices). */
    private fun watchBluetooth() {
        if (watching || !hasBluetoothPermission()) return
        val filter = IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED)
        if (Build.VERSION.SDK_INT >= 33) {
            // The Bluetooth process sends this one, not the system server, so a
            // non-exported receiver never hears it. Only the system may send it.
            registerReceiver(aclReceiver, filter, RECEIVER_EXPORTED)
        } else {
            registerReceiver(aclReceiver, filter)
        }
        watching = true
    }

    override fun onResume() {
        super.onResume()
        Earbuds.screenOpen = true
        LiveUpdater.onResume(this)
        hasPermission.value = hasBluetoothPermission()
        connectSaved()
    }

    private fun hasBluetoothPermission() =
        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    override fun onStop() {
        if (watching) {
            unregisterReceiver(aclReceiver)
            watching = false
        }
        reconnectJob?.cancel()
        // The earbuds keep their settings; the link is only needed while the app is open.
        if (!isChangingConfigurations) {
            Earbuds.screenOpen = false
            FindTone.stop()
            Earbuds.disconnect()
        }
        super.onStop()
    }

    override fun onDestroy() {
        reconnectScope.cancel()
        super.onDestroy()
    }

    private fun connectSaved() {
        if (!hasPermission.value || !Earbuds.screenOpen) return
        val address = prefs.getString("address", null) ?: return
        Earbuds.connect(address)
    }
}
