package com.karr.key.protocol

import com.karr.key.core.FeatureCatalog
import com.karr.key.core.FeatureDefinition
import com.karr.key.core.UserRole
import java.util.Locale

data class RecoveredDeviceAction(
    val id: String,
    val label: String,
    val description: String,
    val command: QtCommand,
    val payload: List<Int> = emptyList(),
    val mutating: Boolean = false,
    val source: String,
    val preflight: RecoveredActionPreflight? = null,
    val modelRequirement: RecoveredModelRequirement? = null,
    val modeRequirement: RecoveredModeRequirement? = null,
    val targetMode: KarrDeviceMode? = null,
    val expectedSecurityState: QtSecurityState? = null,
    val singleShot: Boolean = false,
    val experimental: Boolean = false,
    val statePrecondition: RecoveredStatePrecondition? = null,
    /**
     * A recovered per-operation confirmation message lifted verbatim from the original app's button
     * handler (e.g. the installer's wire-connection warning), shown before sending. Null means the
     * generic risk-based confirmation is used.
     */
    // Installer 1.39 decompile, FRMSWTBLEInstaller.decompiled.cs: btnLearnDoor handler (:16226)
    // and btnLearnTrunk_Click (:19321).
    val confirmationPrompt: String? = null,
) {
    init {
        require(id.isNotBlank())
        require(label.isNotBlank())
        require(payload.all { value -> value in 0..0xff })
        require(!mutating || description.isNotBlank())
        require(expectedSecurityState == null || mutating) {
            "Only mutating actions can declare an expected security state."
        }
        require(!singleShot || mutating) { "Only mutating actions can be single-shot." }
        targetMode?.let { target ->
            require(mutating && command == QtCommand.CHANGE_MODE) {
                "A target mode requires a mutating CHANGE_MODE action."
            }
            require(payload == listOf(target.code)) {
                "A mode-change payload must contain only the target mode code."
            }
        }
    }

    /**
     * Whether a UI must get an explicit confirmation before sending this action: its command is
     * confirmation-gated by the same [QtCommandProfile] the raw console uses, the action is an
     * experimental candidate, it arms the vehicle (an [expectedSecurityState] of
     * [QtSecurityState.ARMED]) — so a one-tap arm can never immobilize a vehicle by accident — or
     * the original app asked its own question first (a [confirmationPrompt]).
     * Derived, so it cannot drift from the command classification.
     */
    val requiresSendConfirmation: Boolean
        get() = command.profile.requiresConfirmation || experimental ||
            expectedSecurityState == QtSecurityState.ARMED || confirmationPrompt != null

    fun packet(): ByteArray = QtProtocolCodec.generateOriginal(
        command = command,
        payload = ByteArray(payload.size) { index -> payload[index].toByte() },
    )
}

data class RecoveredOperationBinding(
    val feature: FeatureDefinition,
    val action: RecoveredDeviceAction,
    val limitation: String?,
)

/** A recovered, human-labeled payload for a command, offered as a fill-in preset by the console. */
data class RecoveredKnownPayload(
    val label: String,
    val payload: List<Int>,
)

data class RecoveredDeviceOperation(
    val id: String,
    val label: String,
    val description: String,
    val category: String,
    val bindings: List<RecoveredOperationBinding>,
) {
    init {
        require(id.isNotBlank())
        require(label.isNotBlank())
        require(bindings.isNotEmpty())
        require(bindings.map { it.action.command }.distinct().size == 1)
        require(bindings.map { it.action.payload }.distinct().size == 1)
        // Every binding must agree on the recovered confirmation prompt, so the operation's prompt
        // (read from the first binding) and its confirmation gate (which fires if any binding has
        // one) can never diverge. Without this, a multi-binding operation that carried a prompt on
        // only some bindings could let a UI skip the warning for the binding it prefers.
        require(bindings.map { it.action.confirmationPrompt }.distinct().size == 1) {
            "Bindings of an operation must share the same confirmationPrompt."
        }
    }

    val roles: Set<UserRole>
        get() = bindings.mapTo(linkedSetOf()) { binding ->
            binding.feature.requiredRole
        }

    /**
     * The least-privileged role permitted to run this operation — its access "floor". Roles rank by
     * [UserRole] declaration order (CUSTOMER, then DEALER, then INSTALLER), so anyone at or above the
     * floor is allowed. The operation card shows only this rather than every permitted role.
     */
    val lowestRole: UserRole
        get() = roles.minByOrNull { role -> role.ordinal }
            ?: bindings.first().feature.requiredRole

    val command: QtCommand
        get() = bindings.first().action.command

    val payload: List<Int>
        get() = bindings.first().action.payload

    val mutating: Boolean
        get() = bindings.first().action.mutating

    val experimental: Boolean
        get() = bindings.any { binding -> binding.action.experimental }

    /**
     * Whether a UI must confirm before sending this operation, or before arming an auto-connect
     * sweep with it: its command is confirmation-gated by the same [QtCommandProfile] the console
     * uses, the operation is experimental, any binding arms the vehicle (an expected security
     * state of [QtSecurityState.ARMED]), or any binding carries a recovered
     * [RecoveredDeviceAction.confirmationPrompt]. Derived, so it cannot drift from the
     * classification.
     */
    val requiresSendConfirmation: Boolean
        get() = command.profile.requiresConfirmation || experimental ||
            bindings.any { binding -> binding.action.expectedSecurityState == QtSecurityState.ARMED } ||
            bindings.any { binding -> binding.action.confirmationPrompt != null }

    // Safe to read the first binding: the init block requires every binding to share this prompt.
    val confirmationPrompt: String?
        get() = bindings.first().action.confirmationPrompt
}

/**
 * The 0–10 danger of a curated operation: its command's [dangerScore], nudged up by one for
 * experimental candidates whose real-world behavior is less certain (e.g. the immobilizer-output
 * test). Clamped to the same 0–10 range so it reads consistently with the console.
 */
