package com.karr.key.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.karr.key.ble.ListeningSession
import com.karr.key.ble.TimedVehicleEvent
import com.karr.key.ble.pushes
import com.karr.key.ble.vehicleEventAgeLabel
import com.karr.key.protocol.QtCommand
import kotlinx.coroutines.delay

/** Compact newest-first view of the unit pushes received since a listening command was started. */
@Composable
internal fun ListeningPushPanel(
    session: ListeningSession,
    log: List<TimedVehicleEvent>,
    onDismiss: () -> Unit,
) {
    val pushes = session.pushes(log).take(MAX_SHOWN_PUSHES)
    val title = if (session.command == QtCommand.REMOTE_TEST_MODE) {
        "Remote test: unit pushes"
    } else {
        "Remote learning: unit pushes"
    }
    var nowMillis by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMillis = System.currentTimeMillis()
            delay(5_000)
        }
    }
    OutlinedCard(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("listening-pushes")
            .semantics {
                liveRegion = LiveRegionMode.Polite
                stateDescription = pushes.firstOrNull()?.record?.description ?: WAITING_TEXT
            },
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.semantics { contentDescription = "Dismiss unit pushes" },
                ) {
                    Text("Dismiss")
                }
            }
            if (pushes.isEmpty()) {
                Text(WAITING_TEXT, style = MaterialTheme.typography.bodyMedium)
            }
            pushes.forEach { event ->
                Text(
                    "${event.record.description} \u00B7 " +
                        vehicleEventAgeLabel(nowMillis, event.receivedAtMillis),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

private const val MAX_SHOWN_PUSHES = 3
private const val WAITING_TEXT = "Waiting for the unit"
