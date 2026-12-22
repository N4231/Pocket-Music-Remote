package com.n4231.bluetoothlemusicremotecontroller

import android.app.Application
import android.content.Context
import com.n4231.bluetoothlemusicremotecontroller.ble.BleClientManager
import com.n4231.bluetoothlemusicremotecontroller.ble.BlePermissionHelper
import com.n4231.bluetoothlemusicremotecontroller.ble.BleServerManager
import com.n4231.bluetoothlemusicremotecontroller.data.AppRole
import com.n4231.bluetoothlemusicremotecontroller.data.SettingsRepository
import com.n4231.bluetoothlemusicremotecontroller.media.AudioOutputMonitor
import com.n4231.bluetoothlemusicremotecontroller.media.ReceiverService
import com.n4231.bluetoothlemusicremotecontroller.wear.PhoneWearSyncManager
import com.n4231.bluetoothlemusicremotecontroller.widget.PocketTuneWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settingsRepository = SettingsRepository(appContext)
    val bleClientManager = BleClientManager(appContext)
    val bleServerManager = BleServerManager(appContext)
    val audioOutputMonitor = AudioOutputMonitor(appContext)
    val phoneWearSyncManager = PhoneWearSyncManager(appContext)

    private val _currentRoleState = MutableStateFlow(AppRole.CONTROLLER)
    val currentRoleState: StateFlow<AppRole> = _currentRoleState.asStateFlow()

    init {
        bleClientManager.onDeviceConnected = { address, name ->
            appScope.launch {
                settingsRepository.setLastConnectedDevice(address, name)
            }
        }

        // Keep currentRoleState, Wear OS watch & Home Screen Widgets continuously synchronized
        appScope.launch {
            settingsRepository.settingsFlow.collect { snapshot ->
                _currentRoleState.value = snapshot.role
                try {
                    PocketTuneWidgetProvider.updateAllWidgets(appContext)
                } catch (_: Exception) {
                }
                phoneWearSyncManager.syncState(snapshot.role, bleClientManager.state.value)
            }
        }
        appScope.launch {
            bleClientManager.state.collect { clientState ->
                try {
                    PocketTuneWidgetProvider.updateAllWidgets(appContext)
                } catch (_: Exception) {
                }
                phoneWearSyncManager.syncState(_currentRoleState.value, clientState)
            }
        }
        appScope.launch {
            bleServerManager.state.collect {
                try {
                    PocketTuneWidgetProvider.updateAllWidgets(appContext)
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Switches phone to Controller role from background triggers (e.g. Wear OS watch button).
     */
    fun switchToControllerFromExternal() {
        appScope.launch {
            ReceiverService.stop(appContext)
            bleServerManager.stopServer()
            audioOutputMonitor.stop()
            _currentRoleState.value = AppRole.CONTROLLER
            settingsRepository.setRole(AppRole.CONTROLLER)

            val snapshot = settingsRepository.getSnapshot()
            bleClientManager.refreshBondedDevices()
            bleClientManager.setAutoReconnect(snapshot.autoConnect)
            if (snapshot.lastConnectedMac.isNotBlank() &&
                BlePermissionHelper.isBluetoothEnabled(appContext) &&
                BlePermissionHelper.hasConnectPermission(appContext)
            ) {
                bleClientManager.connectToDevice(
                    address = snapshot.lastConnectedMac,
                    displayNameHint = snapshot.lastConnectedName,
                    requestBondIfUnbonded = false
                )
            }
            PocketTuneWidgetProvider.updateAllWidgets(appContext)
            phoneWearSyncManager.syncState(AppRole.CONTROLLER, bleClientManager.state.value, force = true)
        }
    }
}

class PocketTuneApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
