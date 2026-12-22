package com.n4231.bluetoothlemusicremotecontroller.ui.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.n4231.bluetoothlemusicremotecontroller.ble.PeripheralSupportStatus
import com.n4231.bluetoothlemusicremotecontroller.data.AppRole
import com.n4231.bluetoothlemusicremotecontroller.ui.FirstLaunchStage
import com.n4231.bluetoothlemusicremotecontroller.ui.SystemHealthState

/**
 * First-launch two-stage popup:
 * 1. [FirstLaunchStage.PERMISSION_INTRO]: Explains required permissions and triggers one-tap batch grant.
 * 2. [FirstLaunchStage.CAPABILITY_RESULT]: Displays Step 6 compatibility diagnosis
 *    (Controller availability vs Receiver availability) and lets user pick their role.
 */
@Composable
fun FirstLaunchOnboardingDialog(
    stage: FirstLaunchStage,
    health: SystemHealthState,
    onStartBatchPermissionGrant: (includeNotificationAccess: Boolean) -> Unit,
    onSkipToCapabilityResult: () -> Unit,
    onRequestEnableBluetoothForRecheck: () -> Unit,
    onCompleteWithRole: (AppRole) -> Unit
) {
    when (stage) {
        FirstLaunchStage.HIDDEN -> return
        FirstLaunchStage.PERMISSION_INTRO -> {
            PermissionIntroPopup(
                health = health,
                onStartBatchGrant = onStartBatchPermissionGrant,
                onSkipToCapability = onSkipToCapabilityResult
            )
        }
        FirstLaunchStage.CAPABILITY_RESULT -> {
            CapabilityResultPopup(
                health = health,
                onRequestEnableBluetooth = onRequestEnableBluetoothForRecheck,
                onSelectRoleAndFinish = onCompleteWithRole
            )
        }
    }
}

@Composable
private fun PermissionIntroPopup(
    health: SystemHealthState,
    onStartBatchGrant: (includeNotificationAccess: Boolean) -> Unit,
    onSkipToCapability: () -> Unit
) {
    var includeNotificationAccess by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = {
            Text(
                text = "初回セットアップ・権限の確認",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Pocket Music Remote がオフライン Bluetooth 通信とバックグラウンド動作を行うため、以下の権限を使用します。「まとめて許可する」を押すと順番に許可画面が開きます。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                PermissionExplanationItem(
                    icon = Icons.Default.Security,
                    title = "Bluetooth 通信・通知の権限",
                    description = "付近の端末の検出・接続と、リモコン操作用の通知表示に使用します。",
                    isGranted = health.hasRuntimePermissions
                )

                PermissionExplanationItem(
                    icon = Icons.Default.Bluetooth,
                    title = "Bluetooth の有効化",
                    description = "インターネットを使わずに端末間で直接通信を行うためにオンにします。",
                    isGranted = health.isBluetoothEnabled
                )

                PermissionExplanationItem(
                    icon = Icons.Default.BatteryChargingFull,
                    title = "省電力最適化の除外",
                    description = "画面消灯後やカバン収納時にバックグラウンド通信が切断されるのを防ぎます。",
                    isGranted = health.isIgnoringBatteryOptimizations
                )

                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { includeNotificationAccess = !includeNotificationAccess }
                            .padding(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = includeNotificationAccess || health.isNotificationListenerEnabled,
                                onCheckedChange = { includeNotificationAccess = it },
                                enabled = !health.isNotificationListenerEnabled
                            )
                            Icon(
                                imageVector = Icons.Default.NotificationsActive,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "受信側（音楽再生側）の通知アクセスも設定する",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = "※この端末で音楽アプリを再生してカバンに入れる場合にチェックしてください（リモコン側のみなら不要です）。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onStartBatchGrant(includeNotificationAccess) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("まとめて許可する")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onSkipToCapability,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("あとで個別に設定する（対応モード判定へ）")
            }
        }
    )
}

