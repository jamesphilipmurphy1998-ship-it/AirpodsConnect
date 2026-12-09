package app.airpodsconnect.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.SystemClock
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Streams decoded AirPods advertisements. Requires BLUETOOTH_SCAN to be granted. */
class AirPodsScanner(private val adapter: BluetoothAdapter?) {

    @SuppressLint("MissingPermission") // Caller checks permission before collecting.
    fun scan(): Flow<AirPodsState> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(IllegalStateException("Bluetooth is off or unavailable"))
            return@callbackFlow
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val payload = result.scanRecord
                    ?.getManufacturerSpecificData(AirPodsParser.APPLE_COMPANY_ID)
                    ?: return
                AirPodsParser.parse(
                    data = payload,
                    rssi = result.rssi,
                    address = result.device.address,
                    nowMillis = SystemClock.elapsedRealtime(),
                )?.let { trySend(it) }
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("BLE scan failed (code $errorCode)"))
            }
        }

        val filter = ScanFilter.Builder()
            .setManufacturerData(
                AirPodsParser.APPLE_COMPANY_ID,
                byteArrayOf(0x07), // proximity pairing message type
                byteArrayOf(0xFF.toByte()),
            )
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setReportDelay(0)
            .build()

        scanner.startScan(listOf(filter), settings, callback)
        awaitClose { scanner.stopScan(callback) }
    }
}
