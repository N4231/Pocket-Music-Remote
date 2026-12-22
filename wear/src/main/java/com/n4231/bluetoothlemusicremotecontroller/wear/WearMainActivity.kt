package com.n4231.bluetoothlemusicremotecontroller.wear

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AnimatedPage
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.CardDefaults
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.HorizontalPageIndicator
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListHeaderDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.PagerScaffoldDefaults
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import kotlinx.coroutines.delay
import kotlin.math.abs

class WearMainActivity : ComponentActivity() {

    private lateinit var syncClient: WearSyncClient

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        syncClient = WearSyncClient(applicationContext)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                1001
            )
        }

        setContent {
            MaterialTheme {
                val uiState by syncClient.uiState.collectAsStateWithLifecycle()
                PocketTuneWearApp(
                    uiState = uiState,
                    onRefreshState = syncClient::loadCachedDataAndRequestFreshState,
                    onForceRefresh = syncClient::requestForceRefresh,
                    onSwitchPhoneToController = syncClient::requestSwitchPhoneToController,
                    onPrev = syncClient::sendPrev,
                    onPlayPause = syncClient::sendPlayPause,
                    onNext = syncClient::sendNext,
                    onVolumeUp = syncClient::sendVolumeUp,
                    onVolumeDown = syncClient::sendVolumeDown,
                    onToggleShuffle = syncClient::sendToggleShuffle,
                    onCycleRepeat = syncClient::sendCycleRepeat
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncClient.start()
    }

    override fun onPause() {
        syncClient.stop()
        super.onPause()
    }

    override fun onDestroy() {
        syncClient.release()
        super.onDestroy()
    }
}

@Composable
private fun PocketTuneWearApp(
    uiState: WearWatchUiState,
    onRefreshState: () -> Unit,
    onForceRefresh: () -> Unit,
    onSwitchPhoneToController: () -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit
) {
    AppScaffold {
        when {
            !uiState.hasReceivedPhoneState -> {
                WaitingPhoneScreen(
                    isPhoneReachable = uiState.isPhoneReachable,
                    onRetry = onRefreshState
                )
            }

            uiState.payload.role.equals("RECEIVER", ignoreCase = true) -> {
                SwitchToControllerPromptScreen(
                    isSwitching = uiState.isSwitchingRole,
                    onSwitchClick = onSwitchPhoneToController
                )
            }

            else -> {
                WearRemotePager(
                    payload = uiState.payload,
                    artworkBitmap = uiState.artworkBitmap,
                    onPrev = onPrev,
                    onPlayPause = onPlayPause,
                    onNext = onNext,
                    onVolumeUp = onVolumeUp,
                    onVolumeDown = onVolumeDown,
                    onToggleShuffle = onToggleShuffle,
                    onCycleRepeat = onCycleRepeat,
                    onForceRefresh = onForceRefresh
                )
            }
        }
    }
}

@Composable
private fun WaitingPhoneScreen(
    isPhoneReachable: Boolean,
    onRetry: () -> Unit
) {
    ScreenScaffold {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = if (isPhoneReachable) {
                    "スマホと同期中..."
                } else {
                    "スマホのアプリに\n接続できません"
                },
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(10.dp))
            FilledTonalButton(
                onClick = onRetry,
                icon = {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null
                    )
                }
            ) {
                Text("再確認")
            }
        }
    }
}

@Composable
private fun SwitchToControllerPromptScreen(
    isSwitching: Boolean,
    onSwitchClick: () -> Unit
) {
    ScreenScaffold {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "スマホが受信モードです。\nリモコンモードにしてください。",
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = onSwitchClick,
                enabled = !isSwitching,
                icon = {
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = null
                    )
                }
            ) {
                Text(if (isSwitching) "切替中..." else "リモコンモードに変更")
            }
        }
    }
}

@Composable
private fun WearRemotePager(
    payload: WearRemoteStatePayload,
    artworkBitmap: Bitmap?,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onForceRefresh: () -> Unit
) {
    val pagerState = rememberPagerState { 2 }

    HorizontalPagerScaffold(
        pagerState = pagerState,
        pageIndicator = { HorizontalPageIndicator(pagerState = pagerState) }
    ) {
        HorizontalPager(
            state = pagerState,
            flingBehavior = PagerScaffoldDefaults.snapWithSpringFlingBehavior(state = pagerState)
        ) { page ->
            AnimatedPage(pageIndex = page, pagerState = pagerState) {
                if (page == 0) {
                    WearPlaybackControlPage(
                        payload = payload,
                        artworkBitmap = artworkBitmap,
                        isCurrentPage = (pagerState.currentPage == 0),
                        onPrev = onPrev,
                        onPlayPause = onPlayPause,
                        onNext = onNext,
                        onVolumeUp = onVolumeUp,
                        onVolumeDown = onVolumeDown
                    )
                } else {
                    WearSettingsAndOutputPage(
                        payload = payload,
                        onToggleShuffle = onToggleShuffle,
                        onCycleRepeat = onCycleRepeat,
                        onForceRefresh = onForceRefresh
                    )
                }
            }
        }
    }
}

