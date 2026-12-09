package app.airpodsconnect

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import android.net.Uri
import android.content.Context
import android.os.PowerManager
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import app.airpodsconnect.service.AirPodsService
import app.airpodsconnect.service.Prefs
import app.airpodsconnect.service.VolumeGuard
import app.airpodsconnect.ui.SafeVolumeCard
import app.airpodsconnect.ui.AppTheme
import app.airpodsconnect.ui.BeepCard
import app.airpodsconnect.ui.ConnectAndFindMyCard
import app.airpodsconnect.ui.FinderCard
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.airpodsconnect.ble.PodBattery

class MainActivity : ComponentActivity() {
    private val vm: AirPodsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dark status/navigation bar icons so they stay visible on the white theme.
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        VolumeGuard.restoreAfterCrash(this)
        if (Prefs.serviceWanted(this)) runCatching { AirPodsService.start(this) }
        setContent {
            AppTheme {
                AirPodsScreen(vm)
            }
        }
    }
}

private val REQUIRED_PERMISSIONS = arrayOf(
    Manifest.permission.BLUETOOTH_SCAN,
    Manifest.permission.BLUETOOTH_CONNECT,
)

@Composable
private fun AirPodsScreen(vm: AirPodsViewModel) {
    val ctx = LocalContext.current
    val ui by vm.state.collectAsStateWithLifecycle()

    fun allGranted() = REQUIRED_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { vm.onPermissionsResult(allGranted()) }

    LaunchedEffect(Unit) { vm.onPermissionsResult(allGranted()) }

    // Re-check Bluetooth state / paired devices whenever the user returns to the app
    // (e.g. after pairing in system settings).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) vm.onPermissionsResult(allGranted())
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("AirPods Connect", style = MaterialTheme.typography.headlineMedium)

            when {
                !ui.permissionsGranted -> {
                    Text("Nearby devices permission is needed to find your AirPods.")
                    Button(onClick = { launcher.launch(REQUIRED_PERMISSIONS) }) {
                        Text("Grant permission")
                    }
                }

                !ui.bluetoothEnabled -> {
                    Text("Bluetooth is off.")
                    Button(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }) { Text("Open Bluetooth settings") }
                }

                else -> {
                    PopupCard()
                    SafeVolumeCard()
                    val connected = ui.pairedAirPods.any { it.connected }
                    ConnectAndFindMyCard(connected)
                    FinderCard(ui.rssiRecent)
                    BeepCard(connected)
                    StatusCard(ui)
                    PairedCard(ui)
                    OutlinedButton(
                        onClick = { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Pair / connect in Bluetooth settings") }
                    OutlinedButton(onClick = vm::refresh, modifier = Modifier.fillMaxWidth()) {
                        Text("Rescan")
                    }
                }
            }

            ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

private enum class Step { NONE, OVERLAY, BATTERY }

private fun needsOverlay(ctx: Context) = !Settings.canDrawOverlays(ctx)
private fun needsBattery(ctx: Context) =
    !ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

@Composable
private fun PopupCard() {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(Prefs.popupEnabled(ctx)) }
    var step by remember { mutableStateOf(Step.NONE) }

    fun firstNeeded(from: Step): Step = when {
        from <= Step.OVERLAY && needsOverlay(ctx) && from == Step.OVERLAY -> Step.OVERLAY
        from <= Step.BATTERY && needsBattery(ctx) -> Step.BATTERY
        else -> Step.NONE
    }
    fun begin() { step = if (needsOverlay(ctx)) Step.OVERLAY else firstNeeded(Step.BATTERY) }
    fun after(current: Step) { step = if (current == Step.OVERLAY) firstNeeded(Step.BATTERY) else Step.NONE }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { begin() } // service still works without it; continue the setup either way

    if (step == Step.OVERLAY) {
        AlertDialog(
            onDismissRequest = { after(Step.OVERLAY) },
            title = { Text("Show the card over other apps") },
            text = {
                Text(
                    "To pop up when you open your AirPods case, Android needs “Display over other apps” " +
                        "turned on for this app. Without it you'll only get a notification.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    ctx.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")),
                    )
                    after(Step.OVERLAY)
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = { after(Step.OVERLAY) }) { Text("Not now") } },
        )
    }
    if (step == Step.BATTERY) {
        AlertDialog(
            onDismissRequest = { after(Step.BATTERY) },
            title = { Text("Keep it running in the background") },
            text = {
                Text(
                    "Android may stop background apps to save battery, which would stop the popup. " +
                        "Allow this app to run unrestricted so it keeps watching for your AirPods.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    ctx.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${ctx.packageName}"),
                        ),
                    )
                    after(Step.BATTERY)
                }) { Text("Allow") }
            },
            dismissButton = { TextButton(onClick = { after(Step.BATTERY) }) { Text("Not now") } },
        )
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Popup when case opens", style = MaterialTheme.typography.titleMedium)
                Switch(checked = enabled, onCheckedChange = { on ->
                    enabled = on
                    Prefs.setPopupEnabled(ctx, on)
                    if (on) {
                        AirPodsService.start(ctx)
                        if (ContextCompat.checkSelfPermission(
                                ctx, Manifest.permission.POST_NOTIFICATIONS,
                            ) != PackageManager.PERMISSION_GRANTED
                        ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else begin()
                    } else if (!Prefs.serviceWanted(ctx)) AirPodsService.stop(ctx)
                })
            }
            Text(
                "Shows your AirPods' battery over any app when you open the case nearby.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun StatusCard(ui: UiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val pods = ui.airPods
            if (pods == null) {
                Text("No AirPods nearby", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Open the case lid next to the phone, or put the buds in your ears.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(pods.model.label, style = MaterialTheme.typography.titleMedium)
                BatteryRow("Left", pods.left)
                BatteryRow("Right", pods.right)
                BatteryRow("Case", pods.case)
                Text("Signal ${pods.rssi} dBm", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun BatteryRow(label: String, battery: PodBattery) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label)
            val pct = battery.percent?.let { "$it%" } ?: "—"
            Text(if (battery.charging) "$pct ⚡" else pct)
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { (battery.percent ?: 0) / 100f },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PairedCard(ui: UiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Paired AirPods", style = MaterialTheme.typography.titleMedium)
            if (ui.pairedAirPods.isEmpty()) {
                Text("None paired yet.", style = MaterialTheme.typography.bodyMedium)
            }
            ui.pairedAirPods.forEach {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(it.name)
                    Text(if (it.connected) "Connected" else "Not connected")
                }
            }
        }
    }
}
