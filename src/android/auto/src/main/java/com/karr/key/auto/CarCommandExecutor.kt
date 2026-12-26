package com.karr.key.auto

import com.karr.key.ble.BleCommandExchange
import com.karr.key.ble.BleCommandExchangeResult
import com.karr.key.ble.BleController
import com.karr.key.ble.BleModeChangeExchange
import com.karr.key.ble.BleModeChangeResult
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.ModeChangeStage
import com.karr.key.ble.disconnectByUser
import com.karr.key.core.Session
import com.karr.key.core.UserRole
import com.karr.key.data.LocalDeviceReadStore
import com.karr.key.data.LocalOperationState
import com.karr.key.data.LocalOperationStore
import com.karr.key.data.journalDisconnect
import com.karr.key.protocol.KarrDeviceMode
import com.karr.key.protocol.KarrUnitModel
import com.karr.key.protocol.LIVE_STATUS_POLL_READ_TIMEOUT_MILLIS
import com.karr.key.protocol.LiveUnitStatus
import com.karr.key.protocol.QtCommand
import com.karr.key.protocol.QtDecodedResponse
import com.karr.key.protocol.QtErrorCode
import com.karr.key.protocol.QtPacket
import com.karr.key.protocol.QtProtocolCodec
import com.karr.key.protocol.QtResponseDecoder
import com.karr.key.protocol.RecoveredDeviceAction
import com.karr.key.protocol.RecoveredDeviceOperation
import com.karr.key.protocol.RecoveredPreflightDecision
import com.karr.key.protocol.evaluate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface CarOperationOutcome {
    data class ReadCompleted(val decoded: QtDecodedResponse?) : CarOperationOutcome
    data class CommandAcknowledged(val message: String) : CarOperationOutcome
    data class ModeConfirmed(val targetMode: KarrDeviceMode) : CarOperationOutcome
    data class Blocked(val reason: String) : CarOperationOutcome
    data class Failed(val reason: String) : CarOperationOutcome
}

internal fun CarOperationOutcome.summary(): String = when (this) {
    is CarOperationOutcome.CommandAcknowledged -> message
    is CarOperationOutcome.ModeConfirmed -> "Unit reports ${targetMode.displayName} mode."
    is CarOperationOutcome.ReadCompleted -> decoded?.heading ?: "No response data was decoded."
    is CarOperationOutcome.Blocked -> reason
    is CarOperationOutcome.Failed -> reason
}

/** A read's title and body for the car result screen. */
internal data class CarReadResult(val title: String, val body: String)

/**
 * The full result of a tapped read, for display on its own car screen rather than a transient
 * toast: a successful read shows the decoded heading and every decoded line (unit state, battery,
 * VIN, …) so the detail is actually visible on the head unit, not just saved to phone history. A
 * block or failure shows its reason under the operation's label. Pure so it is unit-tested.
 */
internal fun CarOperationOutcome.readResult(operationLabel: String): CarReadResult = when (this) {
    is CarOperationOutcome.ReadCompleted ->
        if (decoded != null && decoded.lines.isNotEmpty()) {
            CarReadResult(decoded.heading, decoded.lines.joinToString("\n"))
        } else {
            CarReadResult(operationLabel, "The unit responded, but there was nothing to decode.")
        }
    is CarOperationOutcome.CommandAcknowledged -> CarReadResult(operationLabel, message)
    is CarOperationOutcome.ModeConfirmed ->
        CarReadResult(operationLabel, "Unit reports ${targetMode.displayName} mode.")
    is CarOperationOutcome.Blocked -> CarReadResult(operationLabel, reason)
    is CarOperationOutcome.Failed -> CarReadResult(operationLabel, reason)
}

