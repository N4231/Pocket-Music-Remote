package com.n4231.bluetoothlemusicremotecontroller.ui.controller.components

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.n4231.bluetoothlemusicremotecontroller.data.model.AudioOutputInfo
import com.n4231.bluetoothlemusicremotecontroller.data.model.PlaybackStateDto
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
fun ArtworkDisplayCard(
    artworkBitmap: Bitmap?,
    isLoading: Boolean,
    progress: Float,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape),
        shape = shape,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            if (artworkBitmap != null) {
                val imageBitmap = remember(artworkBitmap) { artworkBitmap.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "アルバムアートワーク",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (isLoading) {
                ShimmerPlaceholder(progress = progress)
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "No Artwork",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ShimmerPlaceholder(progress: Float) {
    val transition = rememberInfiniteTransition(label = "artwork_shimmer")
    val translateAnim by transition.animateFloat(
        initialValue = 0f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_offset"
    )

    val baseColor = MaterialTheme.colorScheme.surfaceVariant
    val highlightColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)
    val brush = Brush.linearGradient(
        colors = listOf(baseColor, highlightColor, baseColor),
        start = Offset(translateAnim - 300f, translateAnim - 300f),
        end = Offset(translateAnim, translateAnim)
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(brush),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(24.dp)
        ) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (progress > 0f) {
                    "アートワーク受信中 ${(progress * 100).roundToInt()}%"
                } else {
                    "アートワーク受信中..."
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (progress > 0f) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth(0.7f)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackMetadataHeader(
    title: String,
    artist: String,
    album: String,
    modifier: Modifier = Modifier
) {
    val displayTitle = title.ifBlank { "再生中のメディアなし" }
    val displayArtist = artist.ifBlank {
        if (title.isBlank()) "受信端末で音楽アプリを再生すると同期されます" else ""
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = displayTitle,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .basicMarquee()
        )
        if (displayArtist.isNotBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = displayArtist,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .basicMarquee()
            )
        }
        if (album.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = album,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .basicMarquee()
            )
        }
    }
}

@Composable
fun PlaybackSeekBar(
    positionMs: Long,
    durationMs: Long,
    enabled: Boolean,
    onSeekChange: (Long) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasDuration = durationMs > 0L
    val sliderFraction = if (hasDuration) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Slider(
            value = sliderFraction,
            onValueChange = { frac ->
                if (hasDuration) {
                    onSeekChange((frac * durationMs).roundToLong())
                }
            },
            onValueChangeFinished = {
                if (hasDuration) {
                    onSeekFinished()
                }
            },
            enabled = enabled && hasDuration,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatDurationMs(positionMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (hasDuration) formatDurationMs(durationMs) else "--:--",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun TransportAndVolumeControls(
    isPlaying: Boolean,
    isMuted: Boolean,
    shuffleMode: String,
    repeatMode: String,
    receiverDeviceBattery: Int,
    isReceiverCharging: Boolean,
    volume: Int,
    maxVolume: Int,
    enabled: Boolean,
    onMuteToggleClick: () -> Unit,
    onPrevClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onQueueClick: () -> Unit,
    onToggleShuffleClick: () -> Unit,
    onCycleRepeatClick: () -> Unit,
    onVolumeDownClick: () -> Unit,
    onVolumeUpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val safeMax = maxVolume.coerceAtLeast(1)
    val isShuffleOn = shuffleMode == PlaybackStateDto.SHUFFLE_ON
    val isRepeatActive = repeatMode == PlaybackStateDto.REPEAT_ALL ||
        repeatMode == PlaybackStateDto.REPEAT_ONE
    val repeatIcon = if (repeatMode == PlaybackStateDto.REPEAT_ONE) {
        Icons.Default.RepeatOne
    } else {
        Icons.Default.Repeat
    }
    val repeatLabel = when (repeatMode) {
        PlaybackStateDto.REPEAT_ALL -> "全曲"
        PlaybackStateDto.REPEAT_ONE -> "1曲"
        else -> "OFF"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Row 1: Transport Controls ([Mute] [Prev] [64dp Play/Pause] [Next] [Queue/List])
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalIconButton(
                onClick = onMuteToggleClick,
                enabled = enabled,
                colors = if (isMuted && enabled) {
                    IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    )
                } else {
                    IconButtonDefaults.filledTonalIconButtonColors()
                },
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = if (isMuted) {
                        Icons.AutoMirrored.Filled.VolumeOff
                    } else {
                        Icons.AutoMirrored.Filled.VolumeUp
                    },
                    contentDescription = if (isMuted) "ミュート解除" else "ミュート",
                    modifier = Modifier.size(22.dp)
                )
            }

            FilledTonalIconButton(
                onClick = onPrevClick,
                enabled = enabled,
                modifier = Modifier.size(52.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.SkipPrevious,
                    contentDescription = "前の曲",
                    modifier = Modifier.size(28.dp)
                )
            }

            Surface(
                onClick = onPlayPauseClick,
                enabled = enabled,
                modifier = Modifier.size(64.dp),
                shape = CircleShape,
                color = if (enabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                },
                contentColor = if (enabled) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                },
                shadowElevation = if (enabled) 8.dp else 0.dp,
                tonalElevation = 6.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "一時停止" else "再生",
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            FilledTonalIconButton(
                onClick = onNextClick,
                enabled = enabled,
                modifier = Modifier.size(52.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = "次の曲",
                    modifier = Modifier.size(28.dp)
                )
            }

            FilledTonalIconButton(
                onClick = onQueueClick,
                enabled = enabled,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                    contentDescription = "再生リスト・履歴を表示",
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Row 2: [Shuffle][Repeat]  |  Centered Receiver Battery (under Play/Pause)  |  [-] Vol [+]
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left (weight 1f): Shuffle & Repeat Toggle Buttons
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ModeTogglePill(
                        icon = Icons.Default.Shuffle,
                        label = if (isShuffleOn) "ON" else "OFF",
                        contentDescription = "シャッフル切替 (${if (isShuffleOn) "オン" else "オフ"})",
                        isActive = isShuffleOn,
                        enabled = enabled,
                        onClick = onToggleShuffleClick
                    )

                    ModeTogglePill(
                        icon = repeatIcon,
                        label = repeatLabel,
                        contentDescription = "リピート切替 ($repeatLabel)",
                        isActive = isRepeatActive,
                        enabled = enabled,
                        onClick = onCycleRepeatClick
                    )
                }
            }

            // Exact Horizontal Center (directly beneath the 64dp Play/Pause button): Receiver Battery
            ReceiverBatteryCenterBadge(
                batteryPercent = receiverDeviceBattery,
                isCharging = isReceiverCharging,
                enabled = enabled,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            // Right (weight 1f): Compact Numeric Volume Stepper ([-] volume [+])
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterEnd
            ) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 3.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedIconButton(
                            onClick = onVolumeDownClick,
                            enabled = enabled,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Remove,
                                contentDescription = "音量を下げる",
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .widthIn(min = 38.dp)
                                .padding(horizontal = 3.dp)
                        ) {
                            Text(
                                text = "${volume.coerceIn(0, safeMax)}",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = when {
                                    !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                    isMuted -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurface
                                }
                            )
                            Text(
                                text = if (isMuted && enabled) "消音" else "/$safeMax",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isMuted && enabled) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }

                        OutlinedIconButton(
                            onClick = onVolumeUpClick,
                            enabled = enabled,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "音量を上げる",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceiverBatteryCenterBadge(
    batteryPercent: Int,
    isCharging: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val hasValid = enabled && batteryPercent in 0..100
    val isLow = hasValid && batteryPercent <= 20 && !isCharging

    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        isLow -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
        else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        isLow -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(
            width = 1.dp,
            color = if (isLow) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = modifier
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Icon(
                    imageVector = if (isCharging && hasValid) {
                        Icons.Default.BatteryChargingFull
                    } else {
                        Icons.Default.BatteryStd
                    },
                    contentDescription = "受信端末のバッテリー残量",
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = if (hasValid) "$batteryPercent%" else "--%",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1
                )
            }
            Text(
                text = if (isCharging && hasValid) "充電中" else "本体",
                style = MaterialTheme.typography.labelSmall,
                color = contentColor.copy(alpha = 0.8f),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ModeTogglePill(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    isActive: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        isActive -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        isActive -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderStroke = if (isActive && enabled) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        contentColor = contentColor,
        border = borderStroke
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 50.dp)
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium
                ),
                maxLines = 1
            )
        }
    }
}

@Composable
fun AudioOutputCard(
    audioOutput: AudioOutputInfo,
    isConnected: Boolean,
    modifier: Modifier = Modifier
) {
    val (icon, titleText, subtitleText) = when (audioOutput.type) {
        AudioOutputInfo.TYPE_BLUETOOTH -> {
            val suffix = if (audioOutput.addressSuffix.isNotBlank()) {
                " (${audioOutput.addressSuffix})"
            } else {
                ""
            }
            Triple(
                Icons.Default.Bluetooth,
                audioOutput.name.ifBlank { "Bluetooth オーディオ" },
                "Bluetooth オーディオ出力$suffix"
            )
        }
        AudioOutputInfo.TYPE_WIRED -> Triple(
            Icons.Default.Headphones,
            "有線オーディオ / USB DAC",
            audioOutput.name.ifBlank { "3.5mm / 有線ヘッドホン接続" }
        )
        AudioOutputInfo.TYPE_USB -> Triple(
            Icons.Default.Headphones,
            "有線オーディオ / USB DAC",
            audioOutput.name.ifBlank { "USB オーディオ接続" }
        )
        AudioOutputInfo.TYPE_SPEAKER -> Triple(
            Icons.AutoMirrored.Filled.VolumeUp,
            "端末スピーカー",
            "再生端末の内蔵スピーカー"
        )
        else -> Triple(
            Icons.AutoMirrored.Filled.VolumeUp,
            if (isConnected) "出力先を取得中..." else "未接続",
            "再生端末のオーディオ出力経路"
        )
    }

    ElevatedCard(
        modifier = modifier.fillMaxWidth(),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (audioOutput.type == AudioOutputInfo.TYPE_BLUETOOTH) {
                Spacer(modifier = Modifier.width(8.dp))
                val hasBattery = audioOutput.battery in 0..100
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (hasBattery) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (hasBattery) {
                            Icon(
                                imageVector = Icons.Default.BatteryStd,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                        }
                        Text(
                            text = if (hasBattery) "${audioOutput.battery}%" else "取得不可",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (hasBattery) {
                                MaterialTheme.colorScheme.onPrimaryContainer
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

fun formatDurationMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
