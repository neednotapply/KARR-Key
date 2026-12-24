package com.karr.key.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import com.karr.key.core.Session
import com.karr.key.protocol.RecoveredDeviceOperation
import kotlinx.coroutines.launch

/**
 * The whole car-visible catalog — every Customer read and command, everyday actions first.
 * Each row is just the operation label: no per-row description (it was distracting on the head
 * unit) and no category drill-down.
 * Tapping a read runs it and reports success/failure in a toast — the decoded detail is logged to
 * the phone's read history rather than opening a sub-screen in the car. Tapping a command routes
 * through [ConfirmActionScreen] first; there is still no one-tap path to anything that actuates the
 * vehicle.
 *
 * The host rejects a list longer than [ConstraintManager.CONTENT_LIMIT_TYPE_LIST], so when the
 * catalog is longer than that cap the trailing rows each open a group of the remainder (see
 * [operationsMenu]) — every operation stays reachable within the host's template-depth limit.
 */
internal class OperationsScreen(
    carContext: CarContext,
    private val executor: CarCommandExecutor,
    private val session: Session,
    private val gate: CarConnectionGate,
    /** The group this screen shows, or null for the whole catalog. */
    private val group: List<RecoveredDeviceOperation>? = null,
) : Screen(carContext) {
    /** Reads still awaiting the unit; see [followConnection]. */
    private var readsInFlight = 0

    init {
        followConnection(gate) { readsInFlight > 0 }
    }

    override fun onGetTemplate(): Template {
        val header = Header.Builder()
            .setStartHeaderAction(Action.BACK)
            .setTitle("Operations")
            .build()
        val operations = group ?: CarOperationPolicy.carVisibleOperations(session).frequentFirst()
        val itemList = ItemList.Builder()

        if (operations.isEmpty()) {
            itemList.addItem(
                Row.Builder()
                    .setTitle("No operations available")
                    .addText(
                        "Provision a customer research key on your phone to see Customer " +
                            "operations here.",
                    )
                    .build(),
            )
            return listTemplate(header, itemList)
        }

        val limit = carContext.contentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val menu = operationsMenu(total = operations.size, limit = limit)

        operations.take(menu.directCount).forEach { operation ->
            itemList.addItem(operationRow(operation))
        }
        menu.groups.forEach { range ->
            itemList.addItem(groupRow(operations.slice(range)))
        }
        return listTemplate(header, itemList)
    }

    private fun listTemplate(header: Header, itemList: ItemList.Builder): Template =
        ListTemplate.Builder()
            .setHeader(header)
            .setSingleList(itemList.build())
            .build()

    private fun groupRow(operations: List<RecoveredDeviceOperation>): Row =
        Row.Builder()
            .setTitle("More: ${operations.first().label}")
            .addText(operations.drop(1).joinToString { it.label }.ifEmpty { "1 operation" })
            .setBrowsable(true)
            .setOnClickListener {
                screenManager.push(
                    OperationsScreen(
                        carContext = carContext,
                        executor = executor,
                        session = session,
                        gate = gate,
                        group = operations,
                    ),
                )
            }
            .build()

    private fun operationRow(operation: RecoveredDeviceOperation): Row {
        val connection = gate.current()
        val blockingReason = CarOperationPolicy.blockingReason(
            operation = operation,
            session = session,
            deviceAuthenticated = connection.deviceAuthenticated,
            unitModel = connection.unitModel,
            unitMode = connection.unitMode,
        )
        val builder = Row.Builder().setTitle(operation.label)
        if (blockingReason != null) {
            // The one case a row keeps secondary text: why it's greyed out. Not a description.
            builder.addText(blockingReason)
        } else {
            builder.setOnClickListener { onOperationTapped(operation) }
        }
        return builder.build()
    }

    private fun onOperationTapped(operation: RecoveredDeviceOperation) {
        if (CarOperationPolicy.requiresConfirmation(operation)) {
            screenManager.push(
                ConfirmActionScreen(
                    carContext = carContext,
                    executor = executor,
                    operation = operation,
                    session = session,
                    gate = gate,
                ),
            )
            return
        }
        lifecycleScope.launch {
            val connection = gate.current()
            readsInFlight++
            val outcome = try {
                executor.execute(
                    operation = operation,
                    session = session,
                    deviceAuthenticated = connection.deviceAuthenticated,
                    unitModel = connection.unitModel,
                    unitMode = connection.unitMode,
                )
            } finally {
                readsInFlight--
            }
            // Show the decoded detail on its own screen (also saved to phone read history), rather
            // than a transient toast that hid everything the read returned.
            screenManager.push(
                CarReadResultScreen(carContext, outcome.readResult(operation.label)),
            )
        }
    }
}
