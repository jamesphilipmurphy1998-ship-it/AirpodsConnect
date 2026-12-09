package app.airpodsconnect.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import app.airpodsconnect.ble.AirPodsConnector
import app.airpodsconnect.ble.ConnectResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job

/** "Warmer / colder" finder driven by advert signal strength. */
@Composable
fun FinderCard(rssiRecent: List<Int>) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Find my AirPods", style = MaterialTheme.typography.titleMedium)
            if (rssiRecent.isEmpty()) {
                Text(
                    "No signal yet. The case and buds only advertise every few seconds, so walk " +
                        "around slowly and give it a moment.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                return@Column
            }
            val now = rssiRecent.takeLast(2).average()
            val before = rssiRecent.dropLast(2).takeLast(2).takeIf { it.isNotEmpty() }?.average()
            val level = ((now + 90) / 60).coerceIn(0.0, 1.0).toFloat() // -90 dBm .. -30 dBm
            val label = when {
                now > -45 -> "Very close"
                now > -60 -> "Close"
                now > -75 -> "Nearby"
                else -> "Far"
            }
            val trend = when {
                before == null -> ""
                now - before > 3 -> "  ·  getting warmer"
                now - before < -3 -> "  ·  getting colder"
                else -> ""
            }
            Text(label + trend, style = MaterialTheme.typography.headlineSmall)
            LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
            Text("${now.toInt()} dBm", style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** Loud locator tone through the buds (see [FindBeeper] for why it isn't a real Find My ring). */
@Composable
fun BeepCard(connected: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var playing by remember { mutableStateOf<BeepSide?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var confirm by remember { mutableStateOf<BeepSide?>(null) }

    confirm?.let { side ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Very loud!") },
            text = {
                Text(
                    "This plays a loud tone at maximum volume. Make sure the AirPods are NOT in " +
                        "your ears. It stops after 30 seconds, or when you tap Stop.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    playing = side
                    job = scope.launchBeep(ctx, side) { played ->
                        playing = null
                        if (!played) Toast.makeText(
                            ctx,
                            "AirPods aren't the active audio output, so nothing was played. " +
                                "Take them out of the case and connect them first.",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }) { Text("Play") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Loud finder beep", style = MaterialTheme.typography.titleMedium)
            Text(
                if (connected) "AirPods are connected for audio."
                else "Connect the AirPods to this phone first (Bluetooth settings), with the buds " +
                    "out of the case.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (playing != null) {
                Button(onClick = { job?.cancel() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop")
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { confirm = BeepSide.LEFT }, enabled = connected) { Text("Left") }
                    OutlinedButton(onClick = { confirm = BeepSide.RIGHT }, enabled = connected) { Text("Right") }
                    OutlinedButton(onClick = { confirm = BeepSide.BOTH }, enabled = connected) { Text("Both") }
                }
            }
            Text(
                "The case can't be made to beep from Android: its chime is triggered through " +
                    "Apple's Find My network.",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/** One-tap connect (best effort) plus the real Apple "Play Sound" via iCloud Find Devices. */
@Composable
fun ConnectAndFindMyCard(connected: Boolean) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Connect and ring", style = MaterialTheme.typography.titleMedium)
            Text(
                if (connected) "● Connected" else "○ Not connected",
                style = MaterialTheme.typography.titleSmall,
            )
            Button(
                enabled = !connected,
                onClick = {
                    AirPodsConnector.connect(ctx) { result ->
                        when (result) {
                            ConnectResult.REQUESTED ->
                                Toast.makeText(ctx, "Connecting AirPods…", Toast.LENGTH_SHORT).show()
                            ConnectResult.NOT_PAIRED ->
                                Toast.makeText(ctx, "Pair the AirPods in Bluetooth settings first", Toast.LENGTH_LONG).show()
                            ConnectResult.BLOCKED -> {
                                Toast.makeText(
                                    ctx, "Android won't let apps connect directly. Tap your AirPods here.",
                                    Toast.LENGTH_LONG,
                                ).show()
                                ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (connected) "Connected" else "Connect AirPods") }
            Text(
                "If your iPhone is nearby with Bluetooth on, it may grab the AirPods first. " +
                    "Turn its Bluetooth off, or switch the AirPods to this phone.",
                style = MaterialTheme.typography.labelMedium,
            )
            OutlinedButton(
                onClick = {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://www.icloud.com/find")),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Ring with Apple Find My (icloud.com)") }
            Text(
                "Sign in with your Apple ID on Apple's page, pick your AirPods, then tap Play Sound. " +
                    "This is Apple's real beep and can ring the case too.",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/** Caps media volume to 25% whenever the AirPods connect. On by default. */
@Composable
fun SafeVolumeCard() {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(app.airpodsconnect.service.Prefs.safeVolumeEnabled(ctx)) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text("Safe volume (25%)", style = MaterialTheme.typography.titleMedium)
                androidx.compose.material3.Switch(checked = enabled, onCheckedChange = { on ->
                    enabled = on
                    app.airpodsconnect.service.Prefs.setSafeVolumeEnabled(ctx, on)
                    if (on) app.airpodsconnect.service.AirPodsService.start(ctx)
                    else if (!app.airpodsconnect.service.Prefs.serviceWanted(ctx)) {
                        app.airpodsconnect.service.AirPodsService.stop(ctx)
                    }
                })
            }
            Text(
                "Every time your AirPods connect, media volume is lowered to 25% if it is higher, so " +
                    "sound never starts loud in your ears. It applies to both buds together, because " +
                    "Android has a single volume for the connection. It never raises your volume.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}
