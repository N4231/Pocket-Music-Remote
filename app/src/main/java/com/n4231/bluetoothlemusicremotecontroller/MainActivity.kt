package com.n4231.bluetoothlemusicremotecontroller

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.PhonelinkRing
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.n4231.bluetoothlemusicremotecontroller.ble.BlePermissionHelper
import com.n4231.bluetoothlemusicremotecontroller.ble.ConnectionStatus
import com.n4231.bluetoothlemusicremotecontroller.data.AppRole
import com.n4231.bluetoothlemusicremotecontroller.ui.MainUiState
import com.n4231.bluetoothlemusicremotecontroller.ui.MainViewModel
import com.n4231.bluetoothlemusicremotecontroller.ui.controller.ControllerScreen
import com.n4231.bluetoothlemusicremotecontroller.ui.controller.components.PairedDevicePickerDialog
import com.n4231.bluetoothlemusicremotecontroller.ui.controller.components.PlaybackQueueSheet
import com.n4231.bluetoothlemusicremotecontroller.ui.onboarding.ConnectionGuideSheet
import com.n4231.bluetoothlemusicremotecontroller.ui.onboarding.FirstLaunchOnboardingDialog
import com.n4231.bluetoothlemusicremotecontroller.ui.receiver.ReceiverScreen
import com.n4231.bluetoothlemusicremotecontroller.ui.theme.PocketTuneTheme
import com.n4231.bluetoothlemusicremotecontroller.ui.theme.StatusConnectedGreen
import com.n4231.bluetoothlemusicremotecontroller.ui.theme.StatusConnectedGreenDark
import com.n4231.bluetoothlemusicremotecontroller.ui.theme.StatusWarningAmber
import com.n4231.bluetoothlemusicremotecontroller.ui.theme.StatusWarningAmberDark

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.factory(application as PocketTuneApp)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                AndroidColor.TRANSPARENT,
                AndroidColor.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.auto(
                AndroidColor.TRANSPARENT,
                AndroidColor.TRANSPARENT
            )
        )
        setContent {
            PocketTuneTheme {
                PocketTuneRoot(viewModel = viewModel)
            }
        }
    }
}

private class BatchGrantTracker {
    var active: Boolean = false
    var includeNotificationAccess: Boolean = false
    var askedRuntimePerms: Boolean = false
    var askedBluetoothEnable: Boolean = false
    var askedBatteryExemption: Boolean = false
    var askedNotificationAccess: Boolean = false

    fun reset(withNotificationAccess: Boolean) {
        active = true
        includeNotificationAccess = withNotificationAccess
        askedRuntimePerms = false
        askedBluetoothEnable = false
        askedBatteryExemption = false
        askedNotificationAccess = false
    }

    fun finish() {
        active = false
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun PocketTuneRoot(viewModel: MainViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val batchTracker = remember { BatchGrantTracker() }
    var proceedNextBatchStep by remember { mutableStateOf<(() -> Unit)?>(null) }

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshSystemHealth()
        if (batchTracker.active) {
            proceedNextBatchStep?.invoke()
        }
    }

    val settingsResultLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshSystemHealth()
        if (batchTracker.active) {
            proceedNextBatchStep?.invoke()
        }
    }