@Composable
private fun WearPlaybackControlPage(
    payload: WearRemoteStatePayload,
    artworkBitmap: Bitmap?,
    isCurrentPage: Boolean,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    var accumulatedRotary by remember { mutableFloatStateOf(0f) }
    var showVolumeHud by remember { mutableStateOf(false) }

    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage) {
            focusRequester.requestFocus()
        }
    }

    LaunchedEffect(showVolumeHud, payload.volume) {
        if (showVolumeHud) {
            delay(1800L)
            showVolumeHud = false
        }
    }

    ScreenScaffold {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onRotaryScrollEvent { event ->
                    accumulatedRotary += event.verticalScrollPixels
                    val threshold = 48f
                    if (abs(accumulatedRotary) >= threshold) {
                        if (accumulatedRotary > 0f) {
                            onVolumeUp()
                        } else {
                            onVolumeDown()
                        }
                        accumulatedRotary = 0f
                        showVolumeHud = true
                    }
                    true
                }
                .focusRequester(focusRequester)
                .focusable()
        ) {
            // Full-bleed Album Artwork Background + Legibility Scrim
            if (artworkBitmap != null) {
                val img = remember(artworkBitmap) { artworkBitmap.asImageBitmap() }
                Image(
                    bitmap = img,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.65f),
                                Color.Black.copy(alpha = 0.50f),
                                Color.Black.copy(alpha = 0.78f)
                            )
                        )
                    )
            )

            // Main Transport Controls
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 10.dp)
                ) {
                    Text(
                        text = payload.title.ifBlank { "再生中の曲なし" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    if (payload.artist.isNotBlank()) {
                        Text(
                            text = payload.artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                    if (payload.album.isNotBlank()) {
                        Text(
                            text = payload.album,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                // Prev / Play-Pause / Next Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalIconButton(
                        onClick = onPrev,
                        modifier = Modifier.size(IconButtonDefaults.SmallButtonSize)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = "前の曲"
                        )
                    }

                    FilledIconButton(
                        onClick = onPlayPause,
                        modifier = Modifier.size(IconButtonDefaults.LargeButtonSize)
                    ) {
                        Icon(
                            imageVector = if (payload.isPlaying) {
                                Icons.Default.Pause
                            } else {
                                Icons.Default.PlayArrow
                            },
                            contentDescription = if (payload.isPlaying) "一時停止" else "再生",
                            modifier = Modifier.size(30.dp)
                        )
                    }

                    FilledTonalIconButton(
                        onClick = onNext,
                        modifier = Modifier.size(IconButtonDefaults.SmallButtonSize)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "次の曲"
                        )
                    }
                }

                // Bottom Volume / Connection Status Indicator
                Text(
                    text = "音量 ${payload.volume}/${payload.maxVolume.coerceAtLeast(1)} • ベゼル操作",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Live Rotary Volume HUD Pill
            AnimatedVisibility(
                visible = showVolumeHud,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .background(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(14.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "音量 ${payload.volume} / ${payload.maxVolume.coerceAtLeast(1)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun WearSettingsAndOutputPage(
    payload: WearRemoteStatePayload,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onForceRefresh: () -> Unit
) {
    val columnState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()

    val isShuffleOn = payload.shuffleMode == "on"
    val repeatIcon = if (payload.repeatMode == "one") Icons.Default.RepeatOne else Icons.Default.Repeat
    val repeatLabel = when (payload.repeatMode) {
        "all" -> "全曲リピート"
        "one" -> "1曲リピート"
        else -> "リピート OFF"
    }

    val (outputIcon, outputTitle, outputSub) = when (payload.audioOutputType) {
        "bluetooth" -> {
            val bat = if (payload.audioOutputBattery in 0..100) {
                "バッテリー ${payload.audioOutputBattery}%"
            } else {
                "Bluetooth 出力"
            }
            Triple(Icons.Default.Bluetooth, payload.audioOutputName.ifBlank { "Bluetooth" }, bat)
        }
        "wired", "usb" -> Triple(
            Icons.Default.Headphones,
            payload.audioOutputName.ifBlank { "有線 / USB DAC" },
            "有線オーディオ"
        )
        "speaker" -> Triple(
            Icons.AutoMirrored.Filled.VolumeUp,
            "端末スピーカー",
            "再生端末スピーカー"
        )
        else -> Triple(
            Icons.AutoMirrored.Filled.VolumeUp,
            "未接続 / 未取得",
            "再生デバイス"
        )
    }

    ScreenScaffold(scrollState = columnState) { contentPadding ->
        TransformingLazyColumn(
            state = columnState,
            contentPadding = contentPadding
        ) {
            item {
                ListHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text(text = "再生設定・出力先")
                }
            }

            item {
                if (isShuffleOn) {
                    Button(
                        onClick = onToggleShuffle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = {
                            Icon(imageVector = Icons.Default.Shuffle, contentDescription = null)
                        },
                        secondaryLabel = { Text("ON") }
                    ) {
                        Text("シャッフル", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    FilledTonalButton(
                        onClick = onToggleShuffle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = {
                            Icon(imageVector = Icons.Default.Shuffle, contentDescription = null)
                        },
                        secondaryLabel = { Text("OFF") }
                    ) {
                        Text("シャッフル", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            item {
                if (payload.repeatMode != "off") {
                    Button(
                        onClick = onCycleRepeat,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = {
                            Icon(imageVector = repeatIcon, contentDescription = null)
                        }
                    ) {
                        Text(repeatLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    FilledTonalButton(
                        onClick = onCycleRepeat,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = {
                            Icon(imageVector = repeatIcon, contentDescription = null)
                        }
                    ) {
                        Text(repeatLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            item {
                FilledTonalButton(
                    onClick = onForceRefresh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = {
                        Icon(imageVector = Icons.Default.Refresh, contentDescription = null)
                    }
                ) {
                    Text("情報の再取得", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            item {
                Card(
                    onClick = {},
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = outputIcon,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = outputTitle,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = outputSub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
