package com.karr.key.auto

import android.os.Looper
import androidx.car.app.AppManager
import androidx.car.app.OnDoneCallback
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.testing.ScreenController
import androidx.car.app.testing.TestAppManager
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.lifecycle.Lifecycle
import com.karr.key.ble.BleController
import com.karr.key.ble.BlePermissions
import com.karr.key.ble.BleScanObservation
import com.karr.key.ble.BleSessionState
import com.karr.key.ble.DiscoveredDevice
import com.karr.key.ble.KarrCandidateTier
import com.karr.key.ble.KarrDeviceClassification
import com.karr.key.data.KarrCarServices
import com.karr.key.data.LocalDeviceReadStore
import com.karr.key.data.LocalMapHistoryStore
import com.karr.key.data.LocalOperationStore
import com.karr.key.data.StringCipher
import com.karr.key.protocol.DeviceKeyProvisioning
import com.karr.key.protocol.DeviceKeyPurpose
import java.time.Instant
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A refused scan, connect or retry says why on the head unit instead of doing nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarBleFailureToastTest {

    private val application = RuntimeEnvironment.getApplication().also {
        shadowOf(it).grantPermissions(*BlePermissions.scanAndConnect())
    }
    private val carContext = TestCarContext.createCarContext(application)
    private val controller = RefusingBleController()
    private val services = object : KarrCarServices {
        override val bleController: BleController = controller
        override val deviceKeys = NoDeviceKeys
        override val operationStore = LocalOperationStore(application, PlainCipher)
        override val favoriteAddress: String? = null
        override val favoriteAutoConnectEnabled = false
    }

    @Test
    fun aRefusedConnectFromTheScanListIsShown() {
        controller.state.value = BleSessionState.Scanning
        controller.devices.value = listOf(device)

        tapRow("Test unit")

        assertEquals(listOf(REFUSAL), toasts())
    }

    @Test
    fun aRefusedScanIsShown() {
        tapRow(ScanStateAction.SCAN.title)

        assertEquals(listOf(REFUSAL), toasts())
    }

    @Test
    fun aRefusedRetryIsShown() {
        controller.state.value =
            BleSessionState.ReconnectFailed("serial", attempts = 3, message = "gone")

        tapRow(ScanStateAction.RETRY.title)

        assertEquals(listOf(REFUSAL), toasts())
    }

    @Test
    fun aRefusedConnectFromTheUnitDetailIsShownAndTheScreenStays() {
        controller.devices.value = listOf(device)

        val screenManager = tapDetailConnect()

        assertEquals(listOf(REFUSAL), toasts())
        assertEquals(CarUnitDetailScreen::class.java, screenManager.top.javaClass)
    }

    @Test
    fun anAcceptedConnectFromTheUnitDetailReturnsToTheConnectionScreen() {
        controller.devices.value = listOf(device)
        controller.outcome = Result.success(Unit)

        val screenManager = tapDetailConnect()

        assertEquals(emptyList<String>(), toasts())
        assertEquals(ConnectionScreen::class.java, screenManager.top.javaClass)
    }

    private fun connectionScreen() = ConnectionScreen(
        carContext,
        services,
        CarCommandExecutor(
            controller,
            services.operationStore,
            LocalDeviceReadStore(application, PlainCipher),
            MainScope(),
        ),
        LocalMapHistoryStore(application, PlainCipher),
    )

    private fun tapRow(title: String) {
        val template = connectionScreen().onGetTemplate() as ListTemplate
        val row = template.singleList!!.items.filterIsInstance<Row>()
            .single { it.title.toString() == title }
        row.onClickDelegate!!.sendClick(object : OnDoneCallback {})
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun tapDetailConnect(): TestScreenManager {
        val screenManager = carContext.getCarService(TestScreenManager::class.java)
        screenManager.push(connectionScreen())
        val detail = CarUnitDetailScreen(
            carContext,
            services,
            MappedUnit(
                address = device.address,
                name = device.name,
                latitude = 0.0,
                longitude = 0.0,
                rssi = device.rssi,
                observedUtc = Instant.now(),
                rangeMeters = null,
            ),
        )
        screenManager.push(detail)
        // popToRoot destroys this screen, which needs it created first, as a host would have.
        ScreenController(detail).moveToState(Lifecycle.State.CREATED)
        val template = detail.onGetTemplate() as MessageTemplate
        template.actions.single().onClickDelegate!!.sendClick(object : OnDoneCallback {})
        shadowOf(Looper.getMainLooper()).idle()
        return screenManager
    }

    private fun toasts(): List<String> =
        (carContext.getCarService(AppManager::class.java) as TestAppManager)
            .toastsShown.map { it.toString() }

    private val device = DiscoveredDevice(
        address = "11:22:33:44:55:66",
        name = "Test unit",
        rssi = -50,
        connectable = true,
        classification = KarrDeviceClassification(
            tier = KarrCandidateTier.CONFIRMED_FORMAT,
            evidence = "test",
        ),
    )

    /** Refuses scan, connect and retry without changing state, like the real pre-checks. */
    private class RefusingBleController : BleController {
        var outcome: Result<Unit> = Result.failure(IllegalStateException(REFUSAL))
        override val state = MutableStateFlow<BleSessionState>(BleSessionState.Idle)
        override val devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
        override val scanObservations = MutableSharedFlow<BleScanObservation>()
        override val notifications = MutableSharedFlow<ByteArray>()
        override val commandMutex = Mutex()
        override fun startScan() = outcome
        override fun stopScan() = Unit
        override fun connect(address: String) = outcome
        override fun disconnect() = Unit
        override fun setReconnectAllowed(allowed: Boolean) = Unit
        override fun retryReconnect() = outcome
        override suspend fun send(packet: ByteArray) = Result.success(Unit)
        override fun shutdown() = Unit
    }

    private object NoDeviceKeys : DeviceKeyProvisioning {
        override suspend fun keyForUnit(serial: String, purpose: DeviceKeyPurpose): Result<ByteArray> =
            Result.failure(IllegalStateException("no keys in this test"))
        override fun isProvisioned(purpose: DeviceKeyPurpose) = false
        override fun provision(purpose: DeviceKeyPurpose, key: ByteArray) = Result.success(Unit)
        override fun remove(purpose: DeviceKeyPurpose) = Unit
    }

    private object PlainCipher : StringCipher {
        override fun encrypt(plainText: String) = plainText
        override fun decrypt(cipherText: String) = cipherText
    }

    private companion object {
        const val REFUSAL = "Bluetooth is turned off."
    }
}
