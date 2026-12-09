package app.airpodsconnect.ui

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
fun BeepCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var playing by remember { mutableStateOf<BeepSide?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var confirm by remember { mutableStateOf<BeepSide?>(null) }
    val connected = FindBeeper.bluetoothAudioConnected(ctx)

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
                    job = scope.launchBeep(ctx, side) { playing = null }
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
