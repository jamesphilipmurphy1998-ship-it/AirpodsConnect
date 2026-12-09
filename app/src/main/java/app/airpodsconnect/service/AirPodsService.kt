package app.airpodsconnect.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import app.airpodsconnect.ble.AapClient
import app.airpodsconnect.ble.EarState
import app.airpodsconnect.ui.FindBeeper
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.util.Log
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import app.airpodsconnect.ble.AirPodsConnector
import app.airpodsconnect.ble.AirPodsModel
import app.airpodsconnect.ble.PodBattery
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
    private var latest: AirPodsState? = null
    private var lastLidOpen = false
    private var popupPending = false
    private var lastConnectTry = 0L
    private var lastConnectAt = 0L
    private var wasBothInEar = false
    private val aap = AapClient(this) { _, _ -> scope.launch { onEarChanged() } }

    private var wasAnyInEar = false
    private var pausedByEar = false
    private var prevInCount = 0

    private fun mediaKey(code: Int) {
        val am = getSystemService(android.media.AudioManager::class.java)
        am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
    }

    /**
     * Ear detection: pause as soon as either bud comes out; when both are back in, cap the volume if the
     * AirPods only just connected, then resume whatever we paused (the ear pause or the beep's
     * pause). Never resumes while the loud beep is playing.
     */
    private fun onEarChanged() {
        if (EarState.a == -1) return
        val any = EarState.anyInEar
        val both = EarState.bothInEar
        val am = getSystemService(android.media.AudioManager::class.java)

        val inCount = (if (EarState.a == 0) 1 else 0) + (if (EarState.b == 0) 1 else 0)
        if (prevInCount > inCount && !FindBeeper.active && am.isMusicActive) {
            Log.d(TAG, "a bud removed -> pause")
            pausedByEar = true
            mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
        }
        if (both && !wasBothInEar) {
            Log.d(TAG, "both buds in ear")
            if (SystemClock.elapsedRealtime() - lastConnectAt < JUST_CONNECTED_MS) {
                VolumeGuard.capImmediately(this)
            }
            if ((pausedByEar || FindBeeper.pausedByBeep) && !FindBeeper.active) {
                pausedByEar = false
                FindBeeper.pausedByBeep = false
                mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY)
                Log.d(TAG, "resumed paused media")
            }
        }
        prevInCount = inCount
        wasAnyInEar = any
        wasBothInEar = both
    }

    @SuppressLint("MissingPermission")
    private fun startAapIfConnected() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        adapter.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                proxy.connectedDevices.firstOrNull { isAirPodsName(it.name) }?.let { aap.start(scope, it) }
                adapter.closeProfileProxy(profile, proxy)
            }
            override fun onServiceDisconnected(profile: Int) = Unit
        }, BluetoothProfile.A2DP)
    }
    
    /**
     * Paired AirPods connecting = lid opened; disconnecting = lid closed. Exact and fast, so these
     * drive the popup in and out; adverts fill in battery numbers and act as a fallback.
     */
    private val aclReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, i: Intent) {
            val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            if (d.bondState != BluetoothDevice.BOND_BONDED || !isAirPodsName(d.name)) return
            val now = SystemClock.elapsedRealtime()
            if (i.action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) {
                if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED) {
                    Log.d(TAG, "A2DP connected -> cap volume")
                    lastConnectAt = now
                    aap.start(scope, d)
                    VolumeGuard.capOnConnect(this@AirPodsService)
                }
                return
            }
            if (i.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
                Log.d(TAG, "ACL disconnected -> dismiss")
                aap.stop()
                wasBothInEar = false
                wasAnyInEar = false
                prevInCount = 0
                overlay.dismiss()
                return
            }
            Log.d(TAG, "ACL connected -> popup")
            VolumeGuard.capOnConnect(this@AirPodsService)
            if (!Prefs.popupEnabled(this@AirPodsService)) return
            lastSeen = now
            if (now - lastPopup < COOLDOWN_MS) return
            lastPopup = now
            // Show instantly with the last known battery (or dashes); live adverts update it.
            val known = latest?.takeIf { now - it.seenAtMillis < 60_000 }
            showPopup(known ?: AirPodsState(
                address = d.address, model = AirPodsModel.UNKNOWN,
                left = PodBattery(null, false), right = PodBattery(null, false),
                case = PodBattery(null, false), rssi = 0, seenAtMillis = now,
            ))
        }
    }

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
        VolumeGuard.restoreAfterCrash(this)
        startForeground(
            NOTIF_ID,
            serviceNotification(null),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (scanJob == null) {
            registerReceiver(
                aclReceiver, IntentFilter().apply {
                    addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                    addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                    addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                }, Context.RECEIVER_EXPORTED,
            )
            startScan()
            startAapIfConnected()
        }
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

    /** If adverts stop while the card is up (lid closed), take it down quickly. */
    private fun startWatchdog() {
        scope.launch {
            while (true) {
                delay(500)
                if (overlay.isShowing && SystemClock.elapsedRealtime() - lastSeen > SILENCE_MS) {
                    overlay.dismiss()
                }
            }
        }
    }

    private fun onAirPods(s: AirPodsState) {
        Log.d(TAG, "advert model=${"%04X".format(s.model.id)} ${s.model} rssi=${s.rssi} addr=${s.address} raw=${s.raw}")
        // Only react if the user actually has AirPods of this kind paired.
        if (!matchesPaired(s)) { Log.d(TAG, "  ignored: no matching paired AirPods"); return }
        latest = s
        val now = SystemClock.elapsedRealtime()
        lastSeen = now

        if (now - lastNotifUpdate > 5_000) {
            lastNotifUpdate = now
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, serviceNotification(s))
        }

        val close = s.rssi >= MIN_RSSI
        Log.d(TAG, "  lidOpen=${s.lidOpen} close=$close showing=${overlay.isShowing}")

        if (!s.lidOpen) {
            overlay.dismiss()
            lastLidOpen = false
            popupPending = false
        } else {
            // A lid-open episode wants exactly one popup; keep it pending until a close-enough
            // advert arrives (the first one can be a weak reading).
            if (!lastLidOpen) popupPending = true
            // Adverts only arrive while the buds are NOT connected to us, so an open-lid advert
            // means we should be connected but aren't: (re)request the connection, rate-limited.
            if (now - lastConnectTry > CONNECT_RETRY_MS) {
                lastConnectTry = now
                AirPodsConnector.connect(this) { Log.d(TAG, "auto-connect (lid open, not connected): $it") }
            }
            lastLidOpen = true
            if (overlay.isShowing) {
                overlay.update(s)
                popupPending = false
            } else if (popupPending && close && now - lastPopup > COOLDOWN_MS) {
                popupPending = false
                lastPopup = now
                showPopup(s)
            }
        }
    }

    private fun isAirPodsName(name: String?) = name?.contains("airpods", ignoreCase = true) == true

    private fun family(name: String): String = when {
        name.contains("max", ignoreCase = true) -> "max"
        name.contains("pro", ignoreCase = true) -> "pro"
        else -> "base"
    }

    /**
     * BLE adverts use rotating private addresses Android can't tie to the bonded device, so match
     * on "something AirPods-like is paired and this advert is the same family".
     */
    @SuppressLint("MissingPermission")
    private fun matchesPaired(s: AirPodsState): Boolean {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return false
        val paired = adapter.bondedDevices.orEmpty().mapNotNull { it.name }.filter(::isAirPodsName)
        if (paired.isEmpty()) return false
        val fam = s.model.family ?: return true
        return paired.any { family(it) == fam }
    }

    private fun showPopup(s: AirPodsState) {
        if (!Prefs.popupEnabled(this)) return
        Log.d(TAG, "showPopup called (overlay=${Settings.canDrawOverlays(this)})")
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
        runCatching { unregisterReceiver(aclReceiver) }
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
        private const val QUIET_MS = 3_000L    // no advert for this long => lid was closed
        private const val COOLDOWN_MS = 4_000L
        private const val SILENCE_MS = 6_000L
        private const val TAG = "AirPodsService"
        private const val JUST_CONNECTED_MS = 60_000L
        private const val CONNECT_RETRY_MS = 8_000L
        private const val MIN_RSSI = -65        // roughly "held next to the phone"

        fun start(ctx: Context) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, AirPodsService::class.java))

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AirPodsService::class.java))
        }
    }
}
