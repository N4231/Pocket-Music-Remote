package com.n4231.bluetoothlemusicremotecontroller.ui.receiver

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.n4231.bluetoothlemusicremotecontroller.ble.PeripheralSupportStatus
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackStateDto
import com.n4231.bluetoothlemusicremotecontroller.ui.MainUiState
import com.n4231.bluetoothlemusicremotecontroller.ui.controller.components.AudioOutputCard

/**
 * Receiver Dashboard Screen:
 * - Standby toggle + 1-minute auto-off Pairing Mode toggle
 * - Connected remote controllers & auto-start on boot toggle
 * - Detected active media session mini-card & audio output status
 * - Permission health checklist
 */
@Composable
fun ReceiverScreen(
    uiState: MainUiState,
    onToggleReceiverService: (Boolean) -> Unit,
    onTogglePairingMode: (Boolean) -> Unit,
    onToggleAutoStartOnBoot: (Boolean) -> Unit,
    onSwitchToControllerRole: () -> Unit,
    onRequestEnableBluetooth: () -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onOpenNotificationAccessSettings: () -> Unit,
    onRequestBatteryOptimizationExemption: () -> Unit,
    modifier: Modifier = Modifier
) {
    val health = uiState.systemHealth
    val server = uiState.receiverBleState
    val media = uiState.localMedia
    val isUnsupported = health.peripheralSupport == PeripheralSupportStatus.UNSUPPORTED

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (isUnsupported) {
            ElevatedCard(
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "この端末は受信モードに対応していません",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "端末の Bluetooth ハードウェアが受信側としての待機機能に対応していないため、リモコン側専用端末としてご利用いただけます。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(onClick = onSwitchToControllerRole) {
                        Text("リモコンモードへ切り替える")
                    }
                }
            }
        }

        // 1. Standby & Pairing Mode Status Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "受信待機",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        val statusSub = when {
                            isUnsupported -> "受信モード非対応"
                            uiState.isReceiverServiceRunning && server.isAdvertising ->
                                "バックグラウンドで接続待機中"
                            uiState.isReceiverServiceRunning ->
                                "待機準備中（権限または Bluetooth を確認してください）"
                            else -> "待機停止中"
                        }
                        Text(
                            text = statusSub,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (server.isAdvertising) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    Switch(
                        checked = uiState.settings.receiverServiceEnabled && !isUnsupported,
                        onCheckedChange = onToggleReceiverService,
                        enabled = !isUnsupported
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                // Pairing Mode Toggle (Auto-OFF after 1 minute)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "ペアリングモード",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = if (server.isPairingMode) {
                                "新しいリモコンから検索可能（残り ${server.pairingRemainingSeconds}秒で自動OFF）"
                            } else {
                                "新しい端末を登録するときだけONにしてください（1分で自動OFF）"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (server.isPairingMode) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    Switch(
                        checked = server.isPairingMode,
                        onCheckedChange = onTogglePairingMode,
                        enabled = !isUnsupported && uiState.isReceiverServiceRunning
                    )
                }

                if (server.localBluetoothName.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "この端末の表示名: ${server.localBluetoothName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (!server.errorMessage.isNullOrBlank() && !isUnsupported) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = server.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                Text(
                    text = "接続中のリモコン端末 (${server.connectedControllers.size}台)",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                )
                Spacer(modifier = Modifier.height(6.dp))
                if (server.connectedControllers.isEmpty()) {
                    Text(
                        text = "現在接続中のリモコンはありません。初めて接続する場合は上の「ペアリングモード」をONにして、リモコン側からスキャンしてください。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    server.connectedControllers.forEach { peer ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhoneAndroid,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = peer.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                                )
                                Text(
                                    text = peer.address,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "端末再起動時に自動で待機開始",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "再起動後にバックグラウンドで待機を自動再開します",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = uiState.settings.autoStartOnBoot,
                        onCheckedChange = onToggleAutoStartOnBoot,
                        enabled = !isUnsupported
                    )
                }
            }
        }

        // 2. Currently Playing Track Mini-Card
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "検知中のメディアセッション",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                    )
                    val stateBadge = when (media.playbackState.state) {
                        PlaybackStateDto.STATE_PLAYING -> "再生中"
                        PlaybackStateDto.STATE_PAUSED -> "一時停止"
                        PlaybackStateDto.STATE_STOPPED -> "停止"
                        else -> "未再生"
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (media.playbackState.isPlaying) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    ) {
                        Text(
                            text = stateBadge,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (media.playbackState.isPlaying) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    val bitmap = media.artworkBitmap
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        if (bitmap != null) {
                            val img = remember(bitmap) { bitmap.asImageBitmap() }
                            Image(
                                bitmap = img,
                                contentDescription = "サムネイル",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.MusicNote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = media.metadata.title.ifBlank {
                                if (!health.isNotificationListenerEnabled) {
                                    "通知アクセス権限を許可してください"
                                } else {
                                    "アクティブな音楽アプリ待機中"
                                }
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val artistText = media.metadata.artist.ifBlank {
                            if (media.metadata.title.isBlank()) {
                                "音楽を再生すると曲情報がここに表示されます"
                            } else {
                                "不明なアーティスト"
                            }
                        }
                        Text(
                            text = artistText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 3. Current Audio Output & Battery Status
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "この端末のオーディオ出力経路",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            )
            AudioOutputCard(
                audioOutput = uiState.localAudioOutput,
                isConnected = true
            )
        }

        // 4. Required Permissions Health Checklist
        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "必須権限・バックグラウンド動作チェック",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                )

                PermissionChecklistRow(
                    icon = Icons.Default.Bluetooth,
                    title = "Bluetooth 有効化",
                    subtitle = if (health.isBluetoothEnabled) "有効です" else "オフになっています",
                    isHealthy = health.isBluetoothEnabled,
                    actionLabel = "ONにする",
                    onActionClick = onRequestEnableBluetooth
                )

                PermissionChecklistRow(
                    icon = Icons.Default.Security,
                    title = "Bluetooth 通信・通知権限",
                    subtitle = if (health.hasRuntimePermissions) "すべて許可済み" else "接続待機と通知の表示に必要です",
                    isHealthy = health.hasRuntimePermissions,
                    actionLabel = "許可する",
                    onActionClick = onRequestRuntimePermissions
                )

                PermissionChecklistRow(
                    icon = Icons.Default.NotificationsActive,
                    title = "通知へのアクセス（曲情報・操作に必須）",
                    subtitle = if (health.isNotificationListenerEnabled) {
                        "メディアセッション連携が有効です"
                    } else {
                        "外部音楽アプリの曲名取得・再生操作に必要です"
                    },
                    isHealthy = health.isNotificationListenerEnabled,
                    actionLabel = "設定を開く",
                    onActionClick = onOpenNotificationAccessSettings
                )

                PermissionChecklistRow(
                    icon = Icons.Default.BatteryChargingFull,
                    title = "省電力最適化の除外",
                    subtitle = if (health.isIgnoringBatteryOptimizations) {
                        "除外済み（カバン内スリープ耐性OK）"
                    } else {
                        "バックグラウンドでの自動終了を防止します"
                    },
                    isHealthy = health.isIgnoringBatteryOptimizations,
                    actionLabel = "除外する",
                    onActionClick = onRequestBatteryOptimizationExemption
                )
            }
        }
    }
}

@Composable
private fun PermissionChecklistRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isHealthy: Boolean,
    actionLabel: String,
    onActionClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = CircleShape,
            color = if (isHealthy) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.errorContainer
            },
            modifier = Modifier.size(36.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = if (isHealthy) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    }
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        if (isHealthy) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = "完了",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
        } else {
            FilledTonalButton(onClick = onActionClick) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(text = actionLabel, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
