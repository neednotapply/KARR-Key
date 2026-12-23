package com.karr.key.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.ViolationInhibitInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class InhibitEditorTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun writeRequiresAChangeAndAnExplicitConfirmation() {
        var written: Set<ViolationInhibitInput>? = null
        composeRule.setContent {
            KarrKeyTheme(darkTheme = false) {
                InhibitEditor(
                    currentMask = 0x0001,
                    model = KarrUnitModel.DR1_CAN,
                    onWrite = { written = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("inhibit-editor-write").assertIsNotEnabled()
        composeRule.onNodeWithTag("inhibit-switch:HOOD").performScrollTo().performClick()
        composeRule.onNodeWithTag("inhibit-editor-write").assertIsEnabled().performClick()

        composeRule.onNodeWithText("Write violation inhibits to unit?").assertIsDisplayed()
        composeRule.runOnIdle { assertNull(written) }
        composeRule.onNodeWithTag("command-confirm-send").performClick()

        composeRule.runOnIdle {
            assertEquals(
                setOf(ViolationInhibitInput.SHOCK, ViolationInhibitInput.HOOD),
                written,
            )
        }
    }
}
