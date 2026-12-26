package com.karr.key.protocol

import com.karr.key.core.FeatureCatalog
import com.karr.key.core.UserRole
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveredWorkflowCatalogTest {
    @Test
    fun everyCatalogEntryIsBackedByDeviceActions() {
        val featureIds = FeatureCatalog.all.map { feature -> feature.id }.toSet()

        assertTrue(RecoveredWorkflowCatalog.featureIdsWithDeviceActions.isNotEmpty())
        assertEquals(
            featureIds,
            RecoveredWorkflowCatalog.featureIdsWithDeviceActions,
        )
    }

    @Test
    fun operationDangerScoresStayInRangeAndBumpForExperimental() {
        RecoveredWorkflowCatalog.operations.forEach { operation ->
            assertTrue(
                "${operation.id} danger ${operation.dangerScore} out of range",
                operation.dangerScore in 0..10,
            )
        }
        // The experimental immobilizer-output test scores above the plain command it rides on.
        val immobilizer = RecoveredWorkflowCatalog.operations
            .first { operation -> operation.bindings.any { it.action.experimental } }
        assertTrue(immobilizer.dangerScore > immobilizer.command.dangerScore)
    }

    @Test
    fun lowestRoleIsTheLeastPrivilegedPermittedRole() {
        // Read unit state is shared by all three roles; its floor is Customer.
        val readState = RecoveredWorkflowCatalog.operationById("read-state")
        assertTrue(readState != null)
        assertEquals(
            setOf(UserRole.CUSTOMER, UserRole.DEALER, UserRole.INSTALLER),
            readState!!.roles,
        )
        assertEquals(UserRole.CUSTOMER, readState.lowestRole)

        // For every operation the floor is one of its roles and the minimum by privilege order.
        RecoveredWorkflowCatalog.operations.forEach { operation ->
            assertTrue(operation.lowestRole in operation.roles)
            assertEquals(
                operation.roles.minByOrNull { role -> role.ordinal },
                operation.lowestRole,
            )
        }
    }

    @Test
    fun hardwareValidatedReadsArePromotedFromTheConsole() {
        val ids = RecoveredWorkflowCatalog.operations.map { operation -> operation.id }.toSet()
        listOf(
            "read-vin", "read-serial",
            "read-io-protection", "read-reset-cause", "get-tilt-sensitivity", "debug-message",
            "can-filename", "can-file-version", "can-read-flag",
            "check-can-errors",
        ).forEach { id -> assertTrue("$id should be a promoted operation", id in ids) }

        // Withdrawn: BUS_STATE and GMLAN_TIMING_READ have neither a recovered caller nor hardware
        // confirmation (the DR1 capture lists both under "not captured"), so they are no longer
        // guided operations — they remain reachable only through the raw console.
        assertFalse("bus-state" in ids)
        assertFalse("gmlan-timing-read" in ids)

        // Identity/info reads read at the Customer floor; the deeper CAN/bus reads at the Dealer floor.
        assertEquals(UserRole.CUSTOMER, RecoveredWorkflowCatalog.operationById("read-vin")!!.lowestRole)
        assertEquals(
            UserRole.DEALER,
            RecoveredWorkflowCatalog.operationById("can-filename")!!.lowestRole,
        )
        // All promoted reads are non-mutating.
        listOf("read-vin", "can-filename", "can-file-version").forEach { id ->
            assertFalse(RecoveredWorkflowCatalog.operationById(id)!!.mutating)
        }

        // Provenance is cited honestly per read: hardware-confirmed reads name the DR1 capture and
        // never claim a managed caller; caller-recovered reads name the managed client.
        fun sourceOf(id: String) =
            RecoveredWorkflowCatalog.operationById(id)!!.bindings.first().action.source
        assertTrue(sourceOf("read-serial").contains("DR1 CAN"))
        assertTrue(sourceOf("can-filename").contains("DR1 CAN"))
        assertFalse(sourceOf("read-serial").contains("KARR BT"))
        assertTrue(sourceOf("read-mode").contains("KARR BT"))
        // READ_SPECIFIC_SETTING carries a selector byte, so its operation id gets the "-00" payload
        // suffix, and it is cited with its hybrid hardware-selector + recovered-decoder basis, never
        // a plain caller or payload-free claim.
        assertTrue(sourceOf("read-specific-setting-00").contains("DR1 CAN"))
        assertFalse(sourceOf("read-specific-setting-00").contains("KARR BT"))
    }

    @Test
    fun knownPayloadsSurfaceRecoveredValuesAndOmitEmptyReads() {
        val known = RecoveredWorkflowCatalog.knownPayloadsByCommand

        // A command with multiple recovered payloads exposes each distinct one.
        val vehicleControl = known[QtCommand.VEHICLE_CONTROL].orEmpty().map { it.payload }
        assertTrue(vehicleControl.contains(listOf(10)))
        assertTrue(vehicleControl.contains(listOf(2)))

        // CHANGE_MODE exposes the recovered target-mode codes.
        val modeCodes = known[QtCommand.CHANGE_MODE].orEmpty().map { it.payload }
        assertTrue(modeCodes.contains(listOf(KarrDeviceMode.VALET.code)))
        assertTrue(modeCodes.contains(listOf(KarrDeviceMode.INSTALLER.code)))

        // The bump test's two payloads (stop, start) appear in first-byte order.
        assertEquals(
            listOf(listOf(0), listOf(1)),
            known[QtCommand.BUMP_TEST].orEmpty().map { it.payload },
        )

        // Plain reads take no payload, so they are absent rather than listed with an empty one.
        assertFalse(known.containsKey(QtCommand.READ_STATE))
        // Every listed payload is non-empty and every label is populated.
        known.values.flatten().forEach { entry ->
            assertTrue(entry.payload.isNotEmpty())
            assertTrue(entry.label.isNotBlank())
        }
    }

    @Test
    fun autoConnectOperationsOfferReadsAndCommandsButExcludeExperimentalAndModeSwitches() {
        val ops = RecoveredWorkflowCatalog.autoConnectOperations
        val experimentalIds = RecoveredWorkflowCatalog.operations
            .filter { operation -> operation.category == "Experimental" }
            .map { operation -> operation.id }

        assertTrue(experimentalIds.isNotEmpty())
        assertTrue(ops.any { operation -> operation.category == "Reads" })
        assertTrue(ops.any { operation -> operation.category == "Commands" })
        assertTrue(ops.none { operation -> operation.id in experimentalIds })
        // Standalone mode switches are excluded; a mode change happens implicitly before a send.
        assertTrue(ops.none { operation -> operation.command == QtCommand.CHANGE_MODE })
        // Door-learn is a per-unit interactive calibration, not a fleet "arm & send" action.
        assertTrue(ops.none { operation -> operation.command == QtCommand.LEARN_DOORS })
        // The bump test (and its stop) is a per-unit interactive self-test, not a fleet action.
        assertTrue(ops.none { operation -> operation.command == QtCommand.BUMP_TEST })
        // Remote learn/test need someone pressing a fob, and clearing erases every paired fob.
        assertTrue(ops.none { operation -> operation.command == QtCommand.REMOTE_LEARN })
        assertTrue(ops.none { operation -> operation.command == QtCommand.REMOTE_TEST_MODE })
        assertTrue(ops.none { operation -> operation.command == QtCommand.CLEAR_REMOTES })
        // Reading the learned remotes is a plain read and stays.
        assertTrue(ops.any { operation -> operation.command == QtCommand.READ_REMOTES })
        // The default auto-connect operation stays available.
        assertTrue(ops.any { operation -> operation.id == "read-state" })
        // Reads are listed before commands.
        val lastReadIndex = ops.indexOfLast { operation -> operation.category == "Reads" }
        val firstCommandIndex = ops.indexOfFirst { operation -> operation.category == "Commands" }
        assertTrue(lastReadIndex < firstCommandIndex)
    }

    @Test
    fun snowModeOffersADealerSetOutsideAutoConnect() {
        val snow = RecoveredWorkflowCatalog.operations
            .filter { operation -> operation.command == QtCommand.SNOW_MODE }

        // Only the recovered SET is exposed; the current window is reported in the unit's
        // advertisement, whose layout is not reproduced, so no standalone query read is offered.
        assertEquals(1, snow.size)
        val set = snow.single()
        assertTrue(set.payload.isNotEmpty())
        assertTrue(set.mutating)
        assertEquals(UserRole.DEALER, set.lowestRole)
        assertTrue(
            RecoveredWorkflowCatalog.autoConnectOperations
                .none { operation -> operation.command == QtCommand.SNOW_MODE },
        )
    }

    @Test
    fun canonicalOperationsDeduplicateIdenticalPacketsAndRetainBindings() {
        val operations = RecoveredWorkflowCatalog.operations
        val operationPackets = operations.map { operation ->
            operation.command to operation.payload
        }

        assertEquals(50, operations.size)
        assertEquals(operationPackets.size, operationPackets.distinct().size)

        val readState = operations.single { operation ->
            operation.command == QtCommand.READ_STATE
        }
        assertEquals("Read unit state", readState.label)
        assertEquals(
            FeatureCatalog.all.map { feature -> feature.requiredRole }.toSet(),
            readState.roles,
        )
        assertTrue(readState.bindings.size > 3)

        val unlock = operations.single { operation ->
            operation.command == QtCommand.UNLOCK_DOORS && operation.payload == listOf(0)
        }
        assertEquals("Unlock and disarm", unlock.label)
        assertEquals(
            setOf("customer.unlock", "installer.tests"),
            unlock.bindings.map { binding -> binding.feature.id }.toSet(),
        )

        val trunk = operations.single { operation ->
            operation.command == QtCommand.VEHICLE_CONTROL &&
                operation.payload == listOf(10)
        }
        assertEquals("Activate trunk output", trunk.label)
        assertEquals(2, trunk.bindings.size)
        assertEquals(
            setOf("customer.trunk", "installer.tests"),
            trunk.bindings.map { binding -> binding.feature.id }.toSet(),
        )
    }

    @Test
    fun operationIdsAreStableAndResolveBackToCanonicalOperations() {
        RecoveredWorkflowCatalog.operations.forEach { operation ->
            assertEquals(
                operation,
                RecoveredWorkflowCatalog.operationById(operation.id),
            )
        }
        assertEquals(
            "vehicle-control-0a",
            RecoveredWorkflowCatalog.operations.single { operation ->
                operation.command == QtCommand.VEHICLE_CONTROL &&
                    operation.payload == listOf(10)
            }.id,
        )
    }

    @Test
    fun resetToDefaultIsARecoveredDestructiveInstallerOperation() {
        val reset = RecoveredWorkflowCatalog.operations.single { operation ->
            operation.command == QtCommand.RESET_TO_DEFAULT
        }
        // The recovered installer caller sends RESET_TO_DEFAULT with no payload during its
        // install-fitment reset step, so the exposed operation must carry none either.
        assertEquals(emptyList<Int>(), reset.payload)
        assertEquals("reset-to-default", reset.id)
        assertTrue("a factory reset mutates the unit", reset.mutating)
        assertFalse("a confirmed recovered caller is not experimental", reset.experimental)
        assertEquals("Commands", reset.category)
        // Its destructive classification must gate it behind a send / arm confirmation.
        assertTrue("a factory reset must require confirmation", reset.requiresSendConfirmation)
        assertEquals(UserRole.INSTALLER, reset.lowestRole)
        assertTrue(
            "reset-to-default is bound only to installer features",
            reset.bindings.all { binding -> binding.feature.id.startsWith("installer.") },
        )
    }

    @Test
    fun clearViolationsSitsAtTheCustomerFloorLikeTheOriginalApp() {
        val clear = RecoveredWorkflowCatalog.operations.single { operation ->
            operation.command == QtCommand.CLEAR_VIOLATIONS
        }
        // QTAP (the customer app) cleared violations from a button on its main screen with no gate,
        // so the recovered operation must reach the Customer floor, while the dealer service surface
        // keeps it too. This guards against a silent regression back to dealer-only.
        assertEquals(
            setOf("customer.violation_log", "dealer.violations"),
            clear.bindings.map { binding -> binding.feature.id }.toSet(),
        )
        assertEquals(UserRole.CUSTOMER, clear.lowestRole)
        // It erases the violation log, so it must still confirm before sending on every surface.
        assertTrue("clearing the violation log must confirm first", clear.requiresSendConfirmation)
    }

    @Test
    fun customerVehicleControlsMatchRecoveredPayloads() {
        val lock = RecoveredWorkflowCatalog.actionsFor("customer.controls").single()
        val unlock = RecoveredWorkflowCatalog.actionsFor("customer.unlock").single()
        val trunk = RecoveredWorkflowCatalog.actionsFor("customer.trunk").single()
        val valet = RecoveredWorkflowCatalog.actionsFor("customer.valet")

        assertEquals(QtCommand.LOCK_DOORS, lock.command)
        assertEquals(listOf(0), lock.payload)
        assertEquals(QtSecurityState.ARMED, lock.expectedSecurityState)
        assertEquals(QtSecurityState.DISARMED, unlock.expectedSecurityState)
        assertEquals(QtCommand.VEHICLE_CONTROL, trunk.command)
        assertEquals(listOf(10), trunk.payload)
        assertEquals(
            RecoveredActionPreflight.QT6_RED_TRUNK_RELEASE,
            trunk.preflight,
        )
        assertTrue(
            trunk.compatibilityWith(KarrUnitModel.DR1_CAN) is
                RecoveredModelCompatibility.Unsupported,
        )
        assertEquals(
            RecoveredModelCompatibility.Supported,
            trunk.compatibilityWith(KarrUnitModel.QT6_RED),
        )
        assertEquals(
            listOf(KarrDeviceMode.VALET.code, KarrDeviceMode.USER.code),
            valet.map { action -> action.payload.single() },
        )
        assertEquals(
            listOf(KarrDeviceMode.VALET, KarrDeviceMode.USER),
            valet.map(RecoveredDeviceAction::targetMode),
        )
        assertEquals(
            RecoveredModelCompatibility.Supported,
            valet.first().compatibilityWith(KarrUnitModel.QT6_RED, KarrDeviceMode.USER),
        )
        assertTrue(
            valet.first().compatibilityWith(KarrUnitModel.QT6_RED, KarrDeviceMode.VALET) is
                RecoveredModelCompatibility.Unsupported,
        )
        assertEquals(
            RecoveredModelCompatibility.Supported,
            valet.last().compatibilityWith(KarrUnitModel.QT6_RED, KarrDeviceMode.VALET),
        )
        assertTrue(lock.mutating)
        assertTrue(trunk.mutating)
    }

    @Test
    fun generatedActionPacketUsesOriginalCodec() {
        val action = RecoveredWorkflowCatalog.actionsFor("customer.trunk").single()

        assertArrayEquals(
            QtProtocolCodec.generateOriginal(
                QtCommand.VEHICLE_CONTROL,
                byteArrayOf(10),
            ),
            action.packet(),
        )
    }

    @Test
    fun silentControlsUseRecoveredPayloadAndSettingsPreflight() {
        val actions = RecoveredWorkflowCatalog.actionsFor("customer.silent_controls")

        assertEquals(
            listOf(QtCommand.SILENT_LOCK, QtCommand.SILENT_UNLOCK),
            actions.map(RecoveredDeviceAction::command),
        )
        assertTrue(actions.all { action -> action.payload == listOf(0) })
        assertTrue(
            actions.all { action ->
                action.preflight == RecoveredActionPreflight.SILENT_CONTROL_SETTINGS
            },
        )
        assertEquals(
            listOf(QtSecurityState.ARMED, QtSecurityState.DISARMED),
            actions.map(RecoveredDeviceAction::expectedSecurityState),
        )
        assertTrue(
            actions.all { action ->
                action.compatibilityWith(KarrUnitModel.QT6_GREEN) is
                    RecoveredModelCompatibility.Unsupported
            },
        )
    }

    @Test
    fun learnedRemoteReadIsAnInstallerReadLimitedToQt6Red() {
        val action = RecoveredWorkflowCatalog.operations.single { operation ->
            operation.command == QtCommand.READ_REMOTES
        }.bindings.single().action

        assertEquals("KARR Installer 1.39 managed caller", action.source)
        assertEquals(setOf(KarrUnitModel.QT6_RED), action.modelRequirement?.supportedModels)
        assertTrue(
            action.compatibilityWith(
                KarrUnitModel.QT6_BLUE,
                KarrDeviceMode.USER,
            ) is RecoveredModelCompatibility.Unsupported,
        )
        assertTrue(
            action.compatibilityWith(
                KarrUnitModel.DR1_CAN,
                KarrDeviceMode.USER,
            ) is RecoveredModelCompatibility.Unsupported,
        )
        assertTrue(
            action.compatibilityWith(
                KarrUnitModel.DR2_ESP,
                KarrDeviceMode.DEALER,
            ) is RecoveredModelCompatibility.Unsupported,
        )
        assertEquals(
            RecoveredModelCompatibility.Supported,
            action.compatibilityWith(
                KarrUnitModel.QT6_RED,
                KarrDeviceMode.USER,
            ),
        )
        assertTrue(
            action.compatibilityWith(
                KarrUnitModel.QT7_GREEN,
                KarrDeviceMode.USER,
            ) is RecoveredModelCompatibility.Unsupported,
        )
    }

    @Test
    fun bumpTestRequiresInstallerOperatingMode() {
        val action = RecoveredWorkflowCatalog.operations.single { operation ->
            operation.command == QtCommand.BUMP_TEST && operation.payload == listOf(1)
        }.bindings.single().action

        val blocked = action.compatibilityWith(
            KarrUnitModel.DR1_CAN,
            KarrDeviceMode.USER,
        )
        assertTrue(blocked is RecoveredModelCompatibility.Unsupported)
        assertEquals(
            RecoveredCompatibilityConstraint.UNIT_MODE,
            (blocked as RecoveredModelCompatibility.Unsupported).constraint,
        )
        assertTrue(blocked.reason.contains("User mode"))
        assertEquals(
            RecoveredModelCompatibility.Supported,
            action.compatibilityWith(
                KarrUnitModel.DR1_CAN,
                KarrDeviceMode.INSTALLER,
            ),
        )
        assertTrue(
            action.compatibilityWith(
                KarrUnitModel.DR2_ESP,
                KarrDeviceMode.INSTALLER,
            ) is RecoveredModelCompatibility.Unsupported,
        )
        assertTrue(
            action.compatibilityWith(KarrUnitModel.DR1_CAN) is
                RecoveredModelCompatibility.Unknown,
        )
    }

    @Test
    fun installerImmobilizerTestMatchesRecoveredExperimentalOutputSelector() {
        val action = RecoveredWorkflowCatalog.actionsFor("installer.immobilizer_test").single()

        assertEquals(QtCommand.VEHICLE_CONTROL, action.command)
        assertEquals(listOf(2), action.payload)
        assertEquals(RecoveredActionPreflight.IGNITION_OFF, action.preflight)
        assertTrue(action.mutating)
        assertTrue(action.singleShot)
        assertTrue(action.experimental)
        assertEquals(null, action.expectedSecurityState)
        assertEquals(
            RecoveredModelCompatibility.Supported,
            action.compatibilityWith(KarrUnitModel.QT6_CAN),
        )
        assertTrue(
            action.compatibilityWith(KarrUnitModel.DR1_CAN) is
                RecoveredModelCompatibility.Unsupported,
        )
        assertTrue(
            action.compatibilityWith(KarrUnitModel.DR2_ESP) is
                RecoveredModelCompatibility.Unsupported,
        )
        assertArrayEquals(
            byteArrayOf(
                0xAA.toByte(),
                0x00,
                0x02,
                0x18,
                0x02,
                0xE4.toByte(),
            ),
            action.packet(),
        )
    }

    @Test
    fun installerAlarmOutputTestDrivesRecoveredOutputSelectorSeven() {
        val action = RecoveredWorkflowCatalog.actionsFor("installer.tests")
            .single { candidate ->
                candidate.command == QtCommand.VEHICLE_CONTROL && candidate.payload == listOf(7)
            }

        // Output_Alarm is the EnumQTOutputs ordinal 7, driven by the same
        // VEHICLE_CONTROL selector the recovered installer output tests use.
        assertEquals(listOf(7), action.payload)
        assertEquals(null, action.preflight)
        assertTrue(action.mutating)
        assertTrue(action.singleShot)
        assertTrue(action.experimental)
        // No recovered model restriction, so the DR1 firmware target is supported.
        assertEquals(
            RecoveredModelCompatibility.Supported,
            action.compatibilityWith(KarrUnitModel.DR1_CAN),
        )
        assertArrayEquals(
            byteArrayOf(
                0xAA.toByte(),
                0x00,
                0x02,
                0x18,
                0x07,
                0xDF.toByte(),
            ),
            action.packet(),
        )
    }

    @Test
    fun installerNamedOutputTestsExposeRecoveredVehicleControlSelectors() {
        val outputs = RecoveredWorkflowCatalog.actionsFor("installer.tests")
            .filter { candidate -> candidate.command == QtCommand.VEHICLE_CONTROL }
            .associateBy { candidate -> candidate.payload.single() }

        // The recovered installer "Test <output>" buttons, each an EnumQTOutputs ordinal:
        // 0 OEM disarm, 1 horn, 3 park lights, 4 OEM trigger, 7 alarm (experimental), 10 trunk.
        assertEquals(setOf(0, 1, 3, 4, 7, 10), outputs.keys)

        // The four newly surfaced outputs are confirmed real installer callers: mutating, not
        // experimental, and not confirmation-gated (benign one-shot output pulses, like trunk).
        listOf(0, 1, 3, 4).forEach { selector ->
            val action = outputs.getValue(selector)
            assertTrue(action.mutating)
            assertFalse(action.experimental)
            assertFalse(action.requiresSendConfirmation)
            assertTrue(action.source.contains("Installer"))
        }

        // Byte-exact recovered packets (the 0xAA start byte is excluded from the two's-complement
        // checksum): AA | len_hi | len_lo | opcode 0x18 | selector | checksum.
        assertArrayEquals(
            byteArrayOf(0xAA.toByte(), 0x00, 0x02, 0x18, 0x00, 0xE6.toByte()),
            outputs.getValue(0).packet(),
        )
        assertArrayEquals(
            byteArrayOf(0xAA.toByte(), 0x00, 0x02, 0x18, 0x01, 0xE5.toByte()),
            outputs.getValue(1).packet(),
        )
    }

    @Test
    fun installerDoorLearnStepsExposeRecoveredSelectorsForWiredUnits() {
        val operations = RecoveredWorkflowCatalog.operations
            .filter { operation -> operation.command == QtCommand.LEARN_DOORS }

        // Four installer learn steps in fitment order; no recovered caller sends selector 2.
        assertEquals(
            listOf(listOf(0x00), listOf(0x01), listOf(0x03), listOf(0x04)),
            operations.map { operation -> operation.payload },
        )
        assertEquals(
            listOf(
                "Learn wired doors",
                "Learn trunk",
                "Confirm dome-light fade",
                "Learn arm/disarm",
            ),
            operations.map { operation -> operation.label },
        )
        val expectedModels = mapOf(
            listOf(0x00) to setOf(KarrUnitModel.QT6_BLUE, KarrUnitModel.QT6_GREEN, KarrUnitModel.QT6_RED),
            listOf(0x01) to setOf(KarrUnitModel.QT6_BLUE, KarrUnitModel.QT6_RED),
            listOf(0x03) to setOf(KarrUnitModel.QT6_BLUE, KarrUnitModel.QT6_RED),
            listOf(0x04) to setOf(KarrUnitModel.QT6_BLUE),
        )
        operations.forEach { operation ->
            assertTrue(operation.mutating)
            val action = operation.bindings.single().action
            assertEquals("KARR Installer 1.39 managed caller", action.source)
            assertEquals(expectedModels[operation.payload], action.modelRequirement?.supportedModels)
            // Door-learn is a commissioning write: gated to Installer mode like the bump test, so
            // the implicit mode-driver drives the unit to Installer mode (dealer key) first.
            assertEquals(
                setOf(KarrDeviceMode.INSTALLER),
                action.modeRequirement?.supportedModes,
            )
        }
    }

    @Test
    fun doorAndTrunkLearnAskTheInstallerAppsWireWarningBeforeSending() {
        val operations = RecoveredWorkflowCatalog.operations
            .filter { operation -> operation.command == QtCommand.LEARN_DOORS }
            .associateBy { operation -> operation.bindings.single().action.id }

        val expectedPrompts = mapOf(
            "learn-wired-doors" to
                "Learning Doors Requires the door wire to be connected. Continue?",
            "learn-trunk" to
                "Learning Trunk Requires the trunk wire to be connected. Continue?",
            // No recovered wire warning for these two.
            "confirm-dome-light-fade" to null,
            "learn-arm-disarm" to null,
        )
        assertEquals(expectedPrompts.keys, operations.keys)
        expectedPrompts.forEach { (id, prompt) ->
            val operation = operations.getValue(id)
            val action = operation.bindings.single().action
            assertEquals(prompt, action.confirmationPrompt)
            assertEquals(prompt, operation.confirmationPrompt)
            assertEquals(prompt != null, action.requiresSendConfirmation)
            assertEquals(prompt != null, operation.requiresSendConfirmation)
        }
    }

    @Test
    fun remoteTestModeIsAnInstallerOnlyQt6RedStartStopOperation() {
        val operations = RecoveredWorkflowCatalog.operations
            .filter { operation -> operation.command == QtCommand.REMOTE_TEST_MODE }

        assertEquals(listOf(listOf(1), listOf(0)), operations.map { operation -> operation.payload })
        operations.forEach { operation ->
            assertTrue(operation.mutating)
            assertEquals(UserRole.INSTALLER, operation.lowestRole)
            val binding = operation.bindings.single()
            assertEquals("installer.tests", binding.feature.id)
            assertEquals("KARR Installer 1.39 managed caller", binding.action.source)
            assertEquals(
                setOf(KarrUnitModel.QT6_RED),
                binding.action.modelRequirement?.supportedModels,
            )
        }
    }

    @Test
    fun remoteLifecycleActionsAreAttributedToTheirCallersAndLimitedToQt6Red() {
        val dealer = RecoveredWorkflowCatalog.actionsFor("dealer.remotes")
        assertEquals(
            listOf("start-remote-learning", "stop-remote-learning", "clear-remotes"),
            dealer.map(RecoveredDeviceAction::id),
        )
        assertTrue(dealer.all { it.source == "KARR BT Dealer 3.131 managed caller" })

        val customer = RecoveredWorkflowCatalog.actionsFor("customer.remote_learning")
        assertEquals(
            listOf("start-remote-learning", "stop-remote-learning"),
            customer.map(RecoveredDeviceAction::id),
        )
        assertTrue(customer.all { it.source == "KARR BT 2.15 managed caller" })

        (dealer + customer).forEach { action ->
            assertEquals(setOf(KarrUnitModel.QT6_RED), action.modelRequirement?.supportedModels)
        }
    }

    @Test
    fun installerUnlockIsTheRecoveredDisarmedRecoveryState() {
        val action = RecoveredWorkflowCatalog.actionsFor("installer.tests")
            .single { candidate -> candidate.command == QtCommand.UNLOCK_DOORS }

        assertEquals(listOf(0), action.payload)
        assertEquals(QtSecurityState.DISARMED, action.expectedSecurityState)
        assertFalse(action.experimental)
    }

    @Test
    fun serviceModeSwitchesExposeOnlyRecoveredOrdinaryTargets() {
        val actions = RecoveredWorkflowCatalog.actionsFor("installer.mode_switches")

        assertEquals(
            setOf(
                KarrDeviceMode.INSTALLER,
                KarrDeviceMode.DEALER,
                KarrDeviceMode.USER,
                KarrDeviceMode.NO_SALE,
                KarrDeviceMode.BCA,
            ),
            actions.mapNotNull(RecoveredDeviceAction::targetMode).toSet(),
        )
        assertTrue(actions.all { action -> action.command == QtCommand.CHANGE_MODE })
        assertTrue(actions.all(RecoveredDeviceAction::mutating))
        assertTrue(actions.all(RecoveredDeviceAction::singleShot))
        assertTrue(actions.none(RecoveredDeviceAction::experimental))
        assertTrue(
            actions.none { action ->
                action.targetMode in setOf(
                    KarrDeviceMode.BOOTLOAD,
                    KarrDeviceMode.UNCONFIGURED,
                )
            },
        )
    }

    @Test
    fun modeSwitchCatalogDescriptionsStayCompact() {
        val modeDescriptions = RecoveredWorkflowCatalog.operations
            .filter { operation -> operation.command == QtCommand.CHANGE_MODE }
            .associate { operation ->
                KarrDeviceMode.entries.single { mode ->
                    mode.code == operation.payload.single()
                } to operation.description
            }

        assertEquals(
            setOf(
                KarrDeviceMode.INSTALLER,
                KarrDeviceMode.DEALER,
                KarrDeviceMode.USER,
                KarrDeviceMode.NO_SALE,
                KarrDeviceMode.BCA,
                KarrDeviceMode.VALET,
            ),
            modeDescriptions.keys,
        )
        assertTrue(modeDescriptions.values.none { description -> description.contains("Mode effect:") })
        assertEquals(
            "Changes the connected unit to recovered mode 5 (Valet).",
            modeDescriptions.getValue(KarrDeviceMode.VALET),
        )
        assertTrue(
            modeDescriptions.values.all { description ->
                description.startsWith("Changes the connected unit ") ||
                    description.startsWith("Sends the recovered ")
            },
        )
    }

    @Test
    fun valetAndServiceReturnsToUserAreConfirmed() {
        val customerReturn = RecoveredWorkflowCatalog.actionsFor("customer.valet")
            .single { action -> action.targetMode == KarrDeviceMode.USER }
        val serviceReturn = RecoveredWorkflowCatalog.actionsFor("installer.mode_switches")
            .single { action -> action.targetMode == KarrDeviceMode.USER }

        assertFalse(customerReturn.experimental)
        assertFalse(serviceReturn.experimental)
    }

    @Test
    fun confirmedModeSwitchesFollowRecoveredSourceModeGraph() {
        val actions = RecoveredWorkflowCatalog.actionsFor("installer.mode_switches")
            .associateBy(RecoveredDeviceAction::targetMode)

        assertEquals(
            RecoveredModelCompatibility.Supported,
            actions.getValue(KarrDeviceMode.INSTALLER)
                .compatibilityWith(KarrUnitModel.QT6_RED, KarrDeviceMode.DEALER),
        )
        assertTrue(
            actions.getValue(KarrDeviceMode.INSTALLER)
                .compatibilityWith(KarrUnitModel.QT6_RED, KarrDeviceMode.USER) is
                RecoveredModelCompatibility.Unsupported,
        )
        assertEquals(
            RecoveredModelCompatibility.Supported,
            actions.getValue(KarrDeviceMode.DEALER)
                .compatibilityWith(KarrUnitModel.QT6_RED, KarrDeviceMode.INSTALLER),
        )
        assertTrue(
            actions.getValue(KarrDeviceMode.BCA)
                .compatibilityWith(KarrUnitModel.QT6_RED, KarrDeviceMode.USER) is
                RecoveredModelCompatibility.Unsupported,
        )
    }

    @Test
    fun customerImmobilizerRemainsReadOnly() {
        val actions = RecoveredWorkflowCatalog.actionsFor("customer.immobilizer")

        assertEquals(1, actions.size)
        assertEquals(QtCommand.READ_STATE, actions.single().command)
        assertFalse(actions.single().mutating)
    }

    @Test
    fun destructiveExperimentalOrArmingActionsRequireSendConfirmation() {
        val actions = RecoveredWorkflowCatalog.operations
            .flatMap { operation -> operation.bindings }
            .map { binding -> binding.action }

        assertEquals(
            setOf(
                "clear-remotes",
                "reset-to-default",
                "test-alarm-output",
                "test-immobilizer-output",
                "lock-arm",
                "silent-lock",
                "clear-violations",
                // Gated by the installer app's own wire-connection warning.
                "learn-wired-doors",
                "learn-trunk",
            ),
            actions.filter { it.requiresSendConfirmation }.map { it.id }.toSet(),
        )
        assertTrue(actions.filterNot { it.mutating }.none { it.requiresSendConfirmation })
        // Every action that arms the vehicle must be gated behind a confirmation (and at least one
        // such action exists, so this is not vacuously satisfied).
        assertTrue(actions.any { it.expectedSecurityState == QtSecurityState.ARMED })
        assertTrue(
            actions.filter { it.expectedSecurityState == QtSecurityState.ARMED }
                .all { it.requiresSendConfirmation },
        )
    }

    @Test
    fun autoConnectSweepConfirmsDestructiveOrArmingOperationsAtArmTime() {
        val sweep = RecoveredWorkflowCatalog.autoConnectOperations
        // Reads and benign state-changes stay one-tap; the gate fires for destructive operations
        // and for any operation that arms the vehicle (LOCK_DOORS / SILENT_LOCK carry an ARMED
        // binding, so they confirm before the sweep broadcasts them to every unit it finds).
        assertTrue(sweep.filterNot { it.mutating }.none { it.requiresSendConfirmation })
        assertEquals(
            setOf("reset-to-default", "lock-doors-00", "silent-lock-00", "clear-violations"),
            sweep.filter { it.requiresSendConfirmation }.map { it.id }.toSet(),
        )
    }

    @Test
    fun destructiveServiceActionsRequireConfirmationMetadata() {
        val destructiveActions = listOf(
            "dealer.remotes",
            "dealer.violations",
            "installer.tests",
            "installer.immobilizer_test",
            "installer.mode_switches",
        ).flatMap(RecoveredWorkflowCatalog::actionsFor).filter { action -> action.mutating }

        assertFalse(destructiveActions.isEmpty())
        assertTrue(destructiveActions.all { action -> action.description.isNotBlank() })
        assertTrue(
            destructiveActions
                .flatMap { action -> action.payload }
                .all { value -> value in 0..0xff },
        )
    }
}
