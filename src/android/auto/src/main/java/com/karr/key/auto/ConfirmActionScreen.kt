package com.karr.key.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import com.karr.key.core.Session
import com.karr.key.protocol.RecoveredDeviceOperation
import kotlinx.coroutines.launch

/**
 * Every mutating operation routes through this screen before it sends — there is no one-tap path
 * to a command that can affect the vehicle from the car surface.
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
        )
        val message = when {
            sending -> "Sending ${operation.label}..."
            blockingReason != null -> blockingReason
            else -> "${operation.description}\n\nSend this command to the connected unit?"
        }
        val builder = MessageTemplate.Builder(message).setHeader(header)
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
        if (sending) return
        sending = true
        invalidate()
        lifecycleScope.launch {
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
                // Clear the in-flight flag no matter what (mirrors OperationsScreen.readsInFlight),
                // so a throw -- or a Back mid-send -- can't strand the screen on "Sending..." with
                // no actions and leave followConnection unable to return to root.
                sending = false
            }
            outcome = result
            invalidate()
        }
    }
}