val RecoveredDeviceOperation.dangerScore: Int
    get() {
        val experimental = bindings.any { binding -> binding.action.experimental }
        return (command.dangerScore + if (experimental) 1 else 0).coerceIn(0, 10)
    }

object RecoveredWorkflowCatalog {
    private const val CUSTOMER_SOURCE = "KARR BT 2.15 managed caller"
    private const val DEALER_SOURCE = "KARR BT Dealer 3.131 managed caller"
    private const val INSTALLER_SOURCE = "KARR Installer 1.39 managed caller"

    // A read whose only provenance is an on-hardware capture: no managed app caller was recovered
    // for it in any of the three decompiled clients, but it was confirmed to respond on a real DR1
    // CAN unit (User mode, 2026-08-17 field capture, recorded in the evidence repo's
    // dr1_field_compatibility.md). Reads only, empty payload — an empirical basis for exposure that
    // is weaker than a recovered caller and is cited honestly as such, never blurred into a
    // "recovered caller" claim.
    private const val HARDWARE_DR1_SOURCE =
        "Confirmed on a real DR1 CAN unit (User mode, 2026-08-17 capture); no managed caller recovered"

    // READ_SPECIFIC_SETTING is a hybrid and NOT payload-free: it carries a one-byte selector. It has
    // no recovered managed SEND caller, but its selector send was confirmed on the real DR1 CAN unit
    // (2026-08-17 field survey, selectors 0x00-0x15) and its response is decoded from the recovered
    // FullSettings tables. Cited distinctly so neither the hardware nor the caller basis is overstated.
    private const val HARDWARE_DR1_SELECTOR_SOURCE =
        "Selector send confirmed on a real DR1 CAN unit (2026-08-17 field survey); response decoded " +
            "from recovered FullSettings tables; no managed send caller recovered"

    private val QT6_RED_ONLY = RecoveredModelRequirement(
        supportedModels = setOf(KarrUnitModel.QT6_RED),
        supportedDescription = "QT6 RED",
    )

    private val SILENT_CONTROL_MODELS = RecoveredModelRequirement(
        supportedModels = setOf(
            KarrUnitModel.QT6_CAN,
            KarrUnitModel.QT6_BLUE,
            KarrUnitModel.QT6_RED,
            KarrUnitModel.DR1_CAN,
        ),
        supportedDescription = "QT6 CAN, QT6 BLUE, QT6 RED, or DR1 CAN",
    )

    private val QT_FAMILY_ONLY = RecoveredModelRequirement(
        supportedFamilies = setOf(KarrUnitFamily.QT),
        supportedDescription = "QT models",
    )

    private val RECOVERED_QT6_MODELS = RecoveredModelRequirement(
        supportedModels = setOf(
            KarrUnitModel.QT6_CAN,
            KarrUnitModel.QT6_BLUE,
            KarrUnitModel.QT6_GREEN,
            KarrUnitModel.QT6_RED,
        ),
        supportedDescription = "recovered QT6 models",
    )

    private val INSTALLER_BUMP_TEST_MODELS = RecoveredModelRequirement(
        supportedModels = RECOVERED_QT6_MODELS.supportedModels + KarrUnitModel.DR1_CAN,
        supportedDescription = "recovered QT6 models or DR1 CAN",
    )

    // The installer app shows the door-learn buttons only on WIRED QT6 units and hides them on
    // CAN-fitted units (QTCAN/DRDEALER). Door-learn is a hardwired door-trigger calibration on the
    // unit's own MCU, not a CAN operation; per-selector visibility recovered from the installer's
    // per-UnitId layout switch (decompile re-verified 2026-12-25).
    private val WIRED_DOOR_LEARN_MODELS = RecoveredModelRequirement(
        supportedModels = setOf(KarrUnitModel.QT6_BLUE, KarrUnitModel.QT6_GREEN, KarrUnitModel.QT6_RED),
        supportedDescription = "wired QT6 units (Blue, Green, Red)",
    )
    private val WIRED_TRUNK_LEARN_MODELS = RecoveredModelRequirement(
        supportedModels = setOf(KarrUnitModel.QT6_BLUE, KarrUnitModel.QT6_RED),
        supportedDescription = "wired QT6 Blue or Red",
    )
    private val WIRED_ARM_DISARM_LEARN_MODELS = RecoveredModelRequirement(
        supportedModels = setOf(KarrUnitModel.QT6_BLUE),
        supportedDescription = "wired QT6 Blue",
    )

    private val INSTALLER_MODE_ONLY = RecoveredModeRequirement(
        supportedModes = setOf(KarrDeviceMode.INSTALLER),
        supportedDescription = "Installer mode",
    )

    private val USER_MODE_ONLY = RecoveredModeRequirement(
        supportedModes = setOf(KarrDeviceMode.USER),
        supportedDescription = "User mode",
    )

    private val VALET_MODE_ONLY = RecoveredModeRequirement(
        supportedModes = setOf(KarrDeviceMode.VALET),
        supportedDescription = "Valet mode",
    )

    /** Modes in which the unit's settings may be written back. */
    val USER_OR_VALET_MODE = RecoveredModeRequirement(
        supportedModes = setOf(KarrDeviceMode.USER, KarrDeviceMode.VALET),
        supportedDescription = "User or Valet mode",
    )

    private val DEALER_MODE_ONLY = RecoveredModeRequirement(
        supportedModes = setOf(KarrDeviceMode.DEALER),
        supportedDescription = "Dealer mode",
    )

    private val DEALER_ENTRY_MODES = RecoveredModeRequirement(
        supportedModes = setOf(
            KarrDeviceMode.USER,
            KarrDeviceMode.INSTALLER,
            KarrDeviceMode.NO_SALE,
            KarrDeviceMode.BCA,
        ),
        supportedDescription =
            "User, Installer, No sale, or Borrowed Car Agreement (BCA) mode",
    )