    val launchBluetoothEnableIntent: () -> Unit = {
        try {
            settingsResultLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (_: Exception) {
            try {
                settingsResultLauncher.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            } catch (_: Exception) {
            }
        }
    }

    val requestEnableBluetooth: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !BlePermissionHelper.hasConnectPermission(context)
        ) {
            permissionsLauncher.launch(BlePermissionHelper.getRequiredRuntimePermissions().toTypedArray())
        } else {
            launchBluetoothEnableIntent()
        }
    }

    val requestRuntimePermissions: () -> Unit = {
        val perms = BlePermissionHelper.getRequiredRuntimePermissions()
        if (perms.isNotEmpty()) {
            permissionsLauncher.launch(perms.toTypedArray())
        } else {
            viewModel.refreshSystemHealth()
        }
    }

    val openNotificationListenerSettings: () -> Unit = {
        val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
        } else {
            "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"
        }
        try {
            settingsResultLauncher.launch(Intent(action))
        } catch (_: Exception) {
            try {
                settingsResultLauncher.launch(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
            }
        }
    }

    val requestBatteryOptimizationExemption: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
                settingsResultLauncher.launch(intent)
            } catch (_: Exception) {
                try {
                    settingsResultLauncher.launch(
                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    )
                } catch (_: Exception) {
                }
            }
        }
    }

    // Sequential batch permission runner for first-launch onboarding
    proceedNextBatchStep = runner@{
        if (!batchTracker.active) return@runner

        // 1. Runtime permissions (BLE / Location / Post Notifications)
        val requiredPerms = BlePermissionHelper.getRequiredRuntimePermissions()
        if (!batchTracker.askedRuntimePerms &&
            requiredPerms.isNotEmpty() &&
            !BlePermissionHelper.hasAllRuntimePermissions(context)
        ) {
            batchTracker.askedRuntimePerms = true
            permissionsLauncher.launch(requiredPerms.toTypedArray())
            return@runner
        }

        // 2. Enable Bluetooth (if connect permission is available)
        if (!batchTracker.askedBluetoothEnable &&
            BlePermissionHelper.hasConnectPermission(context) &&
            !BlePermissionHelper.isBluetoothEnabled(context)
        ) {
            batchTracker.askedBluetoothEnable = true
            launchBluetoothEnableIntent()
            return@runner
        }

        // 3. Battery optimization exemption (API 23+)
        if (!batchTracker.askedBatteryExemption &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            !BlePermissionHelper.isIgnoringBatteryOptimizations(context)
        ) {
            batchTracker.askedBatteryExemption = true
            requestBatteryOptimizationExemption()
            return@runner
        }

        // 4. Notification listener access (when user opted in for Receiver usage)
        if (batchTracker.includeNotificationAccess &&
            !batchTracker.askedNotificationAccess &&
            !BlePermissionHelper.isNotificationListenerEnabled(context)
        ) {
            batchTracker.askedNotificationAccess = true
            openNotificationListenerSettings()
            return@runner
        }

        // All batch steps completed -> show Step 6 capability result popup!
        batchTracker.finish()
        viewModel.advanceFirstLaunchToCapabilityResult()
    }

    // Refresh permissions & Bluetooth state whenever returning to foreground or Bluetooth state changes
    DisposableEffect(lifecycleOwner, context) {
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemHealth()
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

        val btStateReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED ||
                    intent.action == BluetoothDevice.ACTION_BOND_STATE_CHANGED
                ) {
                    viewModel.refreshSystemHealth()
                }
            }
        }
        val btFilter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            context,
            btStateReceiver,
            btFilter,
            ContextCompat.RECEIVER_EXPORTED
        )

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            try {
                context.unregisterReceiver(btStateReceiver)
            } catch (_: Exception) {
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            PocketTuneTopHeader(
                uiState = uiState,
                onRoleSelected = viewModel::switchRole,
                onOpenGuide = { viewModel.setGuideSheetVisible(true) }
            )
        }
    ) { innerPadding ->
        Crossfade(
            targetState = uiState.role,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            label = "role_screen_crossfade"
        ) { activeRole ->
            when (activeRole) {
                AppRole.CONTROLLER -> {
                    ControllerScreen(
                        uiState = uiState,
                        onOpenConnectionGuide = { viewModel.setGuideSheetVisible(true) },
                        onOpenPairedDevicesPicker = viewModel::openPairedDevicesDialog,
                        onReconnectLastClick = viewModel::reconnectLastDevice,
                        onDisconnectClick = viewModel::disconnectController,
                        onRefreshClick = viewModel::onRefreshAllClick,
                        onMuteToggleClick = viewModel::onMuteToggleClick,
                        onPrevClick = viewModel::onPrevClick,
                        onPlayPauseClick = viewModel::onPlayPauseClick,
                        onNextClick = viewModel::onNextClick,
                        onOpenQueueClick = viewModel::openQueueSheet,
                        onToggleShuffleClick = viewModel::onToggleShuffleClick,
                        onCycleRepeatClick = viewModel::onCycleRepeatClick,
                        onSeekChange = viewModel::onSeekDragChange,
                        onSeekFinished = viewModel::onSeekDragFinished,
                        onVolumeDownClick = viewModel::onVolumeStepDown,
                        onVolumeUpClick = viewModel::onVolumeStepUp,
                        onDismissReconnectTip = viewModel::dismissReconnectTip
                    )
                }

                AppRole.RECEIVER -> {
                    ReceiverScreen(
                        uiState = uiState,
                        onToggleReceiverService = viewModel::setReceiverServiceEnabled,
                        onTogglePairingMode = viewModel::setPairingMode,
                        onToggleAutoStartOnBoot = viewModel::setAutoStartOnBoot,
                        onSwitchToControllerRole = { viewModel.switchRole(AppRole.CONTROLLER) },
                        onRequestEnableBluetooth = requestEnableBluetooth,
                        onRequestRuntimePermissions = requestRuntimePermissions,
                        onOpenNotificationAccessSettings = openNotificationListenerSettings,
                        onRequestBatteryOptimizationExemption = requestBatteryOptimizationExemption
                    )
                }
            }
        }
    }

    // First-launch Batch Permission & Step 6 Capability Result Popup
    FirstLaunchOnboardingDialog(
        stage = uiState.firstLaunchStage,
        health = uiState.systemHealth,
        onStartBatchPermissionGrant = { includeNotificationAccess ->
            batchTracker.reset(includeNotificationAccess)
            proceedNextBatchStep?.invoke()
        },
        onSkipToCapabilityResult = {
            batchTracker.finish()
            viewModel.advanceFirstLaunchToCapabilityResult()
        },
        onRequestEnableBluetoothForRecheck = requestEnableBluetooth,
        onCompleteWithRole = { chosenRole ->
            batchTracker.finish()
            viewModel.completeFirstLaunchOnboarding(chosenRole)
        }
    )

    // App-Registered Devices Quick Switcher Dialog (from tapping "接続先: ...")
    if (uiState.isPairedDevicesDialogVisible) {
        PairedDevicePickerDialog(
            registeredDevices = uiState.registeredDeviceItems,
            onSelectDevice = viewModel::connectToRegisteredDevice,
            onRemoveDevice = viewModel::removeRegisteredDevice,
            onOpenScanGuide = { viewModel.setGuideSheetVisible(true) },
            onDismiss = viewModel::dismissPairedDevicesDialog
        )
    }

    // Playback Queue & Track History BottomSheet (from button right of Next Track)
    if (uiState.isQueueSheetVisible) {
        PlaybackQueueSheet(
            queueDto = uiState.controllerState.playbackQueue,
            currentMetadata = uiState.controllerState.metadata,
            isShuffleEnabled = uiState.displayShuffleMode == "on",
            localHistoryFallback = uiState.localSessionHistory,
            onSelectQueueTrack = viewModel::onQueueTrackSelected,
            onRefreshQueue = viewModel::onRefreshQueueClick,
            onDismiss = viewModel::dismissQueueSheet
        )
    }

    // 6-Step Connection & Permission Guide BottomSheet (with collapsed checkmarked Steps 1..4)
    if (uiState.isGuideSheetVisible) {
        ConnectionGuideSheet(
            uiState = uiState,
            onDismiss = { viewModel.setGuideSheetVisible(false) },
            onRequestEnableBluetooth = requestEnableBluetooth,
            onRequestRuntimePermissions = requestRuntimePermissions,
            onOpenNotificationAccessSettings = openNotificationListenerSettings,
            onRequestBatteryOptimizationExemption = requestBatteryOptimizationExemption,
            onStartScan = viewModel::startScan,
            onStopScan = viewModel::stopScan,
            onSelectScannedDevice = { device ->
                viewModel.pairAndConnectDevice(device.address, device.name)
                viewModel.setGuideSheetVisible(false)
            },
            onToggleAutoConnect = viewModel::setAutoConnect
        )
    }
}

