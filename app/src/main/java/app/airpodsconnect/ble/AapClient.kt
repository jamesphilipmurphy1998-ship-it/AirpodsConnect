package app.airpodsconnect.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Latest ear-detection report: 0 = in ear, 1 = out of ear, 2 = in case, -1 = unknown. */
object EarState {
    @Volatile var a: Int = -1
    @Volatile var b: Int = -1

    val bothInEar get() = a == 0 && b == 0
    val anyInEar get() = a == 0 || b == 0

    fun clear() {
        a = -1
        b = -1
    }
}

/**
 * Minimal client for Apple's private AirPods control channel (L2CAP PSM 0x1001), used only to get
 * ear detection. Android hides the needed socket constructor from apps, so this uses reflection;
 * on builds that block it, [start] simply logs the failure and ear detection stays unavailable.
 * Protocol details follow the community LibrePods / AAP reverse engineering.
 */
class AapClient(private val ctx: Context, private val onEar: (a: Int, b: Int) -> Unit) {
    private var job: Job? = null
    private var socket: BluetoothSocket? = null

    val running get() = job?.isActive == true

    fun start(scope: CoroutineScope, device: BluetoothDevice) {
        if (running) return
        job = scope.launch(Dispatchers.IO) {
            try {
                run(device)
            } catch (e: Throwable) {
                Log.d(TAG, "AAP channel unavailable: $e")
            } finally {
                runCatching { socket?.close() }
                socket = null
                EarState.clear()
            }
        }
    }

    fun stop() {
        job?.cancel()
        runCatching { socket?.close() }
    }

    @SuppressLint("MissingPermission")
    private fun run(device: BluetoothDevice) {
        val adapter = ctx.getSystemService(BluetoothManager::class.java).adapter
        adapter.cancelDiscovery()
        val sock = createL2capSocket(adapter, device, PSM)
        socket = sock
        sock.connect()
        Log.d(TAG, "AAP connected")
        val out = sock.outputStream
        out.write(HANDSHAKE); out.flush()
        Thread.sleep(150)
        out.write(SET_FEATURE_FLAGS); out.flush()
        Thread.sleep(150)
        out.write(REQUEST_NOTIFICATIONS); out.flush()

        val input = sock.inputStream
        val buf = ByteArray(2048)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            Log.d(TAG, "packet(${n}): " + buf.take(minOf(n, 16)).joinToString(" ") { "%02X".format(it) })
            // Packets look like: 04 00 04 00 <opcode> 00 <data...>; ear detection opcode is 0x06.
            if (n >= 8 && buf[0] == 0x04.toByte() && buf[1] == 0x00.toByte() &&
                buf[2] == 0x04.toByte() && buf[3] == 0x00.toByte() && buf[4] == 0x06.toByte()
            ) {
                val a = buf[6].toInt() and 0xFF
                val b = buf[7].toInt() and 0xFF
                Log.d(TAG, "ear detection: $a $b")
                EarState.a = a
                EarState.b = b
                onEar(a, b)
            }
        }
    }

    /** Loading the native library applies the hidden-API exemption (see hiddenapi.cpp). */
    private fun exemptBluetoothSocket(): Boolean = try {
        System.loadLibrary("hiddenapi")
        Log.d(TAG, "native hidden-API exemption loaded")
        true
    } catch (e: Throwable) {
        Log.d(TAG, "native exemption failed: $e")
        false
    }

    private fun createL2capSocket(adapter: BluetoothAdapter, device: BluetoothDevice, psm: Int): BluetoothSocket {
        exemptBluetoothSocket()
        val type = 3 // BluetoothSocket.TYPE_L2CAP
        val uuid = ParcelUuid.fromString("74ec2172-0bad-4d01-8f77-997b2be0722a")
        val specs = listOf(
            arrayOf<Any>(adapter, device, type, true, true, psm, uuid), // newest Android 16 builds
            arrayOf<Any>(device, type, true, true, psm, uuid),
            arrayOf<Any>(device, type, 1, true, true, psm, uuid),
            arrayOf<Any>(type, 1, true, true, device, psm, uuid),
            arrayOf<Any>(type, true, true, device, psm, uuid),
        )
        var last: Throwable? = null
        Log.d(TAG, "BluetoothSocket constructors: " + runCatching {
            BluetoothSocket::class.java.declaredConstructors.joinToString(" | ") { c ->
                c.parameterTypes.joinToString(",") { it.simpleName }
            }
        }.getOrElse { "unreadable: $it" })
        for ((i, params) in specs.withIndex()) {
            try {
                val types = params.map { it::class.javaPrimitiveType ?: it::class.java }.toTypedArray()
                val c = BluetoothSocket::class.java.getDeclaredConstructor(*types)
                c.isAccessible = true
                Log.d(TAG, "socket constructor #${i + 1} accepted")
                return c.newInstance(*params) as BluetoothSocket
            } catch (e: Throwable) {
                last = e
            }
        }
        Log.d(TAG, "no usable BluetoothSocket constructor: $last")
        throw last ?: IllegalStateException("no constructor")
    }

    private companion object {
        const val TAG = "AapClient"
        const val PSM = 0x1001
        val HEADER = byteArrayOf(0x04, 0x00, 0x04, 0x00)
        val HANDSHAKE = byteArrayOf(0, 0, 4, 0, 1, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val SET_FEATURE_FLAGS = HEADER + byteArrayOf(0x4D, 0x00, 0xD7.toByte(), 0, 0, 0, 0, 0, 0, 0)
        val REQUEST_NOTIFICATIONS = HEADER + byteArrayOf(0x0F, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
    }
}
