package app.airpodsconnect

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.airpodsconnect.ble.AirPodsScanner
import app.airpodsconnect.ble.AirPodsState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PairedDevice(val name: String, val address: String, val connected: Boolean)

data class UiState(
    val permissionsGranted: Boolean = false,
    val bluetoothEnabled: Boolean = true,
    val scanning: Boolean = false,
    val airPods: AirPodsState? = null,
    /** Last few advert signal strengths (dBm), newest last. Drives the finder. */
    val rssiRecent: List<Int> = emptyList(),
    val pairedAirPods: List<PairedDevice> = emptyList(),
    val error: String? = null,
)

class AirPodsViewModel(app: Application) : AndroidViewModel(app) {

    private val adapter: BluetoothAdapter? =
        app.getSystemService(BluetoothManager::class.java)?.adapter

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private var scanJob: Job? = null

    /** Keeps "connected" accurate: refresh whenever Bluetooth reports a connection change. */
    private val connReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            if (_state.value.permissionsGranted && _state.value.bluetoothEnabled) loadPaired()
        }
    }

    init {
        val f = android.content.IntentFilter().apply {
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        app.registerReceiver(connReceiver, f, android.content.Context.RECEIVER_EXPORTED)
        // Safety net in case a broadcast is missed.
        viewModelScope.launch {
            while (true) {
                delay(4_000)
                if (_state.value.permissionsGranted && _state.value.bluetoothEnabled) loadPaired()
            }
        }
    }

    fun onPermissionsResult(granted: Boolean) {
        _state.update { it.copy(permissionsGranted = granted) }
        if (granted) refresh()
    }

    /** Re-read adapter state, paired devices and (re)start scanning. */
    @SuppressLint("MissingPermission")
    fun refresh() {
        val enabled = adapter?.isEnabled == true
        _state.update { it.copy(bluetoothEnabled = enabled, error = null) }
        if (!_state.value.permissionsGranted || !enabled) return
        loadPaired()
        startScan()
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _state.update { it.copy(scanning = true) }
            // Drop stale readings so the UI doesn't show a battery level from minutes ago.
            launch {
                while (true) {
                    delay(2_000)
                    val seen = _state.value.airPods?.seenAtMillis ?: continue
                    if (SystemClock.elapsedRealtime() - seen > STALE_MS) {
                        _state.update { it.copy(airPods = null, rssiRecent = emptyList()) }
                    }
                }
            }
            AirPodsScanner(adapter).scan()
                .catch { e -> _state.update { it.copy(error = e.message, scanning = false) } }
                .collect { found ->
                    _state.update { cur ->
                        val base = cur.copy(rssiRecent = (cur.rssiRecent + found.rssi).takeLast(6))
                        // Keep the strongest (closest) pair when several are in range.
                        val keep = cur.airPods
                        val replace = keep == null ||
                            keep.address == found.address ||
                            found.rssi > keep.rssi ||
                            SystemClock.elapsedRealtime() - keep.seenAtMillis > STALE_MS
                        if (replace) base.copy(airPods = found) else base
                    }
                }
        }
    }

    @SuppressLint("MissingPermission")
    private fun loadPaired() {
        val bonded = adapter?.bondedDevices.orEmpty()
            .filter { it.name?.contains("airpods", ignoreCase = true) == true }
        if (bonded.isEmpty()) {
            _state.update { it.copy(pairedAirPods = emptyList()) }
            return
        }
        // Ask the A2DP profile which devices are actually connected right now.
        adapter?.getProfileProxy(
            getApplication(),
            object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    val connected = proxy.connectedDevices.map { it.address }.toSet()
                    _state.update {
                        it.copy(
                            pairedAirPods = bonded.map { d ->
                                PairedDevice(d.name ?: "AirPods", d.address, d.address in connected)
                            },
                        )
                    }
                    adapter.closeProfileProxy(profile, proxy)
                }

                override fun onServiceDisconnected(profile: Int) = Unit
            },
            BluetoothProfile.A2DP,
        )
    }

    override fun onCleared() {
        runCatching { getApplication<Application>().unregisterReceiver(connReceiver) }
        scanJob?.cancel()
    }

    private companion object {
        const val STALE_MS = 15_000L
    }
}