/**
 * Common Header (Spec Section 4.1):
 * - Left: Connection Status Indicator (未接続 / 探索中 / ペアリング待機 / 接続済み / 再接続中)
 * - Right: Controller ⇔ Receiver role toggle switch + Connection Guide launch button
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PocketTuneTopHeader(
    uiState: MainUiState,
    onRoleSelected: (AppRole) -> Unit,
    onOpenGuide: () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val greenDot = if (isDark) StatusConnectedGreenDark else StatusConnectedGreen
    val amberDot = if (isDark) StatusWarningAmberDark else StatusWarningAmber
    val idleDot = MaterialTheme.colorScheme.outline

    val (dotColor, statusText) = if (uiState.role == AppRole.CONTROLLER) {
        when (uiState.controllerState.connectionStatus) {
            ConnectionStatus.CONNECTED -> greenDot to "接続済み"
            ConnectionStatus.SCANNING -> amberDot to "探索中"
            ConnectionStatus.PAIRING -> amberDot to "ペアリング待機"
            ConnectionStatus.CONNECTING -> amberDot to "接続中"
            ConnectionStatus.RECONNECTING -> amberDot to "再接続中"
            ConnectionStatus.DISCONNECTED -> idleDot to "未接続"
        }
    } else {
        val server = uiState.receiverBleState
        when {
            server.connectedControllers.isNotEmpty() ->
                greenDot to "接続済み (${server.connectedControllers.size})"
            uiState.isReceiverServiceRunning && server.isAdvertising ->
                amberDot to "待受中"
            else -> idleDot to "待機停止"
        }
    }

    Surface(
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: Connection Status Indicator Chip
            Surface(
                onClick = onOpenGuide,
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Right: Role Icon Segmented Button (consistent across phone & tablet) + Connection Guide Button
            Row(verticalAlignment = Alignment.CenterVertically) {
                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(
                        selected = uiState.role == AppRole.CONTROLLER,
                        onClick = { onRoleSelected(AppRole.CONTROLLER) },
                        enabled = !uiState.isSwitchingRole,
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        icon = {}
                    ) {
                        Icon(
                            imageVector = Icons.Default.SettingsRemote,
                            contentDescription = "リモコンモード",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    SegmentedButton(
                        selected = uiState.role == AppRole.RECEIVER,
                        onClick = { onRoleSelected(AppRole.RECEIVER) },
                        enabled = !uiState.isSwitchingRole,
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        icon = {}
                    ) {
                        Icon(
                            imageVector = Icons.Default.PhonelinkRing,
                            contentDescription = "受信モード",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(2.dp))

                IconButton(onClick = onOpenGuide) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                        contentDescription = "接続・権限ガイドを開く",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
