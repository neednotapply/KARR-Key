package com.karr.key.ui

import com.karr.key.ble.BleSessionState
import com.karr.key.core.FeatureCatalog
import com.karr.key.core.Session
import com.karr.key.core.UserRole
import com.karr.key.protocol.LiveUnitStatus
import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.RecoveredActionPreflight
import com.karr.key.protocol.RecoveredWorkflowCatalog
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceOperationBindingTest {
    @Test
    fun customerAccessCannotBorrowInstallerTrunkCompatibility() {
        val binding = trunkOperation().preferredBinding(
            session = session(UserRole.CUSTOMER),
            unitModel = KarrUnitModel.DR1_CAN,
        )

        assertEquals("customer.trunk", binding.feature.id)
        assertEquals(
            RecoveredActionPreflight.QT6_RED_TRUNK_RELEASE,
            binding.action.preflight,
        )
    }

    @Test
    fun installerAccessUsesInstallerTrunkValidationBinding() {
        val binding = trunkOperation().preferredBinding(
            session = session(UserRole.INSTALLER),
            unitModel = KarrUnitModel.DR1_CAN,
        )

        assertEquals("installer.tests", binding.feature.id)
        assertEquals(null, binding.action.preflight)
    }

    @Test
    fun allRoleAccessRetainsCustomerSafetyPathWhenBothBindingsSupportModel() {
        val roles = UserRole.entries.toSet()
        val binding = trunkOperation().preferredBinding(
            session = Session(
                displayName = "All roles",
                roles = roles,
                capabilities = FeatureCatalog.capabilitiesFor(roles),
            ),
            unitModel = KarrUnitModel.QT6_RED,
        )

        assertEquals("customer.trunk", binding.feature.id)
        assertEquals(
            RecoveredActionPreflight.QT6_RED_TRUNK_RELEASE,
            binding.action.preflight,
        )
    }

    @Test
    fun incompatibleConnectedModelBlocksOperationAtCatalog() {
        val availability = operationModelAvailability(
            session = session(UserRole.CUSTOMER),
            operation = operation(QtCommand.SILENT_LOCK, listOf(0)),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR2_ESP,
        )

        assertTrue(availability is FeatureAvailability.HardwareUnsupported)
        assertFalse(availability.allowsOperationOpen())
    }

    @Test
    fun supportedConnectedModelKeepsOperationOpen() {
        val availability = operationModelAvailability(
            session = session(UserRole.CUSTOMER),
            operation = operation(QtCommand.SILENT_LOCK, listOf(0)),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
        )

        assertEquals(FeatureAvailability.Available, availability)
        assertTrue(availability.allowsOperationOpen())
    }

    @Test
    fun compatibleRoleBindingKeepsFlattenedOperationOpen() {
        val roles = UserRole.entries.toSet()
        val availability = operationModelAvailability(
            session = Session(
                displayName = "All roles",
                roles = roles,
                capabilities = FeatureCatalog.capabilitiesFor(roles),
            ),
            operation = trunkOperation(),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
        )

        assertEquals(FeatureAvailability.Available, availability)
        assertTrue(availability.allowsOperationOpen())
    }

    @Test
    fun unidentifiedConnectedModelBlocksRestrictedOperationAtCatalog() {
        val availability = operationModelAvailability(
            session = session(UserRole.CUSTOMER),
            operation = operation(QtCommand.SILENT_LOCK, listOf(0)),
            deviceAuthenticated = true,
            unitModel = null,
        )

        assertTrue(availability is FeatureAvailability.HardwareUnknown)
        assertFalse(availability.allowsOperationOpen())
    }

    @Test
    fun dr1LearnedRemoteReadIsDisabledAtCatalog() {
        val availability = operationModelAvailability(
            session = session(UserRole.INSTALLER),
            operation = operation(QtCommand.READ_REMOTES, emptyList()),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
        )

        assertTrue(availability is FeatureAvailability.HardwareUnsupported)
        assertFalse(availability.allowsOperationOpen())
    }

    @Test
    fun bumpTestAvailabilityTracksCurrentOperatingMode() {
        val operation = operation(QtCommand.BUMP_TEST, listOf(1))
        val userMode = operationModelAvailability(
            session = session(UserRole.INSTALLER),
            operation = operation,
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
        )
        val installerMode = operationModelAvailability(
            session = session(UserRole.INSTALLER),
            operation = operation,
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.INSTALLER,
        )

        assertTrue(userMode is FeatureAvailability.ModeRestricted)
        assertTrue(userMode.allowsOperationOpen())
        assertEquals(FeatureAvailability.Available, installerMode)
        assertTrue(installerMode.allowsOperationOpen())
    }

    @Test
    fun experimentalInstallerSwitchTracksMostRecentlySuppliedMode() {
        val switchToInstaller = operation(
            QtCommand.CHANGE_MODE,
            listOf(KarrDeviceMode.INSTALLER.code),
        )
        val dealerMode = operationModelAvailability(
            session = session(UserRole.INSTALLER),
            operation = switchToInstaller,
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.QT6_RED,
            unitMode = KarrDeviceMode.DEALER,
        )
        val userMode = operationModelAvailability(
            session = session(UserRole.INSTALLER),
            operation = switchToInstaller,
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.QT6_RED,
            unitMode = KarrDeviceMode.USER,
        )

        assertEquals(FeatureAvailability.Available, dealerMode)
        assertTrue(userMode is FeatureAvailability.ModeRestricted)
        assertTrue(userMode.allowsOperationOpen())
    }

    @Test
    fun sharedUserModePacketSelectsRoleAndSourceModeAppropriateBinding() {
        val returnToUser = operation(
            QtCommand.CHANGE_MODE,
            listOf(KarrDeviceMode.USER.code),
        )

        assertEquals(
            "customer.valet",
            returnToUser.preferredBinding(
                session = session(UserRole.CUSTOMER),
                unitModel = KarrUnitModel.QT6_RED,
                unitMode = KarrDeviceMode.VALET,
            ).feature.id,
        )
        assertEquals(
            "installer.mode_switches",
            returnToUser.preferredBinding(
                session = session(UserRole.INSTALLER),
                unitModel = KarrUnitModel.QT6_RED,
                unitMode = KarrDeviceMode.DEALER,
            ).feature.id,
        )
    }

    @Test
    fun directCommandRequiresAuthenticatedAuthorizedCompatibleUnit() {
        val lock = operation(QtCommand.LOCK_DOORS, listOf(0))
        val disconnected = lock.executionAccess(
            session = session(UserRole.CUSTOMER),
            deviceAuthenticated = false,
            unitModel = null,
            unitMode = null,
        )
        val wrongRole = lock.executionAccess(
            session = session(UserRole.DEALER),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
        )
        val allowed = lock.executionAccess(
            session = session(UserRole.CUSTOMER),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
        )

        assertFalse(disconnected.canExecute)
        assertFalse(wrongRole.canExecute)
        assertTrue(allowed.canExecute)
    }

    @Test
    fun ignitionOnBlocksCustomerArmBeforeSend() {
        val lock = operation(QtCommand.LOCK_DOORS, listOf(0))
        fun access(liveStatus: LiveUnitStatus?) = lock.executionAccess(
            session = session(UserRole.CUSTOMER),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
            liveStatus = liveStatus,
        )

        val blocked = access(LiveUnitStatus(ignitionOn = true))
        assertFalse(blocked.canExecute)
        assertNotNull(blocked.blockingReason)
        assertTrue(access(LiveUnitStatus(ignitionOn = false)).canExecute)
        assertTrue(access(null).canExecute)
    }

    @Test
    fun ignitionOnBlocksInstallerArmBindingToo() {
        val access = operation(QtCommand.LOCK_DOORS, listOf(0)).executionAccess(
            session = session(UserRole.INSTALLER),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
            liveStatus = LiveUnitStatus(ignitionOn = true),
        )

        assertFalse(access.canExecute)
        assertNotNull(access.blockingReason)
        assertTrue(access.stateBlocked)
    }

    @Test
    fun operationActionLabelReflectsCurrentExecutionBlocker() {
        val lock = operation(QtCommand.LOCK_DOORS, listOf(0))
        val disconnected = lock.executionAccess(
            session = session(UserRole.CUSTOMER),
            deviceAuthenticated = false,
            unitModel = null,
            unitMode = null,
        )
        val wrongRole = lock.executionAccess(
            session = session(UserRole.DEALER),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
        )
        val allowed = lock.executionAccess(
            session = session(UserRole.CUSTOMER),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
        )

        assertEquals(
            "Not connected",
            operationActionLabel(
                availability = FeatureAvailability.Available,
                executionAccess = disconnected,
                bleState = BleSessionState.Idle,
                actionTargetOperationId = lock.id,
                executingOperationId = null,
            ),
        )
        assertEquals(
            "Customer required",
            operationActionLabel(
                availability = FeatureAvailability.Available,
                executionAccess = wrongRole,
                bleState = BleSessionState.Idle,
                actionTargetOperationId = lock.id,
                executingOperationId = null,
            ),
        )
        assertEquals(
            "Send command",
            operationActionLabel(
                availability = FeatureAvailability.Available,
                executionAccess = allowed,
                bleState = BleSessionState.Idle,
                actionTargetOperationId = lock.id,
                executingOperationId = null,
            ),
        )
        assertEquals(
            "Sending...",
            operationActionLabel(
                availability = FeatureAvailability.Available,
                executionAccess = allowed,
                bleState = BleSessionState.Idle,
                actionTargetOperationId = lock.id,
                executingOperationId = lock.id,
            ),
        )
    }

    @Test
    fun operationActionLabelNamesTheConnectionStageBeforeReady() {
        val lock = operation(QtCommand.LOCK_DOORS, listOf(0))
        val access = lock.executionAccess(
            session = session(UserRole.CUSTOMER),
            deviceAuthenticated = false,
            unitModel = null,
            unitMode = null,
        )
        val address = "AA:BB:CC:DD:EE:FF"

        mapOf(
            BleSessionState.Idle to "Not connected",
            BleSessionState.Scanning to "Scanning",
            BleSessionState.Connecting(address) to "Connecting",
            BleSessionState.DiscoveringUart(address) to "Connecting",
            BleSessionState.UartSubscribed(address, null) to "Authenticating",
            BleSessionState.AuthenticationRequired(address, null, 8) to "Auth required",
            BleSessionState.Authenticating(address, null, "step") to "Authenticating",
            BleSessionState.Error("boom") to "Error",
        ).forEach { (state, expected) ->
            assertEquals(
                expected,
                operationActionLabel(
                    availability = FeatureAvailability.Available,
                    executionAccess = access,
                    bleState = state,
                    actionTargetOperationId = lock.id,
                    executingOperationId = null,
                ),
            )
        }
    }

    @Test
    fun operationActionLabelNamesHardwareAndModeBlockers() {
        val learnedRemotes = operation(QtCommand.READ_REMOTES, emptyList())
        val hardwareBlocked = learnedRemotes.executionAccess(
            session = session(UserRole.INSTALLER),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
        )
        val bumpTest = operation(QtCommand.BUMP_TEST, listOf(1))
        val modeBlocked = bumpTest.executionAccess(
            session = session(UserRole.INSTALLER),
            deviceAuthenticated = true,
            unitModel = KarrUnitModel.DR1_CAN,
            unitMode = KarrDeviceMode.USER,
        )

        assertEquals(
            "Hardware",
            operationActionLabel(
                availability = FeatureAvailability.HardwareUnsupported(
                    hardwareBlocked.blockingReason.orEmpty(),
                ),
                executionAccess = hardwareBlocked,
                bleState = BleSessionState.Idle,
                actionTargetOperationId = learnedRemotes.id,
                executingOperationId = null,
            ),
        )
        assertEquals(
            "Unit mode",
            operationActionLabel(
                availability = FeatureAvailability.ModeRestricted(
                    modeBlocked.blockingReason.orEmpty(),
                ),
                executionAccess = modeBlocked,
                bleState = BleSessionState.Idle,
                actionTargetOperationId = bumpTest.id,
                executingOperationId = null,
            ),
        )
    }

    private fun trunkOperation() =
        operation(QtCommand.VEHICLE_CONTROL, listOf(10))

    private fun operation(command: QtCommand, payload: List<Int>) =
        RecoveredWorkflowCatalog.operations.single { operation ->
            operation.command == command && operation.payload == payload
        }

    private fun session(role: UserRole) = Session(
        displayName = role.name,
        roles = setOf(role),
        capabilities = FeatureCatalog.capabilitiesFor(setOf(role)),
    )
}
