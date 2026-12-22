package com.n4231.bluetoothlemusicremotecontroller.ui.controller

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.n4231.bluetoothlemusicremotecontroller.ble.ConnectionStatus
import com.n4231.bluetoothlemusicremotecontroller.ui.MainUiState
import com.n4231.bluetoothlemusicremotecontroller.ui.controller.components.ArtworkDisplayCard
import com.n4231.bluetoothlemusicremotecontroller.ui.controller.components.AudioOutputCard
import com.n4231.bluetoothlemusicremotecontroller.ui.controller.components.PlaybackSeekBar
import com.n4231.bluetoothlemusicremotecontroller.ui.controller.components.TrackMetadataHeader
import com.n4231.bluetoothlemusicremotecontroller.ui.controller.components.TransportAndVolumeControls

/**
 * 3-tier one-handed Controller screen:
 * - Tappable connection target pill to switch among app-registered devices (with unbond detection)
 * - Tier 1: Square album artwork, marquee track title/artist/album, interpolated seek slider
 * - Tier 2: Transport row ([Mute] [Prev] [64dp Play-Pause] [Next] [Queue]) & [Shuffle/Repeat + Numeric Volume]
 * - Tier 3: Playback phone Audio Output & Battery ElevatedCard
 */
@Composable
fun ControllerScreen(
    uiState: MainUiState,
    onOpenConnectionGuide: () -> Unit,
    onOpenPairedDevicesPicker: () -> Unit,
    onReconnectLastClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onMuteToggleClick: () -> Unit,
    onPrevClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onOpenQueueClick: () -> Unit,
    onToggleShuffleClick: () -> Unit,
    onCycleRepeatClick: () -> Unit,
    onSeekChange: (Long) -> Unit,
    onSeekFinished: () -> Unit,
    onVolumeDownClick: () -> Unit,
    onVolumeUpClick: () -> Unit,
    onDismissReconnectTip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ble = uiState.controllerState
    val isConnected = ble.connectionStatus == ConnectionStatus.CONNECTED
    val showFirstConnectTip = isConnected &&
        uiState.settings.onboardingCompleted &&
        !uiState.settings.reconnectTipDismissed

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Connection / Reconnecting Banner when not actively connected
        AnimatedVisibility(visible = !isConnected) {
            ConnectionQuickBanner(
                status = ble.connectionStatus,
                reconnectAttempt = ble.reconnectAttempt,
                nextRetrySec = ble.nextRetryDelaySec,
                lastDeviceName = uiState.settings.lastConnectedName,
                hasLastMac = uiState.settings.lastConnectedMac.isNotBlank(),
                hasRegisteredDevices = uiState.registeredDeviceItems.isNotEmpty(),
                isLastPairingRemoved = uiState.isLastConnectedPairingRemoved,
                errorMessage = ble.errorMessage,
                onOpenGuide = onOpenConnectionGuide,
                onOpenPairedPicker = onOpenPairedDevicesPicker,
                onReconnectLast = onReconnectLastClick,
                onCancelReconnect = onDisconnectClick,
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }

        // Connected peer bar — Tapping "接続先: ..." opens App-Registered Device Switcher
        AnimatedVisibility(visible = isConnected) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    onClick = onOpenPairedDevicesPicker,
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.BluetoothConnected,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "接続先: ${ble.connectedDeviceName.ifBlank { ble.connectedDeviceAddress }}",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = "登録済み端末から変更",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onRefreshClick,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "状態を再同期",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onDisconnectClick,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LinkOff,
                            contentDescription = "切断",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // Tier 1 (Top): Artwork + Metadata (with non-blocking first-connect tip overlay) + Seek Slider
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    ArtworkDisplayCard(
                        artworkBitmap = ble.artworkBitmap,
                        isLoading = ble.isArtworkLoading,
                        progress = ble.artworkProgress,
                        modifier = Modifier
                            .widthIn(max = 240.dp)
                            .fillMaxWidth(0.72f)
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    TrackMetadataHeader(
                        title = ble.metadata.title,
                        artist = ble.metadata.artist,
                        album = ble.metadata.album
                    )
                }

                // Non-blocking overlay covering ONLY Artwork through above SeekBar (other controls stay interactive!)
                androidx.compose.animation.AnimatedVisibility(
                    visible = showFirstConnectTip,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.matchParentSize()
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        tonalElevation = 8.dp,
                        shadowElevation = 8.dp,
                        border = BorderStroke(
                            width = 1.5.dp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                        ),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 4.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(18.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.LinkOff,
                                                contentDescription = "接続解除アイコン",
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Text(
                                                text = "接続解除ボタン",
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontWeight = FontWeight.Bold
                                                ),
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                    Text(
                                        text = "ヒント",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }

                                Text(
                                    text = "動作が不安定な時や、取得した情報がおかしい時は、右上の接続解除ボタンから一度接続を解除してから、再接続してみてください。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                Button(onClick = onDismissReconnectTip) {
                                    Text("OK")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            PlaybackSeekBar(
                positionMs = uiState.interpolatedPositionMs,
                durationMs = ble.metadata.durationMs,
                enabled = isConnected,
                onSeekChange = onSeekChange,
                onSeekFinished = onSeekFinished
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Tier 2 (Middle): Transport + [Shuffle/Repeat | Receiver Battery | Numeric Volume]
        TransportAndVolumeControls(
            isPlaying = ble.playbackState.isPlaying,
            isMuted = uiState.isMuted,
            shuffleMode = uiState.displayShuffleMode,
            repeatMode = uiState.displayRepeatMode,
            receiverDeviceBattery = ble.audioOutput.deviceBattery,
            isReceiverCharging = ble.audioOutput.isDeviceCharging,
            volume = uiState.displayVolume,
            maxVolume = ble.playbackState.maxVolume,
            enabled = isConnected,
            onMuteToggleClick = onMuteToggleClick,
            onPrevClick = onPrevClick,
            onPlayPauseClick = onPlayPauseClick,
            onNextClick = onNextClick,
            onQueueClick = onOpenQueueClick,
            onToggleShuffleClick = onToggleShuffleClick,
            onCycleRepeatClick = onCycleRepeatClick,
            onVolumeDownClick = onVolumeDownClick,
            onVolumeUpClick = onVolumeUpClick
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Tier 3 (Bottom): Remote Playback Device Audio Output Card
        AudioOutputCard(
            audioOutput = ble.audioOutput,
            isConnected = isConnected
        )
    }
}

@Composable
private fun ConnectionQuickBanner(
    status: ConnectionStatus,
    reconnectAttempt: Int,
    nextRetrySec: Int,
    lastDeviceName: String,
    hasLastMac: Boolean,
    hasRegisteredDevices: Boolean,
    isLastPairingRemoved: Boolean,
    errorMessage: String?,
    onOpenGuide: () -> Unit,
    onOpenPairedPicker: () -> Unit,
    onReconnectLast: () -> Unit,
    onCancelReconnect: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedCard(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (isLastPairingRemoved && status == ConnectionStatus.DISCONNECTED) {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            when (status) {
                ConnectionStatus.RECONNECTING -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "切断・自動再接続中 (試行 #$reconnectAttempt)",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = "指数バックオフ待機: ${nextRetrySec}秒間隔で受信端末を検索しています",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = onOpenPairedPicker) {
                            Text("接続先変更")
                        }
                        TextButton(onClick = onCancelReconnect) {
                            Text("停止")
                        }
                    }
                }

                ConnectionStatus.CONNECTING,
                ConnectionStatus.PAIRING -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = if (status == ConnectionStatus.PAIRING) {
                                "ペアリング承認を待機しています..."
                            } else {
                                "GATT サービスへ接続しています..."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onOpenPairedPicker) {
                            Text("変更")
                        }
                    }
                }

                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "受信端末（再生スマホ）に未接続です",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            modifier = Modifier.weight(1f)
                        )
                        if (hasRegisteredDevices) {
                            TextButton(onClick = onOpenPairedPicker) {
                                Icon(
                                    imageVector = Icons.Default.SwapHoriz,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("接続先選択")
                            }
                        }
                    }

                    if (isLastPairingRemoved) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "両方の端末からペアリングを解除し、新規端末から登録してください。",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    if (!errorMessage.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onOpenGuide,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.BluetoothSearching,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("端末を探す")
                        }
                        if (hasLastMac && !isLastPairingRemoved) {
                            FilledTonalButton(
                                onClick = onReconnectLast,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = if (lastDeviceName.isNotBlank()) {
                                        "再接続: $lastDeviceName"
                                    } else {
                                        "前回端末へ接続"
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