    private val USER_SERVICE_RETURN_MODES = RecoveredModeRequirement(
        supportedModes = setOf(KarrDeviceMode.DEALER, KarrDeviceMode.NO_SALE),
        supportedDescription = "Dealer or No sale mode",
    )

    private val commonIdentityReads = listOf(
        read("read-state", "Read unit state", QtCommand.READ_STATE),
        read("read-mode", "Read unit mode", QtCommand.READ_MODE),
    )

    private val commonDiagnostics = listOf(
        read("read-state", "Read unit state", QtCommand.READ_STATE),
        read(
            "read-battery",
            "Read vehicle battery",
            QtCommand.READ_VEHICLE_BATTERY_VOLTAGE,
        ),
        read("read-firmware", "Read firmware version", QtCommand.READ_FIRMWARE_VERSION),
        read("read-violations", "Read violations", QtCommand.READ_VIOLATIONS),
    )

    // Reads promoted out of the raw command console. Each read's provenance is carried per-command
    // in [read] below: a recovered managed caller where one was decompiled, otherwise the on-DR1
    // hardware capture that confirmed it responds. All are harmless, payload-free reads. Grouped so
    // identity/info reads read at the Customer floor and the deeper CAN reads at the Dealer floor.
    // BUS_STATE and GMLAN_TIMING_READ are deliberately NOT here: neither has a recovered caller, and
    // the DR1 capture lists both under "not captured", so exposing them as guided operations would
    // rest on enum/profile classification alone, which the closing rule forbids. They stay in
    // QtCommand/QtCommandProfile and remain reachable only through the raw console.
    private val recoveredIdentityReads = listOf(
        read("read-vin", "Read stored VIN", QtCommand.READ_VIN),
        read("read-serial", "Read unit serial", QtCommand.READ_SERIAL),
    )

    private val recoveredInfoReads = listOf(
        read("read-io-protection", "Read IO protection", QtCommand.READ_IO_PROTECTION),
        read("read-reset-cause", "Read reset cause", QtCommand.READ_RESET_CAUSE),
        read("get-tilt-sensitivity", "Read tilt sensitivity", QtCommand.GET_TILT_SENSITIVITY),
        read("debug-message", "Read diagnostic message", QtCommand.DEBUG_MESSAGE),
    )

    private val recoveredCanReads = listOf(
        read("can-filename", "Read CAN file name", QtCommand.CAN_FILENAME),
        read("can-file-version", "Read CAN file version", QtCommand.CAN_FILE_VERSION),
        read("can-read-flag", "Read CAN flag", QtCommand.CAN_READ_FLAG),
        read("check-can-errors", "Check CAN errors", QtCommand.CHECK_CAN_ERRORS),
    )

