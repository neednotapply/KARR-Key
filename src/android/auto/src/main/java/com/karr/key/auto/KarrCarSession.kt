package com.karr.key.auto

import android.content.Intent
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.karr.key.ble.BleController
import com.karr.key.ble.remoteLearntEvents
import com.karr.key.data.KarrCarServices
import com.karr.key.data.LocalDeviceReadStore
import com.karr.key.data.LocalMapHistoryStore
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

class KarrCarSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        val services = carContext.applicationContext as KarrCarServices
        val executor = CarCommandExecutor(
            controller = services.bleController,
            operationStore = services.operationStore,
            deviceReadStore = LocalDeviceReadStore(carContext),
            sessionScope = lifecycleScope,
        )
        // Cancelled with the session; the read store closes once the work on its scope (sends and their
        // refreshes) has wound down. Reads run on screen scopes and aren't awaited.
        lifecycleScope.coroutineContext.job.invokeOnCompletion { executor.close() }
        val mapHistoryStore = LocalMapHistoryStore(carContext)
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    mapHistoryStore.close()
                }
            },
        )
        toastRemoteLearntWhileStarted(services.bleController)
        return ConnectionScreen(carContext, services, executor, mapHistoryStore)
    }

    /**
     * Surfaces the unit's unsolicited "a remote was learned" push (REMOTE_LEARNT) as a CarToast,
     * bringing the car to parity with the phone and desktop, which already log the unit's event
     * stream. Receive-only: it observes the broadcast [BleController.notifications] SharedFlow
     * alongside the command exchange, which never consumes these frames, so it cannot affect a send
     * or the auth handshake. REMOTE_LEARNT only — not the full VEHICLE_EVENT feed — so it is a rare,
     * deliberate-pairing notice rather than a driving distraction, and the fixed message avoids
     * showing the push's undecoded raw payload. Gated to STARTED so it never toasts over another car
     * app; the notifications flow has replay 0, so a STARTED restart never re-shows a past learn.
     */
    private fun toastRemoteLearntWhileStarted(controller: BleController) {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                remoteLearntEvents(controller.notifications).collect {
                    CarToast.makeText(
                        carContext,
                        "A remote was learned",
                        CarToast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }
}
