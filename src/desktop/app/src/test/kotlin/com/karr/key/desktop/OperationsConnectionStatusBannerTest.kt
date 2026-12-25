@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.karr.key.desktop

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.karr.key.ble.BleSessionState
import com.karr.key.core.Session
import com.karr.key.core.UserRole
import com.karr.key.desktop.ui.AdaptiveOperationsScreen
import com.karr.key.desktop.ui.OperationFilters
import com.karr.key.desktop.ui.connectionStatusLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationsConnectionStatusBannerTest {
    @Test
    fun operationsListShowsConnectionStatusAboveSearch() {
        // Synthetic state, not captured from a unit.
        val state = BleSessionState.ReconnectFailed(
            serial = "QT000001",
            attempts = 3,
            message = "Reconnect to QT000001 stopped after 3 attempts: gone",
        )
        val scene = ImageComposeScene(width = 600, height = 900, density = Density(1f)) {
            AdaptiveOperationsScreen(
                session = Session(
                    displayName = "Research",
                    roles = UserRole.entries.toSet(),
                    capabilities = emptySet(),
                ),
                selectedOperation = null,
                deviceAuthenticated = false,
                bleState = state,
                unitModel = null,
                query = "",
                filters = OperationFilters(),
                listState = LazyListState(),
                onQueryChanged = {},
                onFiltersChanged = {},
                onOpenOperation = {},
                onExecuteOperation = {},
                detailContent = {},
            )
        }
        try {
            scene.render(0L)
            val nodes = scene.semanticsOwners.flatMap { it.unmergedRootSemanticsNode.selfAndDescendants() }

            val banner = nodes.single {
                it.config.getOrNull(SemanticsProperties.TestTag) == "operations-connection-status"
            }
            val label = banner.selfAndDescendants().single { it.text() == state.connectionStatusLabel() }
            assertEquals(
                LiveRegionMode.Polite,
                label.config.getOrNull(SemanticsProperties.LiveRegion),
            )

            val search = nodes.first { it.text() == "Search operations" }
            assertTrue(banner.boundsInRoot.bottom <= search.boundsInRoot.top)
        } finally {
            scene.close()
        }
    }

    private fun SemanticsNode.selfAndDescendants(): List<SemanticsNode> =
        listOf(this) + children.flatMap { it.selfAndDescendants() }

    private fun SemanticsNode.text(): String? =
        config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
}