    private val actions = mapOf(
        "customer.vehicles" to commonIdentityReads + recoveredIdentityReads,
        "customer.controls" to listOf(
            // Ignition-off precaution on the LOCK_DOORS[0] arming packet (this binding and the installer
            // "Test arm / lock") and on silent-lock: a DR1 CAN unit in User mode refused arming with the
            // engine running (owner field observation, 2026-12-25). Applied as a safety precaution; the
            // interactive surfaces gate proactively, the auto-connect sweep relies on the unit's NAK,
            // which is the backstop everywhere.
            mutate(
                id = "lock-arm",
                label = "Lock and arm",
                description = "Locks the doors and arms the connected unit.",
                command = QtCommand.LOCK_DOORS,
                payload = listOf(0),
                source = CUSTOMER_SOURCE,
                expectedSecurityState = QtSecurityState.ARMED,
                statePrecondition = RecoveredStatePrecondition.IGNITION_OFF,
            ),
        ),
        "customer.unlock" to listOf(
            mutate(
                id = "unlock-disarm",
                label = "Unlock and disarm",
                description = "Unlocks the doors and disarms the connected unit.",
                command = QtCommand.UNLOCK_DOORS,
                payload = listOf(0),
                source = CUSTOMER_SOURCE,
                expectedSecurityState = QtSecurityState.DISARMED,
            ),
        ),
        "customer.silent_controls" to listOf(
            mutate(
                id = "silent-lock",
                label = "Silent lock",
                description =
                    "Locks without arm tones using the compatible recovered command path.",
                command = QtCommand.SILENT_LOCK,
                payload = listOf(0),
                source = CUSTOMER_SOURCE,
                preflight = RecoveredActionPreflight.SILENT_CONTROL_SETTINGS,
                modelRequirement = SILENT_CONTROL_MODELS,
                expectedSecurityState = QtSecurityState.ARMED,
                statePrecondition = RecoveredStatePrecondition.IGNITION_OFF,
            ),
            mutate(
                id = "silent-unlock",
                label = "Silent unlock",
                description =
                    "Unlocks without disarm tones using the compatible recovered command path.",
                command = QtCommand.SILENT_UNLOCK,
                payload = listOf(0),
                source = CUSTOMER_SOURCE,
                preflight = RecoveredActionPreflight.SILENT_CONTROL_SETTINGS,
                modelRequirement = SILENT_CONTROL_MODELS,
                expectedSecurityState = QtSecurityState.DISARMED,
            ),
        ),
        "customer.trunk" to listOf(
            mutate(
                id = "trunk-release",
                label = "Release trunk",
                description =
                    "Activates the recovered trunk-release output on compatible QT6 RED systems.",
                command = QtCommand.VEHICLE_CONTROL,
                payload = listOf(10),
                source = CUSTOMER_SOURCE,
                preflight = RecoveredActionPreflight.QT6_RED_TRUNK_RELEASE,
                modelRequirement = QT6_RED_ONLY,
            ),
        ),
        "customer.valet" to listOf(
            mutate(
                id = "enter-valet",
                label = "Enter valet mode",
                description = "Changes the connected unit to recovered mode 5 (Valet).",
                command = QtCommand.CHANGE_MODE,
                payload = listOf(KarrDeviceMode.VALET.code),
                source = CUSTOMER_SOURCE,
                modeRequirement = USER_MODE_ONLY,
                targetMode = KarrDeviceMode.VALET,
            ),
            mutate(
                id = "return-user",
                label = "Return to user mode",
                description = "Changes the connected unit to recovered mode 2 (User).",
                command = QtCommand.CHANGE_MODE,
                payload = listOf(KarrDeviceMode.USER.code),
                source = CUSTOMER_SOURCE,
                modeRequirement = VALET_MODE_ONLY,
                targetMode = KarrDeviceMode.USER,
            ),
        ),
        "customer.immobilizer" to listOf(
            read("read-state", "Read immobilizer-related state", QtCommand.READ_STATE),
        ),
        "customer.remote_learning" to listOf(
            mutate(
                id = "start-remote-learning",
                label = "Start remote learning",
                description = "Places the connected unit into recovered remote-learning mode.",
                command = QtCommand.REMOTE_LEARN,
                payload = listOf(1),
                source = CUSTOMER_SOURCE,
                modelRequirement = QT6_RED_ONLY,
            ),
            mutate(
                id = "stop-remote-learning",
                label = "Stop remote learning",
                description = "Stops recovered remote-learning mode.",
                command = QtCommand.REMOTE_LEARN,
                payload = listOf(0),
                source = CUSTOMER_SOURCE,
                modelRequirement = QT6_RED_ONLY,
            ),
        ),
        "customer.diagnostics" to commonDiagnostics + recoveredInfoReads,
        "customer.settings" to listOf(
            read("read-settings", "Read all unit settings", QtCommand.READ_ALL_SETTINGS),
            read(
                "read-violation-inhibit",
                "Read violation inhibit settings",
                QtCommand.READ_VIOLATION_INHIBIT,
            ),
        ),
        "customer.violation_log" to violationActions(CUSTOMER_SOURCE),
        "dealer.device" to commonIdentityReads + recoveredIdentityReads + listOf(
            read("read-firmware", "Read firmware version", QtCommand.READ_FIRMWARE_VERSION),
        ),
        "dealer.settings" to listOf(
            read("read-settings", "Read all unit settings", QtCommand.READ_ALL_SETTINGS),
        ),
        "dealer.battery_ignition" to listOf(
            read(
                "read-battery",
                "Read vehicle battery",
                QtCommand.READ_VEHICLE_BATTERY_VOLTAGE,
            ),
            read("read-state", "Read ignition, door, and movement state", QtCommand.READ_STATE),
        ),
        "dealer.remotes" to listOf(
            mutate(
                id = "start-remote-learning",
                label = "Start remote learning",
                description = "Places the connected unit into recovered remote-learning mode.",
                command = QtCommand.REMOTE_LEARN,
                payload = listOf(1),
                source = DEALER_SOURCE,
                modelRequirement = QT6_RED_ONLY,
            ),
            mutate(
                id = "stop-remote-learning",
                label = "Stop remote learning",
                description = "Stops recovered remote-learning mode.",
                command = QtCommand.REMOTE_LEARN,
                payload = listOf(0),
                source = DEALER_SOURCE,
                modelRequirement = QT6_RED_ONLY,
            ),
            mutate(
                id = "clear-remotes",
                label = "Clear learned remotes",
                description = "Clears remotes stored by the connected unit.",
                command = QtCommand.CLEAR_REMOTES,
                source = DEALER_SOURCE,
                modelRequirement = QT6_RED_ONLY,
            ),
        ),
        "dealer.violations" to violationActions(DEALER_SOURCE),
        "dealer.diagnostics" to commonDiagnostics + recoveredInfoReads + recoveredCanReads,
        "installer.unit" to commonIdentityReads + recoveredIdentityReads,
        "installer.fitment" to commonIdentityReads + listOf(
            read(
                "read-battery",
                "Read vehicle battery",
                QtCommand.READ_VEHICLE_BATTERY_VOLTAGE,
            ),
            // Each selector is a distinct installer learn step, confirmed at its own button
            // handler. The meaning is the handler, not EnumQTDoorId; there is deliberately no 2.
            mutate(
                id = "learn-wired-doors",
                label = "Learn wired doors",
                description =
                    "Recovered installer door-learn step: LEARN_DOORS selector 0 (wired doors), " +
                        "confirmed at the installer app's 'Learn Door' button (btnLearnDoor -> " +
                        "lblWiredDoorsFinal). The original shows this only on wired QT6 units " +
                        "and only when ActiveLowDoors is On.",
                command = QtCommand.LEARN_DOORS,
                payload = listOf(0x00),
                source = INSTALLER_SOURCE,
                modelRequirement = WIRED_DOOR_LEARN_MODELS,
                modeRequirement = INSTALLER_MODE_ONLY,
                confirmationPrompt =
                    "Learning Doors Requires the door wire to be connected. Continue?",
            ),
            mutate(
                id = "learn-trunk",
                label = "Learn trunk",
                description =
                    "Recovered installer door-learn step: LEARN_DOORS selector 1 (trunk), " +
                        "confirmed at the installer app's 'Learn Trunk' button (btnLearnTrunk -> " +
                        "lblTrunkFinal). Shown only on wired QT6 Blue/Red when ActiveLowTrunk " +
                        "is On.",
                command = QtCommand.LEARN_DOORS,
                payload = listOf(0x01),
                source = INSTALLER_SOURCE,
                modelRequirement = WIRED_TRUNK_LEARN_MODELS,
                modeRequirement = INSTALLER_MODE_ONLY,
                confirmationPrompt =
                    "Learning Trunk Requires the trunk wire to be connected. Continue?",
            ),
            mutate(
                id = "confirm-dome-light-fade",
                label = "Confirm dome-light fade",
                description =
                    "Recovered installer door-learn step: LEARN_DOORS selector 3 (dome-light " +
                        "fade confirmation), confirmed at the installer app's dome-light " +
                        "confirmation button (btnDomeLightOkay). The second step of the " +
                        "dome-light-fade flow, on wired QT6 Blue/Red.",
                command = QtCommand.LEARN_DOORS,
                payload = listOf(0x03),
                source = INSTALLER_SOURCE,
                modelRequirement = WIRED_TRUNK_LEARN_MODELS,
                modeRequirement = INSTALLER_MODE_ONLY,
            ),
            mutate(
                id = "learn-arm-disarm",
                label = "Learn arm/disarm",
                description =
                    "Recovered installer door-learn step: LEARN_DOORS selector 4 (dealer " +
                        "arm/disarm learn), confirmed at the installer app's arm/disarm learn " +
                        "button (btnLearnArmDisarm). Reached from the installer's " +
                        "arm/disarm-learn button; in practice wired QT6 Blue only.",
                command = QtCommand.LEARN_DOORS,
                payload = listOf(0x04),
                source = INSTALLER_SOURCE,
                modelRequirement = WIRED_ARM_DISARM_LEARN_MODELS,
                modeRequirement = INSTALLER_MODE_ONLY,
            ),
        ),
        "installer.checks" to commonDiagnostics + recoveredCanReads + listOf(
            readRemotes(),
        ),
        "installer.tests" to listOf(
            mutate(
                id = "bump-test",
                label = "Run bump test",
                description = "Runs the recovered installer bump-test command.",
                command = QtCommand.BUMP_TEST,
                payload = listOf(1),
                source = INSTALLER_SOURCE,
                modelRequirement = INSTALLER_BUMP_TEST_MODELS,
                modeRequirement = INSTALLER_MODE_ONLY,
            ),
            mutate(
                id = "bump-test-stop",
                label = "Stop bump test",
                description =
                    "Sends the installer app's bump-test off byte (payload 0), which the app " +
                        "sends automatically when backing out of the bump-test screen. The byte " +
                        "is never labelled in the original app and this stop has not been " +
                        "exercised on hardware.",
                command = QtCommand.BUMP_TEST,
                payload = listOf(0),
                source = INSTALLER_SOURCE,
                modelRequirement = INSTALLER_BUMP_TEST_MODELS,
                modeRequirement = INSTALLER_MODE_ONLY,
            ),
            mutate(
                id = "test-lock",
                label = "Test arm / lock",
                description = "Runs the recovered installer lock validation.",
                command = QtCommand.LOCK_DOORS,
                payload = listOf(0),
                source = INSTALLER_SOURCE,
                statePrecondition = RecoveredStatePrecondition.IGNITION_OFF,
            ),
            mutate(
                id = "test-unlock",
                label = "Test disarm / unlock",
                description =
                    "Runs the recovered installer recovery step used to return the vehicle " +
                        "to a non-immobilized, disarmed state.",
                command = QtCommand.UNLOCK_DOORS,
                payload = listOf(0),
                source = INSTALLER_SOURCE,
                expectedSecurityState = QtSecurityState.DISARMED,
            ),
            mutate(
                id = "test-trunk",
                label = "Test trunk output",
                description = "Runs the recovered installer trunk-output validation.",
                command = QtCommand.VEHICLE_CONTROL,
                payload = listOf(10),
                source = INSTALLER_SOURCE,
            ),
            mutate(
                id = "test-oem-disarm",
                label = "Test OEM disarm output",
                description =
                    "Runs the recovered installer OEM-disarm output test: VEHICLE_CONTROL " +
                        "output selector 0 (the EnumQTOutputs Output_OEM_Disarm ordinal), " +
                        "confirmed at the installer app's 'Test OEM Disarm' button.",
                command = QtCommand.VEHICLE_CONTROL,
                payload = listOf(0),
                source = INSTALLER_SOURCE,
            ),
            mutate(
                id = "test-horn",
                label = "Test horn output",
                description =
                    "Runs the recovered installer horn output test: VEHICLE_CONTROL output " +
                        "selector 1 (the EnumQTOutputs Horn ordinal), confirmed at the " +
                        "installer app's 'Test Horn' button.",
                command = QtCommand.VEHICLE_CONTROL,
                payload = listOf(1),
                source = INSTALLER_SOURCE,
            ),
            mutate(
                id = "test-park-lights",
                label = "Test park-lights output",
                description =
                    "Runs the recovered installer park-lights output test: VEHICLE_CONTROL " +
                        "output selector 3 (the EnumQTOutputs Park_Lights ordinal), confirmed " +
                        "at the installer app's 'Test Park Lights' button.",
                command = QtCommand.VEHICLE_CONTROL,
                payload = listOf(3),
                source = INSTALLER_SOURCE,
            ),
            mutate(
                id = "test-oem-trigger",
                label = "Test OEM trigger output",
                description =
                    "Runs the recovered installer OEM-trigger output test: VEHICLE_CONTROL " +
                        "output selector 4 (the EnumQTOutputs OEM_Trigger ordinal), confirmed " +
                        "at the installer app's 'Test Trigger OEM Output' button.",
                command = QtCommand.VEHICLE_CONTROL,
                payload = listOf(4),
                source = INSTALLER_SOURCE,
            ),
            mutate(
                id = "test-alarm-output",
                label = "Run experimental alarm-output test",
                description =
                    "Drives the recovered alarm output once: VEHICLE_CONTROL with output " +
                        "selector 7, the EnumQTOutputs Output_Alarm ordinal. The selector " +
                        "mechanism is confirmed by the installer app's recovered Vehicle_Control " +
                        "output tests (OEM disarm, horn, immobilizer, park lights, OEM trigger, " +
                        "trunk), but no recovered caller sends this exact output, so a protocol " +
                        "acknowledgement does not prove the siren physically sounded.",
                command = QtCommand.VEHICLE_CONTROL,
                payload = listOf(7),
                source = INSTALLER_SOURCE,
                singleShot = true,
                experimental = true,
            ),
            mutate(
                id = "start-remote-test",
                label = "Start remote test",
                description = "Starts recovered RF remote-test mode.",
                command = QtCommand.REMOTE_TEST_MODE,
                payload = listOf(1),
                source = INSTALLER_SOURCE,
                modelRequirement = QT6_RED_ONLY,
            ),
            mutate(
                id = "stop-remote-test",
                label = "Stop remote test",
                description = "Stops recovered RF remote-test mode.",
                command = QtCommand.REMOTE_TEST_MODE,
                payload = listOf(0),
                source = INSTALLER_SOURCE,
                modelRequirement = QT6_RED_ONLY,
            ),
        ),
        "installer.immobilizer_test" to listOf(
            mutate(
                id = "test-immobilizer-output",
                label = "Run experimental immobilizer-output test",
                description =
                    "Sends the hidden installer test candidate once and records the response. " +
                        "A protocol acknowledgement does not prove physical immobilization.",
                command = QtCommand.VEHICLE_CONTROL,
                payload = listOf(2),
                source = INSTALLER_SOURCE,
                preflight = RecoveredActionPreflight.IGNITION_OFF,
                modelRequirement = QT_FAMILY_ONLY,
                singleShot = true,
                experimental = true,
                statePrecondition = RecoveredStatePrecondition.IGNITION_OFF,
            ),
        ),
        "dealer.snow_window" to listOf(
            mutate(
                id = "set-snow-window",
                label = "Set snow-mode window",
                description =
                    "Sets a temporary reduced-sensitivity window (duration in hours).",
                command = QtCommand.SNOW_MODE,
                // The recovered minimum duration; the operation screen replaces it at send time
                // with the hours the user enters.
                payload = listOf(SnowMode.MIN_HOURS),
                source = DEALER_SOURCE,
            ),
        ),
        "installer.mode_switches" to listOf(
            modeSwitch(
                id = "switch-installer-mode",
                target = KarrDeviceMode.INSTALLER,
                sourceModes = DEALER_MODE_ONLY,
                source = INSTALLER_SOURCE,
                experimental = false,
            ),
            modeSwitch(
                id = "switch-dealer-mode",
                target = KarrDeviceMode.DEALER,
                sourceModes = DEALER_ENTRY_MODES,
                source = "$DEALER_SOURCE and $INSTALLER_SOURCE",
                experimental = false,
            ),
            modeSwitch(
                id = "switch-user-mode",
                target = KarrDeviceMode.USER,
                sourceModes = USER_SERVICE_RETURN_MODES,
                source = DEALER_SOURCE,
                experimental = false,
            ),
            modeSwitch(
                id = "switch-no-sale-mode",
                target = KarrDeviceMode.NO_SALE,
                sourceModes = DEALER_MODE_ONLY,
                source = DEALER_SOURCE,
                experimental = false,
            ),
            modeSwitch(
                id = "switch-bca-mode",
                target = KarrDeviceMode.BCA,
                sourceModes = DEALER_MODE_ONLY,
                source = DEALER_SOURCE,
                experimental = false,
            ),
        ),
        "installer.repair" to commonDiagnostics + recoveredInfoReads,
        "installer.removal" to listOf(
            read("read-state", "Read unit state", QtCommand.READ_STATE),
            read("read-mode", "Read unit mode", QtCommand.READ_MODE),
        ),
        "installer.battery_removal" to listOf(
            read(
                "read-battery",
                "Read vehicle battery",
                QtCommand.READ_VEHICLE_BATTERY_VOLTAGE,
            ),
            read("read-state", "Read unit state", QtCommand.READ_STATE),
        ),
        "installer.settings" to listOf(
            read("read-settings", "Read all unit settings", QtCommand.READ_ALL_SETTINGS),
            read(
                id = "read-specific-setting",
                label = "Read specific unit setting",
                command = QtCommand.READ_SPECIFIC_SETTING,
                payload = listOf(0x00),
            ),
            read(
                "read-violation-inhibit",
                "Read violation inhibit settings",
                QtCommand.READ_VIOLATION_INHIBIT,
            ),
            mutate(
                id = "reset-to-default",
                label = "Reset unit to factory defaults",
                description =
                    "Sends the recovered installer factory-reset command (RESET_TO_DEFAULT) " +
                        "once, restoring the unit's configurable settings to their defaults. " +
                        "Confirmed at the installer app's install-fitment reset step, where it " +
                        "is sent with no payload.",
                command = QtCommand.RESET_TO_DEFAULT,
                source = INSTALLER_SOURCE,
            ),
        ),
    )

