package com.karr.key.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.karr.key.desktop.data.AppPaths
import com.karr.key.desktop.data.StorageProblems

/**
 * Says that some data could not be read or saved, and where it now is. A banner rather than a dialog,
 * which the map's native view could cover.
 */
@Composable
internal fun StorageProblemBanner() {
    val problems by StorageProblems.current.collectAsState()
    if (problems.isEmpty()) return
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                problems.forEach {
                    Text(it.message, style = MaterialTheme.typography.bodySmall)
                }
                Text("Folder: ${AppPaths.dataDir}", style = MaterialTheme.typography.labelSmall)
            }
            TextButton(onClick = { StorageProblems.dismiss(problems::contains) }) { Text("Dismiss") }
        }
    }
}
