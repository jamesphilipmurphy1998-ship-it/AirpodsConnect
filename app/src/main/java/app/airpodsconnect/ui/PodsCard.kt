package app.airpodsconnect.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.airpodsconnect.ble.AirPodsState
import app.airpodsconnect.ble.PodBattery

/** Apple-style popup card: model name plus left / right / case battery rings. */
@Composable
fun PodsPopup(state: AirPodsState, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(16.dp),
        shape = MaterialTheme.shapes.extraLarge,
        tonalElevation = 6.dp,
        shadowElevation = 12.dp,
    ) {
        Column(
            Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(state.model.label, style = MaterialTheme.typography.titleLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Ring("Left", state.left)
                Ring("Right", state.right)
                Ring("Case", state.case)
            }
        }
    }
}

@Composable
private fun Ring(label: String, battery: PodBattery) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                progress = { (battery.percent ?: 0) / 100f },
                modifier = Modifier.padding(2.dp),
                strokeWidth = 5.dp,
            )
            Text(
                battery.percent?.let { "$it%" } ?: "—",
                style = MaterialTheme.typography.labelLarge,
            )
        }
        Text(if (battery.charging) "$label ⚡" else label, style = MaterialTheme.typography.labelMedium)
    }
}