    val featureIdsWithDeviceActions: Set<String>
        get() = actions.keys

    /**
     * User-facing operations are keyed by the packet they send. Role-specific
     * tools remain bindings so authorization and model checks are preserved
     * without listing the same device operation more than once.
     */
    val operations: List<RecoveredDeviceOperation> by lazy {
        FeatureCatalog.all
            .flatMap { feature ->
                actionsFor(feature.id).map { action ->
                    RecoveredOperationBinding(
                        feature = feature,
                        action = action,
                        limitation = limitationFor(feature.id),
                    )
                }
            }
            .groupBy { binding -> binding.action.operationId() }
            .map { (id, bindings) ->
                val first = bindings.first().action
                RecoveredDeviceOperation(
                    id = id,
                    label = canonicalLabel(first),
                    description = canonicalDescription(first),
                    category = when {
                        bindings.all { binding -> binding.action.experimental } ->
                            "Experimental"
                        first.mutating -> "Commands"
                        else -> "Reads"
                    },
                    bindings = bindings,
                )
            }
    }

    fun operationById(operationId: String): RecoveredDeviceOperation? =
        operations.firstOrNull { operation -> operation.id == operationId }

    /**
     * Known, non-empty payloads recovered for each command, so the raw command console can offer
     * them as one-tap presets instead of the tester hand-entering hex. Derived from [operations],
     * so it stays in sync with the curated catalog; commands whose only recovered form takes no
     * payload (plain reads, clears) are absent because an empty payload is already the default.
     */
    val knownPayloadsByCommand: Map<QtCommand, List<RecoveredKnownPayload>> by lazy {
        operations
            .filter { operation -> operation.payload.isNotEmpty() }
            .groupBy { operation -> operation.command }
            .mapValues { (_, commandOperations) ->
                commandOperations
                    .map { operation -> RecoveredKnownPayload(operation.label, operation.payload) }
                    .distinctBy { known -> known.payload }
                    .sortedBy { known -> known.payload.firstOrNull() ?: -1 }
            }
    }

