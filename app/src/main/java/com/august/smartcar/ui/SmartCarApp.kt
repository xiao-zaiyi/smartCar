package com.august.smartcar.ui

import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.rtmp.RtmpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import com.august.smartcar.R
import com.august.smartcar.initAmapSdk
import com.august.smartcar.MapActivity
import com.august.smartcar.model.CarLocation
import com.august.smartcar.model.CarTelemetry
import com.august.smartcar.model.ConnectionStatus
import com.august.smartcar.model.SmartCarUiState
import com.august.smartcar.network.SmartCarClient
import com.august.smartcar.resolveAmapApiKey
import com.august.smartcar.saveAmapApiKey
import kotlinx.coroutines.delay
import org.json.JSONObject
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Composable
fun SmartCarApp(client: SmartCarClient) {
    val uiState by client.uiState.collectAsState()
    val context = LocalContext.current
    var page by rememberSaveable { mutableIntStateOf(0) }
    var carAddress by rememberSaveable { mutableStateOf("192.168.31.153:8001") }
    var streamUrl by rememberSaveable {
        mutableStateOf("rtmp://192.168.31.153:1935/stream")
    }
    var streamRotation by rememberSaveable { mutableIntStateOf(0) }
    var amapApiKey by rememberSaveable { mutableStateOf(resolveAmapApiKey(context)) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF04090F), Color(0xFF0A1220), Color(0xFF121C2A))
                )
            )
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                BottomTabBar(
                    page = page,
                    onChangePage = { page = it },
                    onOpenMap = {
                        context.startActivity(Intent(context, MapActivity::class.java))
                    }
                )
            }
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    TopBar(
                        uiState = uiState,
                        page = page
                    )

                    when (page) {
                        0 -> ControlPage(
                            uiState = uiState,
                            streamUrl = uiState.streamUrl.ifBlank { streamUrl },
                            streamRotation = streamRotation,
                            onModeChange = client::sendMode,
                            onBuzzerChange = client::sendBuzzer,
                            onCommand = { client.sendControl(it.toPayload()) },
                            onConnect = { client.connect(carAddress) },
                            onDisconnect = client::disconnect
                        )

                        1 -> MonitorPage(
                            uiState = uiState,
                            onConnect = { client.connect(carAddress) },
                            onDisconnect = client::disconnect
                        )

                        else -> Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp),
                            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                            color = Color(0xCC0F1824),
                            border = BorderStroke(1.dp, Color(0x14FFFFFF))
                        ) {
                            SettingsPanel(
                                uiState = uiState,
                                carAddress = carAddress,
                                streamUrl = streamUrl,
                                streamRotation = streamRotation,
                                amapApiKey = amapApiKey,
                                onCarAddressChange = { carAddress = it },
                                onStreamUrlChange = { streamUrl = it },
                                onStreamRotationChange = { streamRotation = it },
                                onAmapApiKeyChange = { amapApiKey = it },
                                onSaveStreamUrl = { client.updateStreamUrl(streamUrl) },
                                onSaveAmapApiKey = {
                                    saveAmapApiKey(context, amapApiKey)
                                    initAmapSdk(context, amapApiKey)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(
    uiState: SmartCarUiState,
    page: Int
) {
    val statusColor = when (uiState.connectionStatus) {
        ConnectionStatus.CONNECTED -> Color(0xFF34D399)
        ConnectionStatus.CONNECTING -> Color(0xFFFBBF24)
        ConnectionStatus.ERROR -> Color(0xFFFF7A7A)
        ConnectionStatus.DISCONNECTED -> Color(0xFF94A3B8)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(statusColor, CircleShape)
                )
                Text(
                    text = when (uiState.connectionStatus) {
                        ConnectionStatus.CONNECTED -> "ONLINE"
                        ConnectionStatus.CONNECTING -> "LINKING"
                        ConnectionStatus.ERROR -> "FAULT"
                        ConnectionStatus.DISCONNECTED -> "IDLE"
                    },
                    color = statusColor,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = when (page) {
                        0 -> "操控"
                        1 -> "监测"
                        else -> "设置"
                    },
                    color = Color(0xDDEAF1FF),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Text(
            text = uiState.connectionMessage,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xB3EAF1FF)
        )
    }
}

@Composable
private fun BottomTabBar(
    page: Int,
    onChangePage: (Int) -> Unit,
    onOpenMap: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        color = Color(0xD9091119),
        border = BorderStroke(1.dp, Color(0x10FFFFFF))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TabChip(
                title = "操控",
                selected = page == 0,
                onClick = { onChangePage(0) },
                modifier = Modifier.weight(1f)
            )
            TabChip(
                title = "监测",
                selected = page == 1,
                onClick = { onChangePage(1) },
                modifier = Modifier.weight(1f)
            )
            TabChip(
                title = "设置",
                selected = page == 2,
                onClick = { onChangePage(2) },
                modifier = Modifier.weight(1f)
            )
            TabChip(
                title = "地图",
                selected = false,
                onClick = onOpenMap,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SettingsPanel(
    uiState: SmartCarUiState,
    carAddress: String,
    streamUrl: String,
    streamRotation: Int,
    amapApiKey: String,
    onCarAddressChange: (String) -> Unit,
    onStreamUrlChange: (String) -> Unit,
    onStreamRotationChange: (Int) -> Unit,
    onAmapApiKeyChange: (String) -> Unit,
    onSaveStreamUrl: () -> Unit,
    onSaveAmapApiKey: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "设置",
                color = Color(0xFFFFF4D7),
                style = MaterialTheme.typography.titleLarge
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CompactInput(
                value = carAddress,
                label = "小车地址",
                onValueChange = onCarAddressChange,
                modifier = Modifier.fillMaxWidth()
            )
            CompactInput(
                value = streamUrl,
                label = "视频地址",
                onValueChange = onStreamUrlChange,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "画面方向",
                color = Color(0xFF93A6B9),
                style = MaterialTheme.typography.bodySmall
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(0, 180).forEach { rotation ->
                    TinyToggleChip(
                        text = if (rotation == 0) "正常" else "倒置",
                        active = streamRotation == rotation,
                        onClick = { onStreamRotationChange(rotation) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            CompactInput(
                value = amapApiKey,
                label = "高德 Key",
                onValueChange = onAmapApiKeyChange,
                modifier = Modifier.fillMaxWidth()
            )
            ActionButton(
                text = "保存视频地址",
                accent = Color(0xFFF0B84B),
                onClick = onSaveStreamUrl,
                modifier = Modifier.fillMaxWidth()
            )
            ActionButton(
                text = "保存高德 Key",
                accent = Color(0xFF64D2FF),
                onClick = onSaveAmapApiKey,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ControlPage(
    uiState: SmartCarUiState,
    streamUrl: String,
    streamRotation: Int,
    onModeChange: (String) -> Unit,
    onBuzzerChange: (Boolean) -> Unit,
    onCommand: (ControlCommand) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    Column(
        modifier = Modifier.padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        QuickStatusPanel(
            uiState = uiState,
            onConnect = onConnect,
            onDisconnect = onDisconnect
        )

        StreamPlayerCard(
            streamUrl = streamUrl,
            rotationDegrees = streamRotation,
            modifier = Modifier.fillMaxWidth()
        )

        ControlToolbar(
            uiState = uiState,
            onModeChange = onModeChange,
            onBuzzerChange = onBuzzerChange
        )

        JoystickPad(onCommand = onCommand)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ActionButton(
                text = "STOP",
                accent = Color(0xFFFF7A7A),
                onClick = { onCommand(ControlCommand(action = "stop")) },
                modifier = Modifier.weight(1f)
            )
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(20.dp),
                color = Color(0xFF111A27),
                border = BorderStroke(1.dp, Color(0x1AFFFFFF))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        "最后动作",
                        color = Color(0xFF93A6B9),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "${uiState.lastCommand} / PWM ${uiState.telemetry.pwm}",
                        color = Color(0xFFFFF4D7),
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun MonitorPage(
    uiState: SmartCarUiState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    Column(
        modifier = Modifier.padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        QuickStatusPanel(
            uiState = uiState,
            onConnect = onConnect,
            onDisconnect = onDisconnect
        )

        SafetyPanel(
            uiState = uiState,
            modifier = Modifier.fillMaxWidth()
        )

        MetricGrid(telemetry = uiState.telemetry)

        LocationCard(
            location = uiState.location,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ControlToolbar(
    uiState: SmartCarUiState,
    onModeChange: (String) -> Unit,
    onBuzzerChange: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color(0xFF111A27),
        border = BorderStroke(1.dp, Color(0x1AFFFFFF))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "驾驶模式",
                    color = Color(0xFF93A6B9),
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TinyToggleChip(
                        text = "手动",
                        active = uiState.telemetry.mode == "manual",
                        onClick = { onModeChange("manual") }
                    )
                    TinyToggleChip(
                        text = "自动",
                        active = uiState.telemetry.mode == "auto",
                        onClick = { onModeChange("auto") }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "蜂鸣器",
                    color = Color(0xFF93A6B9),
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TinyToggleChip(
                        text = "关",
                        active = !uiState.telemetry.buzzerOn,
                        onClick = { onBuzzerChange(false) }
                    )
                    TinyToggleChip(
                        text = "开",
                        active = uiState.telemetry.buzzerOn,
                        onClick = { onBuzzerChange(true) }
                    )
                }
            }

            if (uiState.telemetry.buzzerOn) {
                Text(
                    text = "蜂鸣器当前保持开启，除非你手动关闭。",
                    color = Color(0xFFF0B84B),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun QuickStatusPanel(
    uiState: SmartCarUiState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF111A27),
        border = BorderStroke(1.dp, Color(0x1AFFFFFF))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "主控台",
                    color = Color(0xFFFFF4D7),
                    style = MaterialTheme.typography.titleLarge
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MiniActionChip(text = "连接", onClick = onConnect)
                    MiniActionChip(text = "断开", onClick = onDisconnect)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CompactMetric(
                    title = "距离",
                    value = uiState.telemetry.distanceCm?.let { "${it}cm" } ?: "--",
                    modifier = Modifier.weight(1f)
                )
                CompactMetric(
                    title = "动作",
                    value = uiState.telemetry.motion,
                    modifier = Modifier.weight(1f)
                )
                CompactMetric(
                    title = "PWM",
                    value = uiState.telemetry.pwm.toString(),
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun SafetyPanel(
    uiState: SmartCarUiState,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF111A27),
        border = BorderStroke(1.dp, Color(0x1AFFFFFF))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "安全状态",
                color = Color(0xFFFFF4D7),
                style = MaterialTheme.typography.titleMedium
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SafetyChip(
                    title = "气体",
                    active = uiState.telemetry.gasWarning,
                    activeText = "告警",
                    idleText = "正常",
                    modifier = Modifier.weight(1f)
                )
                SafetyChip(
                    title = "蜂鸣器",
                    active = uiState.telemetry.buzzerOn,
                    activeText = "开启",
                    idleText = "静音",
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SafetyChip(
                    title = "左红外",
                    active = uiState.telemetry.irLeftBlocked,
                    activeText = "遮挡",
                    idleText = "通畅",
                    modifier = Modifier.weight(1f)
                )
                SafetyChip(
                    title = "右红外",
                    active = uiState.telemetry.irRightBlocked,
                    activeText = "遮挡",
                    idleText = "通畅",
                    modifier = Modifier.weight(1f)
                )
                SafetyChip(
                    title = "定位",
                    active = uiState.location.valid,
                    activeText = "有效",
                    idleText = "无效",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun StreamPlayerCard(
    streamUrl: String,
    rotationDegrees: Int,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    val normalizedRotation = ((rotationDegrees % 360) + 360) % 360
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF111A27),
        border = BorderStroke(1.dp, Color(0x1AFFFFFF))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "实时画面",
                    color = Color(0xFFFFF4D7),
                    style = MaterialTheme.typography.titleMedium
                )
                MiniActionChip(
                    text = if (expanded) "收起" else "展开",
                    onClick = { expanded = !expanded }
                )
            }

            if (!expanded) {
                CompactMetric(
                    title = "视频流",
                    value = if (streamUrl.isBlank()) "未配置" else "已配置",
                    modifier = Modifier.fillMaxWidth()
                )
                return@Column
            }

            if (streamUrl.isBlank()) {
                EmptyVideoCard(text = "请先在设置里保存视频地址")
            } else {
                val context = LocalContext.current
                val streamUri = remember(streamUrl) { Uri.parse(streamUrl) }
                var playerState by remember(streamUrl) { mutableIntStateOf(Player.STATE_IDLE) }
                var playerError by remember(streamUrl) { mutableStateOf<String?>(null) }
                var isPlaying by remember(streamUrl) { mutableStateOf(true) }
                var playbackStopped by remember(streamUrl) { mutableStateOf(false) }
                val streamPlayer = remember(streamUrl) {
                    runCatching {
                        val mediaItem = MediaItem.fromUri(streamUri)
                        val mediaSource = when (streamUri.scheme?.lowercase()) {
                            "rtmp" -> ProgressiveMediaSource.Factory(RtmpDataSource.Factory())
                                .createMediaSource(mediaItem)
                            "rtsp" -> RtspMediaSource.Factory()
                                .setForceUseRtpTcp(true)
                                .createMediaSource(mediaItem)
                            else -> throw IllegalArgumentException("不支持的视频协议: ${streamUri.scheme}")
                        }

                        ExoPlayer.Builder(context).build().apply {
                            playWhenReady = true
                            volume = 1f
                            setMediaSource(mediaSource)
                            prepare()
                            play()
                        }
                    }.getOrElse { error ->
                        playerError = error.message ?: "播放初始化失败"
                        null
                    }
                }

                // 播放器跟随地址重建，避免切换地址后仍占用旧连接。
                DisposableEffect(streamPlayer) {
                    if (streamPlayer == null) {
                        onDispose { }
                    } else {
                    val listener = object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) {
                            playerState = state
                        }

                        override fun onIsPlayingChanged(playing: Boolean) {
                            isPlaying = playing
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            playerError = error.message ?: "播放失败"
                        }
                    }

                        streamPlayer.addListener(listener)
                        onDispose {
                            streamPlayer.removeListener(listener)
                            streamPlayer.release()
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TinyToggleChip(
                        text = if (isPlaying) "暂停" else "播放",
                        active = isPlaying,
                        onClick = {
                            if (isPlaying) {
                                streamPlayer?.pause()
                            } else {
                                if (playbackStopped || playerState == Player.STATE_IDLE) {
                                    streamPlayer?.prepare()
                                    playbackStopped = false
                                }
                                playerError = null
                                streamPlayer?.play()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                Box {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f),
                        factory = {
                            LayoutInflater.from(it)
                                .inflate(R.layout.view_stream_player, null, false)
                                .apply {
                                    findViewById<PlayerView>(R.id.streamPlayerView).apply {
                                        useController = false
                                        player = streamPlayer
                                        rotation = normalizedRotation.toFloat()
                                    }
                                }
                        },
                        update = { view ->
                            view.findViewById<PlayerView>(R.id.streamPlayerView).apply {
                                useController = false
                                player = streamPlayer
                                rotation = normalizedRotation.toFloat()
                            }
                        },
                    )

                    val overlayText = when {
                        streamPlayer == null -> playerError ?: "不支持的视频协议"
                        playerError != null -> playerError
                        playerState == Player.STATE_BUFFERING -> "视频连接中..."
                        playerState == Player.STATE_IDLE -> "准备播放..."
                        else -> null
                    }

                    if (overlayText != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color(0x66000000)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = overlayText,
                                color = Color(0xFFFFF4D7),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyVideoCard(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .background(Color(0xFF0B111B), RoundedCornerShape(18.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = Color(0xFF93A6B9),
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun JoystickPad(onCommand: (ControlCommand) -> Unit) {
    var padDiameter by remember { mutableFloatStateOf(0f) }
    var knobOffset by remember { mutableStateOf(Offset.Zero) }
    var pendingCommand by remember { mutableStateOf(ControlCommand(action = "stop")) }
    val radius = if (padDiameter <= 0f) 0f else padDiameter * 0.30f

    LaunchedEffect(Unit) {
        var lastSent = ControlCommand(action = "idle")
        while (true) {
            delay(40)
            val next = pendingCommand.quantized()
            if (next != lastSent) {
                onCommand(next)
                lastSent = next
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(30.dp),
        color = Color(0xFF111A27),
        border = BorderStroke(1.dp, Color(0x1AFFFFFF))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .padding(18.dp)
                .onSizeChanged { padDiameter = min(it.width, it.height).toFloat() }
                .pointerInput(radius) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val nextOffset = clampJoystick(knobOffset + dragAmount, radius)
                            knobOffset = nextOffset
                            pendingCommand = buildJoystickCommand(nextOffset, radius)
                        },
                        onDragEnd = {
                            knobOffset = Offset.Zero
                            pendingCommand = ControlCommand(action = "stop")
                        },
                        onDragCancel = {
                            knobOffset = Offset.Zero
                            pendingCommand = ControlCommand(action = "stop")
                        }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(1.dp, Color(0x1EFFFFFF), CircleShape)
                    .background(
                        Brush.radialGradient(
                            listOf(Color(0xFF182538), Color(0xFF0F1722))
                        ),
                        CircleShape
                    )
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val line = Color(0x16FFFFFF)
                drawCircle(line, style = Stroke(width = 2f))
                drawLine(
                    line,
                    Offset(size.width / 2f, 0f),
                    Offset(size.width / 2f, size.height),
                    2f
                )
                drawLine(
                    line,
                    Offset(0f, size.height / 2f),
                    Offset(size.width, size.height / 2f),
                    2f
                )
                drawCircle(Color(0x22F0B84B), radius = size.minDimension * 0.18f)
            }

            Box(
                modifier = Modifier
                    .size(92.dp)
                    .offset { IntOffset(knobOffset.x.roundToInt(), knobOffset.y.roundToInt()) }
                    .background(
                        Brush.linearGradient(listOf(Color(0xFFF0B84B), Color(0xFFFFD36A))),
                        CircleShape
                    )
                    .border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape)
            )
        }
    }
}

private fun buildJoystickCommand(offset: Offset, radius: Float): ControlCommand {
    if (radius <= 0f) return ControlCommand(action = "stop")
    val distance = sqrt(offset.x * offset.x + offset.y * offset.y)
    if (distance < radius * 0.18f) {
        return ControlCommand(action = "stop")
    }

    val normalizedX = (offset.x / radius).coerceIn(-1f, 1f)
    val normalizedY = (-offset.y / radius).coerceIn(-1f, 1f)
    val action = when {
        normalizedY >= 0.35f && kotlin.math.abs(normalizedY) >= kotlin.math.abs(normalizedX) -> "forward"
        normalizedY <= -0.35f && kotlin.math.abs(normalizedY) >= kotlin.math.abs(normalizedX) -> "backward"
        normalizedX <= -0.35f -> "left"
        normalizedX >= 0.35f -> "right"
        else -> "stop"
    }

    val strength = (distance / radius).coerceIn(0f, 1f)
    val pwm = (strength * 100f).roundToInt().coerceIn(0, 100)

    return ControlCommand(
        action = action,
        pwm = pwm
    )
}

private fun clampJoystick(offset: Offset, radius: Float): Offset {
    if (radius <= 0f) return Offset.Zero
    val distance = sqrt(offset.x * offset.x + offset.y * offset.y)
    if (distance <= radius) return offset
    val scale = radius / distance
    return Offset(offset.x * scale, offset.y * scale)
}

@Composable
private fun MetricGrid(telemetry: CarTelemetry) {
    val cards = listOf(
        MetricCardData("距离", telemetry.distanceCm?.let { "${it}cm" } ?: "--", Color(0xFF64D2FF)),
        MetricCardData(
            "温度",
            telemetry.temperatureC?.let { "${it}°C" } ?: "--",
            Color(0xFFF0B84B)),
        MetricCardData("湿度", telemetry.humidityPct?.let { "${it}%" } ?: "--", Color(0xFF8BFFB0)),
        MetricCardData(
            "气体",
            if (telemetry.gasWarning) "告警" else "安全",
            if (telemetry.gasWarning) Color(0xFFFF7A7A) else Color(0xFF8BFFB0)
        )
    )

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricCard(cards[0], Modifier.weight(1f))
            MetricCard(cards[1], Modifier.weight(1f))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricCard(cards[2], Modifier.weight(1f))
            MetricCard(cards[3], Modifier.weight(1f))
        }
    }
}

@Composable
private fun LocationCard(location: CarLocation, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF111A27),
        border = BorderStroke(1.dp, Color(0x1AFFFFFF))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("定位", color = Color(0xFFFFF4D7), style = MaterialTheme.typography.titleMedium)
            InfoRow("手机", "高德")
            InfoRow("来源", location.source)
            InfoRow("状态", if (location.valid) "已定位" else "未定位")
            InfoRow("经纬度", location.toCoordinateText())
            InfoRow("海拔", location.altitudeM.toAltitudeText())
            InfoRow("卫星数", location.satellites?.toString() ?: "--")
            InfoRow("速度", location.speedMps.toSpeedText())
            InfoRow("航向", location.headingDeg.toHeadingText())
        }
    }
}

@Composable
private fun MetricCard(item: MetricCardData, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = Color(0xFF111A27),
        border = BorderStroke(1.dp, Color(0x1AFFFFFF))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(item.accent, CircleShape)
            )
            Text(item.title, color = Color(0xFF93A6B9), style = MaterialTheme.typography.bodySmall)
            Text(
                item.value,
                color = Color(0xFFFFF4D7),
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}

@Composable
internal fun ActionButton(
    text: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = accent,
            contentColor = Color(0xFF111111)
        )
    ) {
        Text(text = text, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CompactInput(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(18.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color(0xFF162233),
            unfocusedContainerColor = Color(0xFF162233),
            focusedTextColor = Color(0xFFFFF4D7),
            unfocusedTextColor = Color(0xFFFFF4D7),
            focusedIndicatorColor = Color(0xFFF0B84B),
            unfocusedIndicatorColor = Color(0x1FFFFFFF),
            focusedLabelColor = Color(0xFFF0B84B),
            unfocusedLabelColor = Color(0xFF7E93A8),
            cursorColor = Color(0xFFF0B84B)
        )
    )
}

@Composable
private fun TabChip(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(18.dp),
        color = if (selected) Color(0xFFF0B84B) else Color(0xFF162233),
        border = BorderStroke(1.dp, if (selected) Color(0xFFF0B84B) else Color(0x1AFFFFFF))
    ) {
        Box(
            modifier = Modifier.padding(vertical = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = title,
                color = if (selected) Color(0xFF111111) else Color(0xFFFFF4D7),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ToggleChip(
    text: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(18.dp),
        color = if (active) Color(0xFFF0B84B) else Color(0xFF162233),
        border = BorderStroke(1.dp, if (active) Color(0xFFF0B84B) else Color(0x1AFFFFFF))
    ) {
        Box(modifier = Modifier.padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            Text(
                text = text,
                color = if (active) Color(0xFF111111) else Color(0xFFFFF4D7),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun MiniActionChip(
    text: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF162233),
        border = BorderStroke(1.dp, Color(0x1AFFFFFF))
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            color = Color(0xFFFFF4D7),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun TinyToggleChip(
    text: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(14.dp),
        color = if (active) Color(0xFFF0B84B) else Color(0xFF162233),
        border = BorderStroke(1.dp, if (active) Color(0xFFF0B84B) else Color(0x1AFFFFFF))
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = text,
                color = if (active) Color(0xFF111111) else Color(0xFFFFF4D7),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun CompactMetric(
    title: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF162233),
        border = BorderStroke(1.dp, Color(0x12FFFFFF))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                color = Color(0xFF7E93A8),
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = value,
                color = Color(0xFFFFF4D7),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun SafetyChip(
    title: String,
    active: Boolean,
    activeText: String,
    idleText: String,
    modifier: Modifier = Modifier
) {
    val accent = if (active) Color(0xFFFF7A7A) else Color(0xFF8BFFB0)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF162233),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(accent, CircleShape)
                )
                Text(
                    text = title,
                    color = Color(0xFF93A6B9),
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Text(
                text = if (active) activeText else idleText,
                color = Color(0xFFFFF4D7),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun StatusPill(label: String, accent: Color) {
    Surface(
        shape = RoundedCornerShape(100),
        color = accent.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.38f))
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            color = accent,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = Color(0xFF93A6B9), style = MaterialTheme.typography.bodySmall)
        Spacer(modifier = Modifier.width(12.dp))
        Text(value, color = Color(0xFFFFF4D7), style = MaterialTheme.typography.bodyMedium)
    }
}

private fun CarLocation.toCoordinateText(): String {
    if (!valid) return "--"
    val lat = latitude ?: return "--"
    val lng = longitude ?: return "--"
    return String.format(java.util.Locale.getDefault(), "%.6f, %.6f", lat, lng)
}

private fun Double?.toAltitudeText(): String {
    return this?.let { String.format(java.util.Locale.getDefault(), "%.1f m", it) } ?: "--"
}

private fun Double?.toSpeedText(): String {
    return this?.let { String.format(java.util.Locale.getDefault(), "%.2f m/s", it) } ?: "--"
}

private fun Double?.toHeadingText(): String {
    return this?.let { String.format(java.util.Locale.getDefault(), "%.1f°", it) } ?: "--"
}

private data class MetricCardData(
    val title: String,
    val value: String,
    val accent: Color
)

private data class ControlCommand(
    val action: String,
    val pwm: Int? = null
)

private fun ControlCommand.quantized(): ControlCommand {
    return copy(
        pwm = pwm?.coerceIn(0, 100)
    )
}

private fun ControlCommand.toPayload(): JSONObject {
    val payload = JSONObject().put("action", action)
    pwm?.let { payload.put("pwm", it) }
    return payload
}
