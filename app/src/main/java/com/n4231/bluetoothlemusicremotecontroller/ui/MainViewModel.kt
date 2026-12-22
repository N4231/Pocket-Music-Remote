package com.n4231.bluetoothlemusicremotecontroller.ui

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.n4231.bluetoothlemusicremotecontroller.AppContainer
import com.n4231.bluetoothlemusicremotecontroller.PocketTuneApp
import com.n4231.bluetoothlemusicremotecontroller.ble.BlePermissionHelper
import com.n4231.bluetoothlemusicremotecontroller.ble.ConnectionStatus
import com.n4231.bluetoothlemusicremotecontroller.ble.ControllerBleState
import com.n4231.bluetoothlemusicremotecontroller.ble.PeripheralSupportStatus
import com.n4231.bluetoothlemusicremotecontroller.ble.ReceiverBleState
import com.n4231.bluetoothlemusicremotecontroller.data.AppRole
import com.n4231.bluetoothlemusicremotecontroller.data.SettingsSnapshot
import com.n4231.bluetoothlemusicremotecontroller.data.model.AudioOutputInfo
import com.n4231.bluetoothlemusicremotecontroller.data.model.BleCommand
import com.n4231.bluetoothlemusicremotecontroller.data.model.HistoryTrackItemDto
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackStateDto
import com.n4231.bluetoothlemusicremotecontroller.media.ControllerNotificationService
import com.n4231.bluetoothlemusicremotecontroller.media.LocalMediaSnapshot
import com.n4231.bluetoothlemusicremotecontroller.media.MediaMonitorListener
import com.n4231.bluetoothlemusicremotecontroller.media.ReceiverService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class FirstLaunchStage {
    HIDDEN,
    PERMISSION_INTRO,
    CAPABILITY_RESULT
}

data class RegisteredDeviceUiItem(
    val address: String,
    val name: String,
    val isBondedInOs: Boolean,
    val isPairingRemoved: Boolean,
    val isConnected: Boolean,
    val isLastConnected: Boolean
)

data class SystemHealthState(
    val isBluetoothEnabled: Boolean = false,
    val hasRuntimePermissions: Boolean = false,
    val hasScanPermission: Boolean = false,
    val hasConnectPermission: Boolean = false,
    val hasAdvertisePermission: Boolean = false,
    val isNotificationListenerEnabled: Boolean = false,
    val isIgnoringBatteryOptimizations: Boolean = false,
    val peripheralSupport: PeripheralSupportStatus = PeripheralSupportStatus.SUPPORTED
)

data class MainUiState(
    val isInitialized: Boolean = false,
    val role: AppRole = AppRole.CONTROLLER,
    val isSwitchingRole: Boolean = false,
    val settings: SettingsSnapshot = SettingsSnapshot(),
    val systemHealth: SystemHealthState = SystemHealthState(),
    val controllerState: ControllerBleState = ControllerBleState(),
    val registeredDeviceItems: List<RegisteredDeviceUiItem> = emptyList(),
    val isLastConnectedPairingRemoved: Boolean = false,
    val interpolatedPositionMs: Long = 0L,
    val displayVolume: Int = 0,
    val isMuted: Boolean = false,
    val displayShuffleMode: String = PlaybackStateDto.SHUFFLE_OFF,
    val displayRepeatMode: String = PlaybackStateDto.REPEAT_OFF,
    val localSessionHistory: List<HistoryTrackItemDto> = emptyList(),
    val receiverBleState: ReceiverBleState = ReceiverBleState(),
    val isReceiverServiceRunning: Boolean = false,
    val localMedia: LocalMediaSnapshot = LocalMediaSnapshot(),
    val localAudioOutput: AudioOutputInfo = AudioOutputInfo(),
    val isGuideSheetVisible: Boolean = false,
    val isPairedDevicesDialogVisible: Boolean = false,
    val isQueueSheetVisible: Boolean = false,
    val firstLaunchStage: FirstLaunchStage = FirstLaunchStage.HIDDEN
)