    /**
     * Operations offered for auto-connect & send: every read plus the standard mutating commands,
     * with Reads listed first. Excluded: experimental operations (the single-shot immobilizer-output
     * test, whose safety depends on an interactive ignition-off preflight), standalone mode
     * switches (CHANGE_MODE) — a mode change now happens implicitly, driving a unit to a selected
     * command's required mode before sending, rather than being chosen on its own — and the
     * door-learn steps, a per-unit physically-interactive calibration sequence rather than a
     * fleet action. The bump test, snow mode and the remote learn/test/clear operations are
     * likewise left out (see the filters below).
     */
    val autoConnectOperations: List<RecoveredDeviceOperation> by lazy {
        operations
            .filterNot { operation -> operation.category == "Experimental" }
            .filterNot { operation -> operation.command == QtCommand.CHANGE_MODE }
            // This read requires an explicit user-selected setting payload.
            .filterNot { operation -> operation.command == QtCommand.READ_SPECIFIC_SETTING }
            // Door-learn is a multi-step, physically-interactive installer calibration (open a
            // door, learn it, read back the result): one selector fired out of order and out of
            // physical context across a fleet is meaningless, so it stays a per-unit operation
            // like the other interactive / per-unit cases excluded above.
            .filterNot { operation -> operation.command == QtCommand.LEARN_DOORS }
            // The bump test (and its stop) is a per-unit interactive sensor self-test, not a fleet
            // "arm & send" action — excluded like door-learn.
            .filterNot { operation -> operation.command == QtCommand.BUMP_TEST }
            // Snow mode: the set needs a user-entered duration, so it is not a blanket fleet action.
            .filterNot { operation -> operation.command == QtCommand.SNOW_MODE }
            // Remote learning and remote test open an interactive window on one unit (someone has
            // to press a fob), and clearing remotes erases every paired fob: none belongs in an
            // unattended sweep.
            .filterNot { operation -> operation.command == QtCommand.REMOTE_LEARN }
            .filterNot { operation -> operation.command == QtCommand.REMOTE_TEST_MODE }
            .filterNot { operation -> operation.command == QtCommand.CLEAR_REMOTES }
            .sortedWith(compareBy({ operation -> operation.category != "Reads" }, { it.label }))
    }

