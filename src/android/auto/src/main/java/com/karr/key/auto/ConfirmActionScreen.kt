package com.karr.key.auto

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.car.app.versioning.CarAppApiLevels
import androidx.lifecycle.Lifecycle
import com.karr.key.core.Session
import com.karr.key.protocol.RecoveredDeviceOperation
import kotlinx.coroutines.launch

/**
 * Every mutating operation routes through this screen before it sends — there is no one-tap path
 * to a command that can affect the vehicle from the car surface.
 *
 * A confirmed command runs on the car session's scope, so leaving this screen mid-send doesn't
 * cancel it; the outcome is then reported in a toast.
 */
internal class ConfirmActionScreen(
    carContext: CarContext,
    private val executor: CarCommandExecutor,
    private val operation: RecoveredDeviceOperation,
    private val session: Session,
    private val gate: CarConnectionGate,
) : Screen(carContext) {
    private var sending = false
    private var outcome: CarOperationOutcome? = null

    init {
        // A shown outcome stays until dismissed; the screen underneath then leaves.
        followConnection(gate) { sending || outcome != null }
    }

    override fun onGetTemplate(): Template {
        val header = Header.Builder()
            .setStartHeaderAction(Action.BACK)
            .setTitle(operation.label)
            .build()

        val currentOutcome = outcome
        if (currentOutcome != null) {
            return MessageTemplate.Builder(currentOutcome.summary())
                .setHeader(header)
                .addAction(
                    Action.Builder()
                        .setTitle("OK")
                        .setOnClickListener { screenManager.pop() }
                        .build(),
                )
                .build()
        }

        val connection = gate.current()
        val blockingReason = CarOperationPolicy.blockingReason(
            operation = operation,
            session = session,
            deviceAuthenticated = connection.deviceAuthenticated,
            unitModel = connection.unitModel,
            unitMode = connection.unitMode,
            liveStatus = executor.liveStatus(),
        )
        val message = when {
            sending -> "Sending ${operation.label}..."
            blockingReason != null -> blockingReason
            else -> "${operation.description}\n\nSend this command to the connected unit?"
        }
        val builder = MessageTemplate.Builder(message).setHeader(header)
        // The host treats whatever follows a loading template as a refresh of it, so showing the
        // outcome doesn't spend another step of the template quota.
        if (sending && carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) {
            builder.setLoading(true)
        }
        if (!sending) {
            if (blockingReason == null) {
                builder.addAction(
                    Action.Builder()
                        .setTitle("Confirm")
                        .setOnClickListener { send() }
                        .build(),
                )
            }
            builder.addAction(
                Action.Builder()
                    .setTitle("Cancel")
                    .setOnClickListener { screenManager.pop() }
                    .build(),
            )
        }
        return builder.build()
    }

    private fun send() {
        if (sending || outcome != null) return
        // Started from an earlier screen that was backed out of. A toast, not a new message, so no
        // template step is spent and Confirm still works once that command finishes.
        if (executor.mutatingInFlight.value) {
            CarToast.makeText(carContext, COMMAND_IN_PROGRESS, CarToast.LENGTH_SHORT).show()
            return
        }
        sending = true
        invalidate()
        executor.sessionScope.launch {
            val connection = gate.current()
            val result = try {
                executor.execute(
                    operation = operation,
                    session = session,
                    deviceAuthenticated = connection.deviceAuthenticated,
                    unitModel = connection.unitModel,
                    unitMode = connection.unitMode,
                )
            } finally {
                // Clear the in-flight flag no matter what, so a throw can't strand the screen on
                // "Sending..." and leave followConnection unable to return to root.
                sending = false
            }
            outcome = result
            if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
                CarToast.makeText(
                    carContext,
                    "${operation.label}: ${result.summary()}",
                    CarToast.LENGTH_LONG,
                ).show()
            } else {
                invalidate()
            }
        }
    }
}
