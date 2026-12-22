package com.n4231.bluetoothlemusicremotecontroller.ui.onboarding

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.n4231.bluetoothlemusicremotecontroller.ble.ConnectionStatus
import com.n4231.bluetoothlemusicremotecontroller.ble.PeripheralSupportStatus
import com.n4231.bluetoothlemusicremotecontroller.ble.ScannedBleDevice
import com.n4231.bluetoothlemusicremotecontroller.data.AppRole
import com.n4231.bluetoothlemusicremotecontroller.ui.MainUiState

private data class SetupStepItem(
    val stepNumber: Int,
    val title: String,
    val description: String,
    val isCompleted: Boolean,
    val actionText: String,
    val onAction: () -> Unit,
    val badgeOverride: String? = null
)

/**
 * 6-Step Connection & Permission Setup Guide BottomSheet.
 * Checkmarked Steps 1..4 automatically fold into a single top accordion so Step 5 stays immediately visible.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionGuideSheet(
    uiState: MainUiState,
    onDismiss: () -> Unit,
    onRequestEnableBluetooth: () -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onOpenNotificationAccessSettings: () -> Unit,
    onRequestBatteryOptimizationExemption: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onSelectScannedDevice: (ScannedBleDevice) -> Unit,
    onToggleAutoConnect: (Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val health = uiState.systemHealth
    val isScanning = uiState.controllerState.connectionStatus == ConnectionStatus.SCANNING
    var isCompletedStepsExpanded by rememberSaveable { mutableStateOf(false) }

    val step2Description = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            "付近のデバイスへの接続権限と通知の表示権限を許可します。"
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            "付近のデバイスへの検出・接続権限を許可します。"
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
            "Bluetooth 機器を検索するための位置情報権限を許可します。"
        else ->
            "追加の権限リクエストは不要です。"
    }

    val step3Completed = health.isNotificationListenerEnabled || uiState.role == AppRole.CONTROLLER
    val step3Badge = if (uiState.role == AppRole.CONTROLLER && !health.isNotificationListenerEnabled) {
        "受信時のみ必要"
    } else {
        null
    }

    val initialSetupSteps = listOf(
        SetupStepItem(
            stepNumber = 1,
            title = "Bluetooth の有効化",
            description = "端末間で直接通信を行うため Bluetooth をオンにします。",
            isCompleted = health.isBluetoothEnabled,
            actionText = "Bluetooth を有効化",
            onAction = onRequestEnableBluetooth
        ),
        SetupStepItem(
            stepNumber = 2,
            title = "通信・通知パーミッション",
            description = step2Description,
            isCompleted = health.hasRuntimePermissions,
            actionText = "権限を許可",
            onAction = onRequestRuntimePermissions
        ),
        SetupStepItem(
            stepNumber = 3,
            title = if (uiState.role == AppRole.RECEIVER) {
                "通知へのアクセス（受信側必須）"
            } else {
                "通知へのアクセス（受信側として使う場合のみ必須）"
            },
            description = "外部音楽アプリの再生曲情報・アートワーク取得とリモコン操作に必要です。",
            isCompleted = step3Completed,
            actionText = "通知アクセス設定",
            onAction = onOpenNotificationAccessSettings,
            badgeOverride = step3Badge
        ),
        SetupStepItem(
            stepNumber = 4,
            title = "省電力最適化の除外",
            description = "画面消灯中やカバン収納時にバックグラウンド通信が切断されるのを防ぎます。",
            isCompleted = health.isIgnoringBatteryOptimizations,
            actionText = "最適化から除外",
            onAction = onRequestBatteryOptimizationExemption
        )
    )

    val completedSteps = initialSetupSteps.filter { it.isCompleted }
    val pendingSteps = initialSetupSteps.filter { !it.isCompleted }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "接続・権限セットアップガイド",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = if (uiState.role == AppRole.CONTROLLER) {
                    "現在のモード: リモコン側（操作端末）"
                } else {
                    "現在のモード: 受信側（カバン内の音楽再生端末）"
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )

            // 1. Collapsed Summary Accordion at the TOP for all checkmarked Steps (Steps 1..4)
            if (completedSteps.isNotEmpty()) {
                OutlinedCard(
                    colors = CardDefaults.outlinedCardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { isCompletedStepsExpanded = !isCompletedStepsExpanded }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "完了済み",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "設定完了済みの項目 (${completedSteps.size} / ${initialSetupSteps.size})",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                                val stepNums = completedSteps.joinToString(", ") { "Step ${it.stepNumber}" }
                                Text(
                                    text = "$stepNums • タップで${if (isCompletedStepsExpanded) "折りたたむ" else "詳細を表示"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                imageVector = if (isCompletedStepsExpanded) {
                                    Icons.Default.ExpandLess
                                } else {
                                    Icons.Default.ExpandMore
                                },
                                contentDescription = if (isCompletedStepsExpanded) "折りたたむ" else "展開する",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = isCompletedStepsExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HorizontalDivider()
                                completedSteps.forEach { step ->
                                    WizardStepCard(step = step)
                                }
                            }
                        }
                    }
                }
            }

            // 2. Remaining Incomplete Steps among Steps 1..4
            pendingSteps.forEach { step ->
                WizardStepCard(step = step)
            }

            // 3. Step 5: Scan & Pairing
            OutlinedCard(
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Step 5 • スキャン & ペアリング接続",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    if (uiState.role == AppRole.CONTROLLER) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "前回接続した端末へ自動再接続",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Switch(
                                checked = uiState.settings.autoConnect,
                                onCheckedChange = onToggleAutoConnect
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Button(
                                onClick = if (isScanning) onStopScan else onStartScan,
                                enabled = health.isBluetoothEnabled && health.hasScanPermission
                            ) {
                                if (isScanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("スキャン停止")
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.BluetoothSearching,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("受信端末をスキャン")
                                }
                            }

                            Text(
                                text = "検出: ${uiState.controllerState.scannedDevices.size}台",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        val devices = uiState.controllerState.scannedDevices
                        if (devices.isEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "相手側の端末を「受信」モードに切り替え、「ペアリングモード」をONにしてからスキャンしてください。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Spacer(modifier = Modifier.height(10.dp))
                            devices.forEachIndexed { idx, device ->
                                if (idx > 0) {
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                }
                                ScannedDeviceRow(
                                    device = device,
                                    isCurrentlyConnected = uiState.controllerState.connectionStatus == ConnectionStatus.CONNECTED &&
                                        uiState.controllerState.connectedDeviceAddress == device.address,
                                    onClick = { onSelectScannedDevice(device) }
                                )
                            }
                        }
                    } else {
                        val pairingActive = uiState.receiverBleState.isPairingMode
                        val btName = uiState.receiverBleState.localBluetoothName.ifBlank { Build.MODEL ?: "Android" }
                        Text(
                            text = "この端末の表示名: $btName",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (pairingActive) {
                                "現在ペアリングモードON（残り ${uiState.receiverBleState.pairingRemainingSeconds}秒）です。もう1台の端末を「リモコン」モードにしてスキャンからこの端末をタップしてください。"
                            } else {
                                "新しいリモコンを登録するには、受信画面の「ペアリングモード」をONにしてください。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (pairingActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }

            // 4. Step 6: Hardware Compatibility Check (clean Japanese labels)
            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val support = health.peripheralSupport
                    Icon(
                        imageVector = if (support == PeripheralSupportStatus.UNSUPPORTED) {
                            Icons.Default.ErrorOutline
                        } else {
                            Icons.Default.CheckCircle
                        },
                        contentDescription = null,
                        tint = when (support) {
                            PeripheralSupportStatus.SUPPORTED -> MaterialTheme.colorScheme.primary
                            PeripheralSupportStatus.BLUETOOTH_DISABLED -> MaterialTheme.colorScheme.secondary
                            PeripheralSupportStatus.UNSUPPORTED -> MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Step 6 • リモコン側／受信側の対応状況",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = when (support) {
                                PeripheralSupportStatus.SUPPORTED ->
                                    "リモコン側: 対応 ／ 受信側: 対応"
                                PeripheralSupportStatus.BLUETOOTH_DISABLED ->
                                    "リモコン側: 対応 ／ 受信側: Bluetooth をオンにすると判定できます"
                                PeripheralSupportStatus.UNSUPPORTED ->
                                    "リモコン側: 対応 ／ 受信側: 非対応（リモコン専用）"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (support == PeripheralSupportStatus.UNSUPPORTED) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WizardStepCard(step: SetupStepItem) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Step ${step.stepNumber} • ${step.title}",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                if (step.badgeOverride != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = step.badgeOverride,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                } else if (step.isCompleted) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "完了",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = step.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!step.isCompleted || step.badgeOverride != null) {
                Spacer(modifier = Modifier.height(8.dp))
                FilledTonalButton(onClick = step.onAction) {
                    Text(step.actionText)
                }
            }
        }
    }
}

@Composable
private fun ScannedDeviceRow(
    device: ScannedBleDevice,
    isCurrentlyConnected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.SignalCellularAlt,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = device.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                if (device.isBonded) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = "ペアリング済",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            Text(
                text = "${device.address} • 電波強度 ${device.rssi} dBm",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (isCurrentlyConnected) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = "接続中",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        } else {
            FilledTonalButton(onClick = onClick) {
                Icon(
                    imageVector = Icons.Default.Link,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("接続")
            }
        }
    }
}