    fun actionsFor(featureId: String): List<RecoveredDeviceAction> =
        actions[featureId].orEmpty()

    fun limitationFor(featureId: String): String? = when (featureId) {
        "customer.immobilizer" ->
            "The recovered customer application changes immobilizer state through its " +
                "authorized server-messaging path. The direct BLE evidence supports state " +
                "inspection, not a customer immobilizer mutation."
        "installer.immobilizer_test" ->
            "This is a candidate recovered from a hidden experimental installer handler: " +
                "VEHICLE_CONTROL with output selector 2. Unit acknowledgement and physical " +
                "immobilizer behavior are intentionally reported as separate observations. " +
                "The preserved installer test sequence uses UNLOCK_DOORS to return to a " +
                "non-immobilized state and requires the technician to verify that result."
        "installer.mode_switches" ->
            "The Installer, Dealer, User, No sale, and Borrowed Car Agreement (BCA) " +
                "transitions have been confirmed by READ_MODE on authorized hardware. Each sends " +
                "CHANGE_MODE once, then requires a fresh READ_MODE to confirm the unit's actual " +
                "mode. Bootload uses a separate protocol path, and no ordinary Unconfigured " +
                "transition was recovered, so neither is exposed here."
        "dealer.snow_window" ->
            "This sets the recovered snow-mode window (a temporary reduced-sensitivity duration) " +
                "with a no-hex hours field. The recovered dealer app reads the current window back " +
                "from the unit's live status / BLE advertisement, not from a reply to this command; " +
                "that advertisement field is not yet reproduced here, so the app can set the window " +
                "but cannot display the current one. Reading it back is a tracked research item."
        else -> null
    }

    private fun violationActions(source: String) = listOf(
        read("read-violations", "Read violations", QtCommand.READ_VIOLATIONS),
        mutate(
            id = "clear-violations",
            label = "Clear violations",
            description = "Clears violation history stored by the connected unit.",
            command = QtCommand.CLEAR_VIOLATIONS,
            source = source,
        ),
    )

