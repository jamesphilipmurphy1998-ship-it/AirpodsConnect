package app.airpodsconnect.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.airpodsconnect.MainActivity
import app.airpodsconnect.ble.AirPodsScanner
import app.airpodsconnect.ble.AirPodsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * Keeps a filtered BLE scan running. When AirPods start advertising nearby after being quiet
 * (case lid opened / buds taken out) it shows the popup card, like iOS does.
 */
class AirPodsService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var scanJob: Job? = null
    private lateinit var overlay: AirPodsOverlay

    private var lastSeen = 0L
    private var lastPopup = 0L
    private var lastNotifUpdate = 0L

    override fun onCreate() {
        super.onCreate()
        overlay = AirPodsOverlay(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "AirPods monitoring", NotificationManager.IMPORTANCE_MIN),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_POPUP, "AirPods popup", NotificationManager.IMPORTANCE_HIGH),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasBluetoothPermissions()) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(
            NOTIF_ID,
            serviceNotification(null),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (scanJob == null) startScan()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        scanJob = scope.launch {
            AirPodsScanner(adapter).scan()
                .catch { stopSelf() }
                .collect { onAirPods(it) }
        }
    }

    private fun onAirPods(s: AirPodsState) {
        val now = SystemClock.elapsedRealtime()
        val wasQuiet = now - lastSeen > QUIET_MS
        lastSeen = now

        if (now - lastNotifUpdate > 5_000) {
            lastNotifUpdate = now
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, serviceNotification(s))
        }

        val close = s.rssi >= MIN_RSSI
        if (close && wasQuiet && now - lastPopup > COOLDOWN_MS) {
            lastPopup = now
            showPopup(s)
        }
    }

    private fun showPopup(s: AirPodsState) {
        if (Settings.canDrawOverlays(this)) {
            overlay.show(s)
        } else {
            // Fallback: heads-up notification.
            val n = NotificationCompat.Builder(this, CH_POPUP)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(s.model.label)
                .setContentText(summary(s))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setTimeoutAfter(8_000)
                .setContentIntent(openAppIntent())
                .build()
            getSystemService(NotificationManager::class.java).notify(POPUP_ID, n)
        }
    }

    private fun serviceNotification(s: AirPodsState?): Notification =
        NotificationCompat.Builder(this, CH_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(s?.model?.label ?: "Watching for AirPods")
            .setContentText(s?.let(::summary) ?: "Open your case to see battery")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .build()

    private fun summary(s: AirPodsState): String {
        fun p(v: Int?) = v?.let { "$it%" } ?: "—"
        return "L ${p(s.left.percent)}  R ${p(s.right.percent)}  Case ${p(s.case.percent)}"
    }

    private fun openAppIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun hasBluetoothPermissions() = listOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
    ).all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    override fun onDestroy() {
        overlay.dismiss()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CH_SERVICE = "service"
        private const val CH_POPUP = "popup"
        private const val NOTIF_ID = 1
        private const val POPUP_ID = 2
        private const val QUIET_MS = 10_000L   // no advert for this long => lid was closed
        private const val COOLDOWN_MS = 20_000L
        private const val MIN_RSSI = -65        // roughly "held next to the phone"

        fun start(ctx: Context) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, AirPodsService::class.java))

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AirPodsService::class.java))
        }
    }
}
