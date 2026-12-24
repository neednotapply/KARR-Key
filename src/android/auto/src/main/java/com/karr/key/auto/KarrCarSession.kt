package com.karr.key.auto

import android.content.Intent
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.karr.key.data.KarrCarServices
import com.karr.key.data.LocalDeviceReadStore
import com.karr.key.data.LocalMapHistoryStore
import com.karr.key.data.LocalOperationStore
import kotlinx.coroutines.job

class KarrCarSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen {
        val services = carContext.applicationContext as KarrCarServices
        val executor = CarCommandExecutor(
            controller = services.bleController,
            operationStore = LocalOperationStore(carContext),
            deviceReadStore = LocalDeviceReadStore(carContext),
            sessionScope = lifecycleScope,
        )
        // Cancelled with the session; the stores close once the work on its scope (sends and their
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
        return ConnectionScreen(carContext, services, executor, mapHistoryStore)
    }
}