    private fun read(
        id: String,
        label: String,
        command: QtCommand,
        payload: List<Int> = emptyList(),
        modelRequirement: RecoveredModelRequirement? = null,
    ) = RecoveredDeviceAction(
        id = id,
        label = label,
        description = "Requests ${command.name} from the authenticated unit.",
        command = command,
        payload = payload,
        modelRequirement = modelRequirement,
        source = when (command) {
            // Caller-recovered: a managed read caller or response parser was decompiled from the
            // customer client (QTAP 2.15) — StartPage's mode/state/battery/firmware reads, the
            // FullSettings and ViolationViewModel readers, and the recovered response handlers.
            QtCommand.READ_ALL_SETTINGS,
            QtCommand.READ_VIOLATION_INHIBIT,
            QtCommand.READ_STATE,
            QtCommand.READ_MODE,
            QtCommand.READ_VIN,
            QtCommand.READ_VEHICLE_BATTERY_VOLTAGE,
            QtCommand.READ_FIRMWARE_VERSION,
            QtCommand.READ_VIOLATIONS,
            QtCommand.CAN_READ_FLAG,
            QtCommand.CHECK_CAN_ERRORS,
            -> CUSTOMER_SOURCE
            // Caller-recovered from the installer client only: btnViewRemotes_Click sends it, the
            // 8x5-byte RemoteModel response parser is installer-only, and no customer or dealer
            // caller exists.
            QtCommand.READ_REMOTES -> INSTALLER_SOURCE
            // Hardware-confirmed only: no managed caller recovered, but confirmed responding on a
            // real DR1 CAN unit (see HARDWARE_DR1_SOURCE / dr1_field_compatibility.md).
            QtCommand.READ_SERIAL,
            QtCommand.DEBUG_MESSAGE,
            QtCommand.GET_TILT_SENSITIVITY,
            QtCommand.READ_RESET_CAUSE,
            QtCommand.READ_IO_PROTECTION,
            QtCommand.CAN_FILENAME,
            QtCommand.CAN_FILE_VERSION,
            -> HARDWARE_DR1_SOURCE
            // Hybrid, not payload-free: a hardware-confirmed selector send plus a caller-derived
            // decoder (see HARDWARE_DR1_SELECTOR_SOURCE).
            QtCommand.READ_SPECIFIC_SETTING -> HARDWARE_DR1_SELECTOR_SOURCE
            // Fail closed: a read may not be exposed without an explicit provenance decision above.
            // Never fall back to a generic "recovered" claim — that is how BUS_STATE and
            // GMLAN_TIMING_READ were once exposed on classification alone.
            else -> error(
                "read() has no provenance mapping for $command: add it to the caller-recovered or " +
                    "hardware-confirmed list, or do not expose it as a guided read.",
            )
        },
    )

    private fun readRemotes() = read(
        id = "read-remotes",
        label = "Read learned remotes",
        command = QtCommand.READ_REMOTES,
        modelRequirement = QT6_RED_ONLY,
    )

    private fun mutate(
        id: String,
        label: String,
        description: String,
        command: QtCommand,
        payload: List<Int> = emptyList(),
        source: String,
        preflight: RecoveredActionPreflight? = null,
        modelRequirement: RecoveredModelRequirement? = null,
        modeRequirement: RecoveredModeRequirement? = null,
        targetMode: KarrDeviceMode? = null,
        expectedSecurityState: QtSecurityState? = null,
        singleShot: Boolean = false,
        experimental: Boolean = false,
        statePrecondition: RecoveredStatePrecondition? = null,
        confirmationPrompt: String? = null,
    ) = RecoveredDeviceAction(
        id = id,
        label = label,
        description = description,
        command = command,
        payload = payload,
        mutating = true,
        source = source,
        preflight = preflight,
        modelRequirement = modelRequirement,
        modeRequirement = modeRequirement,
        targetMode = targetMode,
        expectedSecurityState = expectedSecurityState,
        singleShot = singleShot,
        experimental = experimental,
        statePrecondition = statePrecondition,
        confirmationPrompt = confirmationPrompt,
    )

    private fun modeSwitch(
        id: String,
        target: KarrDeviceMode,
        sourceModes: RecoveredModeRequirement,
        source: String,
        experimental: Boolean = true,
    ) = mutate(
        id = id,
        label = "Switch to ${target.displayName} mode",
        description =
            "Sends the recovered ${target.displayName} mode transition once, then reads the " +
                "unit mode back before reporting success.",
        command = QtCommand.CHANGE_MODE,
        payload = listOf(target.code),
        source = source,
        modeRequirement = sourceModes,
        targetMode = target,
        singleShot = true,
        experimental = experimental,
    )

    private fun RecoveredDeviceAction.operationId(): String = buildString {
        append(command.name.lowercase(Locale.US).replace('_', '-'))
        payload.forEach { value ->
            append('-')
            append(value.toString(16).padStart(2, '0'))
        }
    }

    private fun canonicalLabel(action: RecoveredDeviceAction): String = when {
        action.command == QtCommand.READ_STATE -> "Read unit state"
        action.command == QtCommand.LOCK_DOORS && action.payload == listOf(0) ->
            "Lock and arm"
        action.command == QtCommand.UNLOCK_DOORS && action.payload == listOf(0) ->
            "Unlock and disarm"
        action.command == QtCommand.VEHICLE_CONTROL && action.payload == listOf(10) ->
            "Activate trunk output"
        else -> action.label
    }

    private fun canonicalDescription(action: RecoveredDeviceAction): String = when {
        action.command == QtCommand.READ_STATE ->
            "Reads the connected unit's operating, security, ignition, door, movement, " +
                "and immobilizer-related state."
        action.command == QtCommand.READ_MODE ->
            "Reads the connected unit's model, operating mode, and security state."
        action.command == QtCommand.UNLOCK_DOORS && action.payload == listOf(0) ->
            "Unlocks the doors and disarms the connected unit."
        action.command == QtCommand.READ_VEHICLE_BATTERY_VOLTAGE ->
            "Reads the vehicle battery voltage reported by the connected unit."
        action.command == QtCommand.READ_FIRMWARE_VERSION ->
            "Reads the connected unit's firmware and hardware version information."
        action.command == QtCommand.READ_VIOLATIONS ->
            "Reads locally stored alarm and violation history from the connected unit."
        action.command == QtCommand.READ_ALL_SETTINGS ->
            "Reads the connected unit's configurable security and control settings."
        action.command == QtCommand.READ_SPECIFIC_SETTING ->
            "Reads one selected security or control setting. Confirmed on DR1; other unit " +
                "types remain available for compatibility testing."
        action.command == QtCommand.READ_VIOLATION_INHIBIT ->
            "Reads which alarm and violation inputs are currently inhibited."
        action.command == QtCommand.READ_REMOTES ->
            "Reads the learned remote-control records stored by the connected unit."
        action.command == QtCommand.VEHICLE_CONTROL && action.payload == listOf(10) ->
            "Activates the recovered trunk-release output for an authorized validation."
        else -> action.description
    }

}