class MainViewModel(
    private val appContext: Context,
    private val container: AppContainer
) : ViewModel() {

    private val roleSwitchMutex = Mutex()

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var interpolationJob: Job? = null
    private var seekDebounceJob: Job? = null

    @Volatile
    private var positionAnchorMs: Long = 0L
    @Volatile
    private var positionAnchorElapsedMs: Long = 0L
    @Volatile
    private var isUserDraggingSeek: Boolean = false
    @Volatile
    private var preMuteVolume: Int = 5

    private val controllerHistoryDeque = ArrayDeque<HistoryTrackItemDto>()

    init {
        refreshSystemHealth()
        observeFlows()
        initializeSavedRole()
    }

    private fun computeRegisteredDeviceItems(
        settings: SettingsSnapshot,
        ble: ControllerBleState
    ): Pair<List<RegisteredDeviceUiItem>, Boolean> {
        val isConnectedNow = ble.connectionStatus == ConnectionStatus.CONNECTED
        val items = settings.registeredDevices.map { reg ->
            val connectedThis = isConnectedNow &&
                ble.connectedDeviceAddress.equals(reg.address, ignoreCase = true)
            val bondedInOs = if (ble.canVerifyOsBondState) {
                ble.osBondedAddresses.contains(reg.address.uppercase(Locale.US))
            } else {
                true
            }
            val pairingRemoved = ble.canVerifyOsBondState && !connectedThis && !bondedInOs
            RegisteredDeviceUiItem(
                address = reg.address,
                name = reg.name.ifBlank { reg.address },
                isBondedInOs = bondedInOs,
                isPairingRemoved = pairingRemoved,
                isConnected = connectedThis,
                isLastConnected = settings.lastConnectedMac.equals(reg.address, ignoreCase = true)
            )
        }.sortedWith(
            compareByDescending<RegisteredDeviceUiItem> { it.isConnected }
                .thenByDescending { it.isLastConnected }
        )

        val lastRemoved = settings.lastConnectedMac.isNotBlank() &&
            items.firstOrNull { it.address.equals(settings.lastConnectedMac, ignoreCase = true) }
                ?.isPairingRemoved == true

        return items to lastRemoved
    }

    private fun observeFlows() {
        viewModelScope.launch {
            container.settingsRepository.settingsFlow.collect { snapshot ->
                container.bleClientManager.setAutoReconnect(snapshot.autoConnect)
                _uiState.update { current ->
                    val (items, lastRemoved) = computeRegisteredDeviceItems(
                        snapshot,
                        current.controllerState
                    )
                    current.copy(
                        settings = snapshot,
                        registeredDeviceItems = items,
                        isLastConnectedPairingRemoved = lastRemoved
                    )
                }
            }
        }

        viewModelScope.launch {
            var lastPositionStamp = -1L
            var lastPosVal = -1L
            var lastStateStr = ""
            var lastTrackId = ""

            container.bleClientManager.state.collect { clientState ->
                val pb = clientState.playbackState
                val playbackUpdated = pb.timestamp != lastPositionStamp ||
                    pb.positionMs != lastPosVal ||
                    pb.state != lastStateStr

                if (playbackUpdated) {
                    lastPositionStamp = pb.timestamp
                    lastPosVal = pb.positionMs
                    lastStateStr = pb.state
                    if (!isUserDraggingSeek) {
                        positionAnchorMs = pb.positionMs
                        positionAnchorElapsedMs = SystemClock.elapsedRealtime()
                    }
                }

                if (pb.volume > 0) {
                    preMuteVolume = pb.volume
                }

                val meta = clientState.metadata
                if (meta.trackId.isNotBlank() &&
                    meta.title.isNotBlank() &&
                    meta.trackId != lastTrackId
                ) {
                    lastTrackId = meta.trackId
                    val timeLabel = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
                    if (controllerHistoryDeque.firstOrNull()?.trackId != meta.trackId) {
                        controllerHistoryDeque.addFirst(
                            HistoryTrackItemDto(
                                trackId = meta.trackId,
                                title = meta.title,
                                artist = meta.artist,
                                album = meta.album,
                                playedAtLabel = timeLabel
                            )
                        )
                        while (controllerHistoryDeque.size > 15) {
                            controllerHistoryDeque.removeLast()
                        }
                    }
                }

                val historyList = controllerHistoryDeque.toList()

                _uiState.update { current ->
                    val (items, lastRemoved) = computeRegisteredDeviceItems(
                        current.settings,
                        clientState
                    )
                    val resolvedPosition = when {
                        isUserDraggingSeek -> current.interpolatedPositionMs
                        !pb.isPlaying -> pb.positionMs
                        playbackUpdated -> pb.positionMs
                        else -> current.interpolatedPositionMs
                    }
                    current.copy(
                        controllerState = clientState,
                        registeredDeviceItems = items,
                        isLastConnectedPairingRemoved = lastRemoved,
                        interpolatedPositionMs = resolvedPosition,
                        displayVolume = pb.volume,
                        isMuted = (pb.volume == 0 && pb.maxVolume > 0),
                        displayShuffleMode = pb.shuffleMode,
                        displayRepeatMode = pb.repeatMode,
                        localSessionHistory = historyList
                    )
                }

                updateInterpolationTimer(
                    shouldTick = _uiState.value.role == AppRole.CONTROLLER &&
                        clientState.connectionStatus == ConnectionStatus.CONNECTED &&
                        pb.state == PlaybackStateDto.STATE_PLAYING
                )

                if (_uiState.value.role == AppRole.CONTROLLER &&
                    (clientState.connectionStatus == ConnectionStatus.CONNECTED ||
                        clientState.connectionStatus == ConnectionStatus.RECONNECTING)
                ) {
                    ControllerNotificationService.start(appContext)
                } else {
                    ControllerNotificationService.stop(appContext)
                }
            }
        }

        viewModelScope.launch {
            container.bleServerManager.state.collect { serverState ->
                _uiState.update { it.copy(receiverBleState = serverState) }
            }
        }

        viewModelScope.launch {
            ReceiverService.isRunning.collect { running ->
                _uiState.update { it.copy(isReceiverServiceRunning = running) }
            }
        }

        viewModelScope.launch {
            MediaMonitorListener.mediaSnapshot.collect { mediaSnap ->
                _uiState.update { it.copy(localMedia = mediaSnap) }
            }
        }

        viewModelScope.launch {
            container.audioOutputMonitor.audioOutput.collect { audioInfo ->
                _uiState.update { it.copy(localAudioOutput = audioInfo) }
            }
        }
    }

    private fun initializeSavedRole() {
        viewModelScope.launch {
            val saved = container.settingsRepository.settingsFlow.first()
            roleSwitchMutex.withLock {
                val stage = if (!saved.onboardingCompleted) {
                    FirstLaunchStage.PERMISSION_INTRO
                } else {
                    FirstLaunchStage.HIDDEN
                }
                _uiState.update { current ->
                    val (items, lastRemoved) = computeRegisteredDeviceItems(
                        saved,
                        current.controllerState
                    )
                    current.copy(
                        isInitialized = true,
                        role = saved.role,
                        settings = saved,
                        registeredDeviceItems = items,
                        isLastConnectedPairingRemoved = lastRemoved,
                        firstLaunchStage = stage
                    )
                }
                activateRoleResources(saved.role, saved)
            }
        }
    }

    /**
     * Spec Section 3.3 Role Switching Sequence:
     * 1. Stop active communication resources (Scanner, Advertiser, GATT, Foreground Service)
     * 2. Flush coroutine jobs and operation queues
     * 3. After cleanup, initialize new role
     * 4. Persist selected role asynchronously to DataStore
     */
    fun switchRole(targetRole: AppRole) {
        if (_uiState.value.role == targetRole && !_uiState.value.isSwitchingRole) return

        viewModelScope.launch {
            roleSwitchMutex.withLock {
                if (_uiState.value.role == targetRole) return@withLock

                _uiState.update { it.copy(isSwitchingRole = true) }

                teardownAllRoleResources()

                refreshSystemHealth()
                val latestSettings = _uiState.value.settings.copy(role = targetRole)
                _uiState.update {
                    it.copy(
                        role = targetRole,
                        isSwitchingRole = false
                    )
                }
                activateRoleResources(targetRole, latestSettings)

                container.settingsRepository.setRole(targetRole)
            }
        }
    }

    private fun teardownAllRoleResources() {
        interpolationJob?.cancel()
        interpolationJob = null
        seekDebounceJob?.cancel()
        seekDebounceJob = null

        container.bleClientManager.disconnectAndReset()
        ControllerNotificationService.stop(appContext)
        ReceiverService.stop(appContext)
        container.bleServerManager.stopServer()
        container.audioOutputMonitor.stop()
    }

    private fun activateRoleResources(role: AppRole, settings: SettingsSnapshot) {
        val health = querySystemHealth()
        when (role) {
            AppRole.CONTROLLER -> {
                container.bleClientManager.refreshBondedDevices()
                container.bleClientManager.setAutoReconnect(settings.autoConnect)
                val bleState = container.bleClientManager.state.value
                val lastMac = settings.lastConnectedMac
                val isLastBonded = !bleState.canVerifyOsBondState ||
                    bleState.osBondedAddresses.contains(lastMac.uppercase(Locale.US))

                if (settings.autoConnect &&
                    lastMac.isNotBlank() &&
                    isLastBonded &&
                    health.isBluetoothEnabled &&
                    health.hasConnectPermission
                ) {
                    container.bleClientManager.connectToDevice(
                        address = lastMac,
                        displayNameHint = settings.lastConnectedName,
                        requestBondIfUnbonded = false
                    )
                }
            }
            AppRole.RECEIVER -> {
                container.audioOutputMonitor.start()
                MediaMonitorListener.refreshSessionSnapshot(appContext)
                if (settings.receiverServiceEnabled &&
                    health.peripheralSupport == PeripheralSupportStatus.SUPPORTED &&
                    health.hasConnectPermission &&
                    health.hasAdvertisePermission
                ) {
                    ReceiverService.start(appContext)
                }
            }
        }
    }

    fun refreshSystemHealth() {
        val health = querySystemHealth()
        _uiState.update { it.copy(systemHealth = health) }
        container.bleClientManager.refreshBondedDevices()

        val current = _uiState.value
        if (current.isInitialized && current.role == AppRole.RECEIVER) {
            MediaMonitorListener.refreshSessionSnapshot(appContext)
            container.audioOutputMonitor.refreshCurrentOutput()
            if (current.settings.receiverServiceEnabled &&
                !current.isReceiverServiceRunning &&
                health.peripheralSupport == PeripheralSupportStatus.SUPPORTED &&
                health.hasConnectPermission &&
                health.hasAdvertisePermission
            ) {
                ReceiverService.start(appContext)
            }
        }
    }

    private fun querySystemHealth(): SystemHealthState {
        return SystemHealthState(
            isBluetoothEnabled = BlePermissionHelper.isBluetoothEnabled(appContext),
            hasRuntimePermissions = BlePermissionHelper.hasAllRuntimePermissions(appContext),
            hasScanPermission = BlePermissionHelper.hasScanPermission(appContext),
            hasConnectPermission = BlePermissionHelper.hasConnectPermission(appContext),
            hasAdvertisePermission = BlePermissionHelper.hasAdvertisePermission(appContext),
            isNotificationListenerEnabled = BlePermissionHelper.isNotificationListenerEnabled(appContext),
            isIgnoringBatteryOptimizations = BlePermissionHelper.isIgnoringBatteryOptimizations(appContext),
            peripheralSupport = BlePermissionHelper.checkPeripheralSupport(appContext)
        )
    }

    private fun updateInterpolationTimer(shouldTick: Boolean) {
        if (!shouldTick) {
            interpolationJob?.cancel()
            interpolationJob = null
            return
        }
        if (interpolationJob?.isActive == true) return

        interpolationJob = viewModelScope.launch {
            while (isActive) {
                delay(500L)
                if (!isActive || isUserDraggingSeek) continue
                val current = _uiState.value
                val pb = current.controllerState.playbackState
                if (current.role != AppRole.CONTROLLER ||
                    current.controllerState.connectionStatus != ConnectionStatus.CONNECTED ||
                    pb.state != PlaybackStateDto.STATE_PLAYING
                ) {
                    break
                }
                val elapsed = (SystemClock.elapsedRealtime() - positionAnchorElapsedMs)
                    .coerceAtLeast(0L)
                val duration = current.controllerState.metadata.durationMs
                val rawPos = positionAnchorMs + elapsed
                val clamped = if (duration > 0L) rawPos.coerceAtMost(duration) else rawPos
                _uiState.update { it.copy(interpolatedPositionMs = clamped) }
            }
        }
    }

    // --- First-Launch Onboarding Flow ---

    fun advanceFirstLaunchToCapabilityResult() {
        refreshSystemHealth()
        _uiState.update { it.copy(firstLaunchStage = FirstLaunchStage.CAPABILITY_RESULT) }
    }

    fun completeFirstLaunchOnboarding(selectedRole: AppRole? = null) {
        _uiState.update { it.copy(firstLaunchStage = FirstLaunchStage.HIDDEN) }
        viewModelScope.launch {
            container.settingsRepository.setOnboardingCompleted(true)
            if (selectedRole != null && selectedRole != _uiState.value.role) {
                switchRole(selectedRole)
            } else {
                refreshSystemHealth()
            }
        }
    }

    fun dismissReconnectTip() {
        viewModelScope.launch {
            container.settingsRepository.setReconnectTipDismissed(true)
        }
    }

    // --- UI Sheets, Registered Device Switcher & Queue Actions ---

    fun setGuideSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(isGuideSheetVisible = visible) }
        if (!visible) {
            container.bleClientManager.stopScan()
        } else {
            refreshSystemHealth()
        }
    }

    fun openPairedDevicesDialog() {
        container.bleClientManager.refreshBondedDevices()
        _uiState.update { it.copy(isPairedDevicesDialogVisible = true) }
    }

    fun dismissPairedDevicesDialog() {
        _uiState.update { it.copy(isPairedDevicesDialogVisible = false) }
    }

    fun connectToRegisteredDevice(item: RegisteredDeviceUiItem) {
        _uiState.update { it.copy(isPairedDevicesDialogVisible = false) }
        container.bleClientManager.connectToDevice(
            address = item.address,
            displayNameHint = item.name,
            requestBondIfUnbonded = item.isPairingRemoved
        )
    }

    fun removeRegisteredDevice(address: String) {
        viewModelScope.launch {
            if (_uiState.value.controllerState.connectedDeviceAddress.equals(address, ignoreCase = true)) {
                container.bleClientManager.disconnectAndReset(keepMetadataCache = false)
            }
            container.settingsRepository.removeRegisteredDevice(address)
        }
    }

    fun openQueueSheet() {
        _uiState.update { it.copy(isQueueSheetVisible = true) }
        if (_uiState.value.controllerState.connectionStatus == ConnectionStatus.CONNECTED) {
            container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.REQUEST_QUEUE))
        }
    }

    fun dismissQueueSheet() {
        _uiState.update { it.copy(isQueueSheetVisible = false) }
    }

    fun onRefreshQueueClick() {
        container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.REQUEST_QUEUE))
    }

    fun onQueueTrackSelected(queueId: Long) {
        if (queueId < 0L) return
        container.bleClientManager.sendCommand(
            BleCommand(cmd = BleCommand.SKIP_TO_QUEUE_ITEM, queueId = queueId)
        )
    }

    fun startScan() {
        refreshSystemHealth()
        container.bleClientManager.startScan()
    }

    fun stopScan() {
        container.bleClientManager.stopScan()
    }

    fun pairAndConnectDevice(address: String, name: String) {
        viewModelScope.launch {
            container.settingsRepository.upsertRegisteredDevice(address, name)
        }
        container.bleClientManager.connectToDevice(
            address = address,
            displayNameHint = name,
            requestBondIfUnbonded = true
        )
    }

    fun reconnectLastDevice() {
        val current = _uiState.value
        val settings = current.settings
        if (settings.lastConnectedMac.isBlank()) {
            setGuideSheetVisible(true)
            return
        }
        container.bleClientManager.connectToDevice(
            address = settings.lastConnectedMac,
            displayNameHint = settings.lastConnectedName,
            requestBondIfUnbonded = current.isLastConnectedPairingRemoved
        )
    }

    fun disconnectController() {
        container.bleClientManager.disconnectAndReset(keepMetadataCache = false)
    }

    fun setAutoConnect(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.setAutoConnect(enabled)
        }
    }

    // --- Transport, Mute, Shuffle, Repeat & Numeric Volume Actions (Controller) ---

    fun onPlayPauseClick() {
        // Immediately stop local seek interpolation if pausing so seek bar never drifts
        if (_uiState.value.controllerState.playbackState.isPlaying) {
            interpolationJob?.cancel()
            interpolationJob = null
        }
        container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.PLAY_PAUSE))
    }

    fun onNextClick() {
        container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.NEXT))
    }

    fun onPrevClick() {
        container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.PREV))
    }

    fun onRefreshAllClick() {
        container.bleClientManager.forceReconnectAndSync()
    }

    fun onToggleShuffleClick() {
        val nextMode = if (_uiState.value.displayShuffleMode == PlaybackStateDto.SHUFFLE_ON) {
            PlaybackStateDto.SHUFFLE_OFF
        } else {
            PlaybackStateDto.SHUFFLE_ON
        }
        _uiState.update { it.copy(displayShuffleMode = nextMode) }
        container.bleClientManager.sendCommand(
            BleCommand(cmd = BleCommand.SHUFFLE_TOGGLE, mode = nextMode)
        )
    }

    fun onCycleRepeatClick() {
        val nextMode = PlaybackStateDto.nextRepeatMode(_uiState.value.displayRepeatMode)
        _uiState.update { it.copy(displayRepeatMode = nextMode) }
        container.bleClientManager.sendCommand(
            BleCommand(cmd = BleCommand.REPEAT_CYCLE, mode = nextMode)
        )
    }

    /**
     * Toggles volume between 0 (mute) and the volume prior to muting.
     */
    fun onMuteToggleClick() {
        val maxVol = _uiState.value.controllerState.playbackState.maxVolume.coerceAtLeast(1)
        val currentVol = _uiState.value.displayVolume

        if (currentVol > 0) {
            preMuteVolume = currentVol
            _uiState.update { it.copy(displayVolume = 0, isMuted = true) }
            container.bleClientManager.sendCommand(
                BleCommand(cmd = BleCommand.VOL_SET, value = 0)
            )
        } else {
            val restored = preMuteVolume
                .takeIf { it > 0 }
                ?.coerceIn(1, maxVol)
                ?: (maxVol / 3).coerceAtLeast(1)
            _uiState.update { it.copy(displayVolume = restored, isMuted = false) }
            container.bleClientManager.sendCommand(
                BleCommand(cmd = BleCommand.VOL_SET, value = restored)
            )
        }
    }

    fun onSeekDragChange(newPositionMs: Long) {
        isUserDraggingSeek = true
        val clamped = newPositionMs.coerceAtLeast(0L)
        _uiState.update { it.copy(interpolatedPositionMs = clamped) }

        seekDebounceJob?.cancel()
        seekDebounceJob = viewModelScope.launch {
            delay(250L)
            container.bleClientManager.sendCommand(
                BleCommand(cmd = BleCommand.SEEK_TO, positionMs = clamped)
            )
        }
    }

    fun onSeekDragFinished() {
        val targetPos = _uiState.value.interpolatedPositionMs
        seekDebounceJob?.cancel()
        positionAnchorMs = targetPos
        positionAnchorElapsedMs = SystemClock.elapsedRealtime()
        isUserDraggingSeek = false
        container.bleClientManager.sendCommand(
            BleCommand(cmd = BleCommand.SEEK_TO, positionMs = targetPos)
        )
    }

    fun onVolumeStepDown() {
        val currentVol = _uiState.value.displayVolume
        val nextVol = (currentVol - 1).coerceAtLeast(0)
        _uiState.update { it.copy(displayVolume = nextVol, isMuted = (nextVol == 0)) }
        container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.VOL_DOWN))
    }

    fun onVolumeStepUp() {
        val maxVol = _uiState.value.controllerState.playbackState.maxVolume.coerceAtLeast(1)
        val currentVol = _uiState.value.displayVolume
        val nextVol = (currentVol + 1).coerceAtMost(maxVol)
        if (nextVol > 0) {
            preMuteVolume = nextVol
        }
        _uiState.update { it.copy(displayVolume = nextVol, isMuted = false) }
        container.bleClientManager.sendCommand(BleCommand(cmd = BleCommand.VOL_UP))
    }

    // --- Receiver Actions ---

    fun setReceiverServiceEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.setReceiverServiceEnabled(enabled)
            if (enabled) {
                refreshSystemHealth()
                ReceiverService.start(appContext)
            } else {
                ReceiverService.stop(appContext)
                container.bleServerManager.stopServer()
            }
        }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsRepository.setAutoStartOnBoot(enabled)
        }
    }

    fun setPairingMode(enabled: Boolean) {
        container.bleServerManager.setPairingMode(enabled)
    }

    override fun onCleared() {
        interpolationJob?.cancel()
        seekDebounceJob?.cancel()
        container.bleClientManager.stopScan()
        if (_uiState.value.role == AppRole.CONTROLLER) {
            container.bleClientManager.disconnectAndReset()
        }
        super.onCleared()
    }

    companion object {
        fun factory(application: PocketTuneApp): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return MainViewModel(
                        appContext = application.applicationContext,
                        container = application.container
                    ) as T
                }
            }
        }
    }
}