@Composable
private fun PermissionExplanationItem(
    icon: ImageVector,
    title: String,
    description: String,
    isGranted: Boolean
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = if (isGranted) {
                    Icons.Default.CheckCircle
                } else {
                    Icons.Default.RadioButtonUnchecked
                },
                contentDescription = null,
                tint = if (isGranted) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                },
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun CapabilityResultPopup(
    health: SystemHealthState,
    onRequestEnableBluetooth: () -> Unit,
    onSelectRoleAndFinish: (AppRole) -> Unit
) {
    val support = health.peripheralSupport
    val receiverSupported = support == PeripheralSupportStatus.SUPPORTED

    AlertDialog(
        onDismissRequest = { onSelectRoleAndFinish(AppRole.CONTROLLER) },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = {
            Text(
                text = "この端末の対応モード判定",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "端末の Bluetooth ハードウェア診断結果（Step 6）です。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                CapabilityCard(
                    title = "リモコン側（操作端末）",
                    badgeText = "利用可能",
                    isSupported = true,
                    isPending = false,
                    description = "手元で再生・スキップ・音量・ミュート・シャッフル・リピート操作やイヤホン電池残量の確認を行えます。"
                )

                when (support) {
                    PeripheralSupportStatus.SUPPORTED -> {
                        CapabilityCard(
                            title = "受信側（音楽再生端末）",
                            badgeText = "利用可能",
                            isSupported = true,
                            isPending = false,
                            description = "受信モードに対応しています。カバンに入れる音楽再生端末としても利用可能です。"
                        )
                    }
                    PeripheralSupportStatus.BLUETOOTH_DISABLED -> {
                        CapabilityCard(
                            title = "受信側（音楽再生端末）",
                            badgeText = "Bluetooth オフ（未判定）",
                            isSupported = false,
                            isPending = true,
                            description = "Bluetooth がオフのため受信モードへの対応状況を判定できません。オンにすると再判定できます。"
                        )
                        FilledTonalButton(
                            onClick = onRequestEnableBluetooth,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Bluetooth をオンにして再判定")
                        }
                    }
                    PeripheralSupportStatus.UNSUPPORTED -> {
                        CapabilityCard(
                            title = "受信側（音楽再生端末）",
                            badgeText = "非対応",
                            isSupported = false,
                            isPending = false,
                            description = "この端末は受信モードに非対応のため、リモコン側専用端末としてご利用ください。"
                        )
                    }
                }
            }
        },
        confirmButton = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onSelectRoleAndFinish(AppRole.CONTROLLER) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (support == PeripheralSupportStatus.UNSUPPORTED) {
                            "リモコン専用モードで始める"
                        } else {
                            "リモコン側（操作端末）で始める"
                        }
                    )
                }
                if (receiverSupported || support == PeripheralSupportStatus.BLUETOOTH_DISABLED) {
                    FilledTonalButton(
                        onClick = { onSelectRoleAndFinish(AppRole.RECEIVER) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("受信側（音楽再生端末）で始める")
                    }
                }
            }
        }
    )
}

@Composable
private fun CapabilityCard(
    title: String,
    badgeText: String,
    isSupported: Boolean,
    isPending: Boolean,
    description: String
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = when {
                            isSupported -> Icons.Default.CheckCircle
                            isPending -> Icons.AutoMirrored.Filled.HelpOutline
                            else -> Icons.Default.ErrorOutline
                        },
                        contentDescription = null,
                        tint = when {
                            isSupported -> MaterialTheme.colorScheme.primary
                            isPending -> MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = when {
                        isSupported -> MaterialTheme.colorScheme.primaryContainer
                        isPending -> MaterialTheme.colorScheme.secondaryContainer
                        else -> MaterialTheme.colorScheme.errorContainer
                    }
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = when {
                            isSupported -> MaterialTheme.colorScheme.onPrimaryContainer
                            isPending -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onErrorContainer
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