/**
 * Sends a car-visible operation and logs it, built directly on the same platform-free
 * primitives [com.karr.key.ui.DeviceOperationExecutor] uses on the phone
 * ([BleCommandExchange], [BleModeChangeExchange], preflight evaluation) rather than that file
 * itself, since `android:auto` cannot depend on `android:app`.
 *
 * Deliberately not replicated here: auto-driving the unit through intermediate modes before a
 * blocked command, timeout-to-security-state reconciliation retries, and immobilizer-recovery
 * status gating. Each is a multi-step, multi-second automated sequence that's a reasonable phone
 * convenience but not something that should silently kick off from a car head unit tap — a
 * mode-blocked operation here just reports the block reason instead of auto-resolving it.
 *
 * The one follow-up it does make is a single read-only READ_MODE after an arm/disarm command, so
 * the connected screen's armed line isn't left stale. It neither retries nor changes the outcome,
 * and the outcome doesn't wait for it.
 */
internal class CarCommandExecutor(
    private val controller: BleController,
    private val operationStore: LocalOperationStore,
    private val deviceReadStore: LocalDeviceReadStore,
    /** Lives as long as the car session: for work that must outlast the screen that started it. */
    val sessionScope: CoroutineScope,
) {
    private val exchange = BleCommandExchange(controller)
    private val modeChangeExchange = BleModeChangeExchange(controller)

    /**
     * True while a mutating command runs, from whichever screen started it. Not the controller's
     * command lock, which reads, preflights and refreshes also hold.
     */
    val mutatingInFlight = MutableStateFlow(false)

    /** The connection screen's polled status, held here so every car screen gates on the same one. */
    var live = CarLiveStatus()

    /** The connected unit's polled state; null when not Ready or nothing is held for this unit. */
    fun liveStatus(): LiveUnitStatus? {
        val ready = controller.state.value as? BleSessionState.Ready ?: return null
        return live.takeIf { it.address == ready.address }?.status
    }

    fun close() {
        deviceReadStore.close()
    }

    /**
     * The user's Disconnect row: the polite disconnect, journaled like the phone's. Starts at once
     * on the session scope and cannot be cancelled, so leaving the screen never strands the link.
     */
    fun disconnectByUser() {
        val unit = (controller.state.value as? BleSessionState.Ready)?.let { it.name ?: it.address }
        sessionScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                journalDisconnect(controller.disconnectByUser(), unit) { operationStore }
            }
        }
    }

    /** A mutating operation is refused, and not logged, while another one is still running. */
    suspend fun execute(
        operation: RecoveredDeviceOperation,
        session: Session,
        deviceAuthenticated: Boolean,
        unitModel: KarrUnitModel?,
        unitMode: KarrDeviceMode?,
    ): CarOperationOutcome {
        val run: suspend () -> CarOperationOutcome = {
            executeUnguarded(operation, session, deviceAuthenticated, unitModel, unitMode)
        }
        if (!CarOperationPolicy.requiresConfirmation(operation)) return run()
        return mutatingInFlight.exclusively(
            busy = CarOperationOutcome.Blocked(COMMAND_IN_PROGRESS),
            command = run,
        )
    }

    private suspend fun executeUnguarded(
        operation: RecoveredDeviceOperation,
        session: Session,
        deviceAuthenticated: Boolean,
        unitModel: KarrUnitModel?,
        unitMode: KarrDeviceMode?,
    ): CarOperationOutcome {
        val blockingReason = CarOperationPolicy.blockingReason(
            operation = operation,
            session = session,
            deviceAuthenticated = deviceAuthenticated,
            unitModel = unitModel,
            unitMode = unitMode,
            liveStatus = liveStatus(),
        )
        if (blockingReason != null) {
            return CarOperationOutcome.Blocked(blockingReason)
        }
        // CarOperationPolicy.blockingReason already returned for a missing binding above.
        val binding = checkNotNull(CarOperationPolicy.customerBinding(operation))

        val preflightDecision = runPreflight(binding.action)
        val executableAction = when (preflightDecision) {
            is RecoveredPreflightDecision.Allowed -> binding.action.copy(
                command = preflightDecision.commandOverride ?: binding.action.command,
            )
            is RecoveredPreflightDecision.Denied ->
                return CarOperationOutcome.Blocked(preflightDecision.reason)
        }

        val connectedScope = when (val state = controller.state.value) {
            is BleSessionState.Ready -> state.name ?: state.address
            else -> "no-ready-device"
        }
        // NonCancellable so a stored operation's id can't be lost to a cancellation.
        val storedOperation = withContext(Dispatchers.IO + NonCancellable) {
            runCatching {
                operationStore.enqueue(
                    role = binding.feature.requiredRole,
                    type = "AUTO_${executableAction.command.name}",
                    scope = connectedScope,
                    payload = "payload_bytes=${executableAction.payload.size}",
                ).also { created ->
                    operationStore.updateState(
                        id = created.id,
                        state = LocalOperationState.IN_FLIGHT,
                        attempts = 1,
                    )
                }
            }.getOrNull()
        }

        try {
            executableAction.targetMode?.let { targetMode ->
                return executeModeChange(executableAction, targetMode, storedOperation?.id)
            }
            // Whatever the outcome: a command that timed out may still have reached the unit.
            val refresh: (suspend () -> Unit)? =
                if (changesSecurityState(executableAction)) ::refreshSecurityState else null
            return sessionScope.returningBeforeFollowUp(refresh) {
                executeStandardCommand(executableAction, unitModel, storedOperation?.id)
            }
        } catch (cancelled: CancellationException) {
            // The command may or may not have reached the unit; never leave it IN_FLIGHT.
            // Conditional: the cancellation can surface just after a final state was written.
            storedOperation?.id?.let { id ->
                withContext(Dispatchers.IO + NonCancellable) {
                    runCatching {
                        operationStore.failIfInFlight(id, "Interrupted before the result was known.")
                    }
                }
            }
            throw cancelled
        }
    }

    /**
     * One live-status poll tick behind the live-read gate, evaluated once for both reads: refresh
     * armed / mode first (READ_MODE, which the controller folds into the session state; never logged
     * or recorded, so it stays the only source of armed / mode) and then read the state fields
     * (READ_STATE), returned for the caller to fold. [recordState] saves the READ_STATE to the read
     * history (once per connection). Returns the decoded READ_STATE, or null when reads aren't
     * allowed or the unit didn't answer it — READ_MODE is still sent whenever the gate is open.
     */
    suspend fun refreshLiveStatus(
        session: Session,
        unitModel: KarrUnitModel?,
        unitMode: KarrDeviceMode?,
        recordState: Boolean,
    ): QtDecodedResponse? {
        val action = allowedLiveReadAction(session, unitModel, unitMode) ?: return null
        // Armed / mode first: the controller folds the READ_MODE reply into the session state.
        exchange.refreshUnitMode(LIVE_STATUS_POLL_READ_TIMEOUT_MILLIS)
        val result = exchange.sendAndAwait(
            packet = action.packet(),
            expectedCommand = action.command,
            acceptGenericAck = false,
            timeoutMillis = LIVE_STATUS_POLL_READ_TIMEOUT_MILLIS,
        )
        val response = (result as? BleCommandExchangeResult.Acknowledged)?.response ?: return null
        val decoded = QtResponseDecoder.decode(response, unitModel)
        if (recordState) recordReadIfApplicable(action.command, action.mutating, decoded, unitModel)
        return decoded
    }

    /** The live-status poll's READ_STATE action, or null when reads aren't allowed right now. */
    private fun allowedLiveReadAction(
        session: Session,
        unitModel: KarrUnitModel?,
        unitMode: KarrDeviceMode?,
    ): RecoveredDeviceAction? {
        val operation = CarOperationPolicy.carVisibleOperations(session)
            .firstOrNull { it.command == QtCommand.READ_STATE } ?: return null
        val blockingReason = CarOperationPolicy.blockingReason(
            operation = operation,
            session = session,
            deviceAuthenticated = true,
            unitModel = unitModel,
            unitMode = unitMode,
        )
        if (blockingReason != null) return null
        return CarOperationPolicy.customerBinding(operation)?.action
    }

    /** The controller folds any READ_MODE reply into the session state, so the result is unused. */
    private suspend fun refreshSecurityState() {
        exchange.refreshUnitMode(SECURITY_REFRESH_TIMEOUT_MILLIS)
    }

    private suspend fun runPreflight(action: RecoveredDeviceAction): RecoveredPreflightDecision {
        val preflight = action.preflight ?: return RecoveredPreflightDecision.Allowed()
        val responses = mutableListOf<QtPacket>()
        preflight.requestCommands.forEach { requestCommand ->
            when (
                val result = exchange.sendAndAwait(
                    packet = QtProtocolCodec.generateOriginal(requestCommand, byteArrayOf(0)),
                    expectedCommand = requestCommand,
                    acceptGenericAck = false,
                )
            ) {
                is BleCommandExchangeResult.Acknowledged -> responses += result.response
                is BleCommandExchangeResult.Rejected ->
                    return RecoveredPreflightDecision.Denied(
                        ackErrorMessage(result.response, requestCommand, "Preflight rejected"),
                    )
                BleCommandExchangeResult.TimedOut ->
                    return RecoveredPreflightDecision.Denied(
                        "Command blocked because $requestCommand compatibility data " +
                            "could not be confirmed.",
                    )
                is BleCommandExchangeResult.TransportFailure ->
                    return RecoveredPreflightDecision.Denied(
                        "Command blocked because its preflight failed: ${result.message}",
                    )
            }
        }
        return preflight.evaluate(responses = responses, attemptedCommand = action.command)
    }

    private suspend fun executeModeChange(
        action: RecoveredDeviceAction,
        targetMode: KarrDeviceMode,
        operationId: String?,
    ): CarOperationOutcome {
        return when (
            val result = modeChangeExchange.changeAndConfirm(
                changePacket = action.packet(),
                targetMode = targetMode,
            )
        ) {
            is BleModeChangeResult.Confirmed -> {
                updateOperation(operationId, LocalOperationState.SUCCEEDED)
                CarOperationOutcome.ModeConfirmed(targetMode)
            }
            is BleModeChangeResult.ObservedDifferent -> {
                val error = "CHANGE_MODE was acknowledged, but the unit reports " +
                    "${result.observedMode.displayName} mode rather than " +
                    "${targetMode.displayName}."
                updateOperation(operationId, LocalOperationState.FAILED_PERMANENT, error)
                CarOperationOutcome.Failed(error)
            }
            is BleModeChangeResult.Rejected -> {
                val attemptedCommand = when (result.stage) {
                    ModeChangeStage.CHANGE_MODE -> QtCommand.CHANGE_MODE
                    ModeChangeStage.READ_MODE -> QtCommand.READ_MODE
                }
                val error = ackErrorMessage(
                    result.response,
                    attemptedCommand,
                    "The unit rejected ${result.stage.name}",
                )
                updateOperation(operationId, LocalOperationState.FAILED_PERMANENT, error)
                CarOperationOutcome.Failed(error)
            }
            is BleModeChangeResult.TimedOut -> {
                val error = "${result.stage.name} did not receive a unit response within 5 seconds."
                updateOperation(operationId, LocalOperationState.FAILED_PERMANENT, error)
                CarOperationOutcome.Failed(error)
            }
            is BleModeChangeResult.TransportFailure -> {
                updateOperation(operationId, LocalOperationState.FAILED_PERMANENT, result.message)
                CarOperationOutcome.Failed(result.message)
            }
            is BleModeChangeResult.MalformedRead -> {
                val error = "CHANGE_MODE was acknowledged, but READ_MODE returned no mode byte."
                updateOperation(operationId, LocalOperationState.FAILED_PERMANENT, error)
                CarOperationOutcome.Failed(error)
            }
        }
    }

    private suspend fun executeStandardCommand(
        action: RecoveredDeviceAction,
        unitModel: KarrUnitModel?,
        operationId: String?,
    ): CarOperationOutcome {
        return when (
            val result = exchange.sendAndAwait(
                packet = action.packet(),
                expectedCommand = action.command,
            )
        ) {
            is BleCommandExchangeResult.Acknowledged -> {
                val decoded = QtResponseDecoder.decode(result.response, unitModel)
                recordReadIfApplicable(action.command, action.mutating, decoded, unitModel)
                updateOperation(operationId, LocalOperationState.SUCCEEDED)
                if (action.mutating) {
                    CarOperationOutcome.CommandAcknowledged(
                        "${action.label} was acknowledged by the unit. Physical output is " +
                            "not confirmed.",
                    )
                } else {
                    CarOperationOutcome.ReadCompleted(decoded)
                }
            }
            is BleCommandExchangeResult.Rejected -> {
                val error = ackErrorMessage(result.response, action.command)
                updateOperation(operationId, LocalOperationState.FAILED_PERMANENT, error)
                CarOperationOutcome.Failed(error)
            }
            BleCommandExchangeResult.TimedOut -> {
                val error = "GATT accepted ${action.command.name}, but no matching unit " +
                    "response was observed within 5 seconds."
                updateOperation(
                    operationId,
                    if (action.singleShot) {
                        LocalOperationState.FAILED_PERMANENT
                    } else {
                        LocalOperationState.FAILED_RETRYABLE
                    },
                    error,
                )
                CarOperationOutcome.Failed(error)
            }
            is BleCommandExchangeResult.TransportFailure -> {
                updateOperation(
                    operationId,
                    if (action.singleShot) {
                        LocalOperationState.FAILED_PERMANENT
                    } else {
                        LocalOperationState.FAILED_RETRYABLE
                    },
                    result.message,
                )
                CarOperationOutcome.Failed(result.message)
            }
        }
    }

    private suspend fun recordReadIfApplicable(
        command: QtCommand,
        mutating: Boolean,
        decoded: QtDecodedResponse?,
        fallbackUnitModel: KarrUnitModel?,
    ) {
        if (mutating || decoded == null) return
        val ready = controller.state.value as? BleSessionState.Ready ?: return
        withContext(Dispatchers.IO) {
            deviceReadStore.record(
                deviceAddress = ready.address,
                command = command.name,
                heading = decoded.heading,
                lines = decoded.lines,
                unitModel = (decoded.unitModel ?: fallbackUnitModel)?.displayName,
            )
            decoded.vehicleVin?.let(deviceReadStore::autoDecodeVin)
        }
    }

    private suspend fun updateOperation(
        operationId: String?,
        state: LocalOperationState,
        lastError: String? = null,
    ) {
        operationId ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                operationStore.updateState(
                    id = operationId,
                    state = state,
                    attempts = 1,
                    lastError = lastError,
                )
            }
        }
    }

    private fun ackErrorMessage(
        response: QtPacket,
        attemptedCommand: QtCommand,
        prefix: String = "The unit rejected $attemptedCommand",
    ): String {
        val rawCode = response.payload.singleOrNull()?.toInt()?.and(0xff)
        val error = QtErrorCode.fromAckError(response)
        return when {
            error != null ->
                "$prefix: ${error.displayName} " +
                    "(code ${error.code.toString(16).padStart(2, '0').uppercase()}). " +
                    error.explanation
            rawCode != null ->
                "$prefix with ACK_ERROR code ${rawCode.toString(16).padStart(2, '0').uppercase()}."
            else ->
                "$prefix with an empty or malformed ACK_ERROR payload."
        }
    }
}

/**
 * Returns [command]'s result as soon as it has one; [followUp], if any, then runs on this scope
 * without holding that result up.
 */
internal suspend fun <T> CoroutineScope.returningBeforeFollowUp(
    followUp: (suspend () -> Unit)?,
    command: suspend () -> T,
): T {
    val result = command()
    if (followUp != null) launch { followUp() }
    return result
}

/** Runs [command] holding this flag, or returns [busy] without running it if the flag is taken. */
internal suspend fun <T> MutableStateFlow<Boolean>.exclusively(
    busy: T,
    command: suspend () -> T,
): T {
    if (!compareAndSet(expect = false, update = true)) return busy
    return try {
        command()
    } finally {
        value = false
    }
}

/** Whether [action] arms or disarms the unit (the lock and unlock commands). */
internal fun changesSecurityState(action: RecoveredDeviceAction): Boolean =
    action.expectedSecurityState != null

internal const val COMMAND_IN_PROGRESS = "A command is already in progress."

private const val SECURITY_REFRESH_TIMEOUT_MILLIS = 3_000L
