package com.karr.key.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template

/**
 * Shows the result of a tapped read on its own screen so the decoded detail — unit state, battery
 * voltage, VIN, firmware, violation history — is actually visible on the car head unit, rather than
 * a transient toast that only confirmed "read successful" while the values went to phone history.
 * A blocked or failed read lands here too, showing its reason. Content is pre-computed by the pure
 * [readResult]; this screen only renders it in a back-dismissable [MessageTemplate].
 */
internal class CarReadResultScreen(
    carContext: CarContext,
    private val result: CarReadResult,
) : Screen(carContext) {

    override fun onGetTemplate(): Template =
        MessageTemplate.Builder(result.body.ifBlank { "No response data was decoded." })
            .setHeader(
                Header.Builder()
                    .setStartHeaderAction(Action.BACK)
                    .setTitle(result.title)
                    .build(),
            )
            .build()
}
