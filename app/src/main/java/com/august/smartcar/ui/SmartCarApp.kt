package com.august.smartcar.ui

import android.net.Uri
import androidx.compose.animation.AnimatedContent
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.august.smartcar.model.CarLocation
import com.august.smartcar.model.CarTelemetry
import com.august.smartcar.model.ConnectionStatus
import com.august.smartcar.model.SmartCarUiState
import com.august.smartcar.network.SmartCarClient
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Composable
fun SmartCarApp(client: SmartCarClient) {
    val uiState by client.uiState.collectAsState()
    var page by rememberSaveable { mutableIntStateOf(0) }
    var carAddress by rememberSaveable { mutableStateOf("192.168.1.100:8001") }
    var streamUrl by rememberSaveable {
        mutableStateOf("rtmp://liteavapp.qcloud.com/live/liteavdemoplayerstreamid")
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF081019), Color(0xFF0E1722), Color(0xFF101926))
                )
            )
    ) {
        Scaffold(containerColor = Color.Transparent) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                TopBar(uiState)

                PageTabs(page = page, onChange = { page = it })

                AnimatedContent(targetState = page, label = "page") { current ->
                    if (current == 0) {
                        StatusPage(
                            uiState = uiState,
                            carAddress = carAddress,
                            streamUrl = streamUrl,
                            onCarAddressChange = { carAddress = it },
                            onStreamUrlChange = { streamUrl = it },
                            onConnect = { client.connect(carAddress) },
                            onSaveStreamUrl = { client.updateStreamUrl(streamUrl) },
                            onDisconnect = client::disconnect
                        )
                    } else {
                        ControlPage(
                            uiState = uiState,
                            streamUrl = uiState.streamUrl.ifBlank { streamUrl },
                            onModeChange = client::sendMode,
                            onCommand = client::sendControl
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(uiState: SmartCarUiState) {
    val statusColor = when (uiState.connectionStatus) {
        ConnectionStatus.CONNECTED -> Color(0xFF34D399)
        ConnectionStatus.CONNECTING -> Color(0xFFFBBF24)
        ConnectionStatus.ERROR -> Color(0xFFFF7A7A)
        ConnectionStatus.DISCONNECTED -> Color(0xFF94A3B8)
    }

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color(0xFF111A27),
        border = BorderStroke(1.dp, Color(0x1AFFFFFF))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "smartCar",
                    style = MaterialTheme.typography.displaySmall,
                    color = Color(0xFFFFF4D7)
                )
                Text(
                    text = uiState.connectionMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF93A6B9)
                )
            }

            StatusPill(
                label = when (uiState.connectionStatus) {
                    ConnectionStatus.CONNECTED -> "ONLINE"
                    ConnectionStatus.CONNECTING -> "LINKING"
                    ConnectionStatus.ERROR -> "FAULT"
                    ConnectionStatus.DISCONNECTED -> "IDLE"
                },
                accent = statusColor
            )
        }
    }
}

@Composable
private fun PageTabs(page: Int, onChange: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        TabChip(
            title = "状态",
            selected = page == 0,
            onClick = { onChange(0) },
            modifier = Modifier.weight(1f)
        )
        TabChip(
            title = "操作",
            selected = page == 1,
            onClick = { onChange(1) },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun StatusPage(
    uiState: SmartCarUiState,
    carAddress: String,
    streamUrl: String,
    onCarAddressChange: (String) -> Unit,
    onStreamUrlChange: (String) -> Unit,
    onConnect: () -> Unit,
    onSaveStreamUrl: () -> Unit,
    onDisconnect: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF111A27),
            border = BorderStroke(1.dp, Color(0x1AFFFFFF))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "小车连接",
                    color = Color(0xFFFFF4D7),
                    style = MaterialTheme.typography.titleMedium
                )
                CompactInput(
                    value = carAddress,
                    label = "小车地址",
                    onValueChange = onCarAddressChange,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ActionButton(
                        text = "连接",
                        accent = Color(0xFFF0B84B),
                        onClick = onConnect,
                        modifier = Modifier.weight(1f)
                    )
                    ActionButton(
                        text = "断开",
                        accent = Color(0xFF64D2FF),
                        onClick = onDisconnect,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF111A27),
            border = BorderStroke(1.dp, Color(0x1AFFFFFF))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "视频流",
                    color = Color(0xFFFFF4D7),
                    style = MaterialTheme.typography.titleMedium
                )
                CompactInput(
                    value = streamUrl,
                    label = "视频地址",
                    onValueChange = onStreamUrlChange,
                    modifier = Modifier.fillMaxWidth()
                )
                ActionButton(
                    text = "保存并应用",
                    accent = Color(0xFF64D2FF),
                    onClick = onSaveStreamUrl,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        MetricGrid(telemetry = uiState.telemetry)
        LocationCard(
            location = uiState.location,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ControlPage(
    uiState: SmartCarUiState,
    streamUrl: String,
    onModeChange: (String) -> Unit,
    onCommand: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        StreamPlayerCard(
            streamUrl = streamUrl,
            modifier = Modifier.fillMaxWidth()
        )

        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF111A27),
            border = BorderStroke(1.dp, Color(0x1AFFFFFF))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ToggleChip(
                    text = "手动",
                    active = uiState.telemetry.mode == "manual",
                    onClick = { onModeChange("manual") },
                    modifier = Modifier.weight(1f)
                )
                ToggleChip(
                    text = "自动",
                    active = uiState.telemetry.mode == "auto",
                    onClick = { onModeChange("auto") },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        JoystickPad(onCommand = onCommand)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ActionButton(
                text = "STOP",
                accent = Color(0xFFFF7A7A),
                onClick = { onCommand("stop") },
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
                        uiState.lastCommand,
                        color = Color(0xFFFFF4D7),
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamPlayerCard(streamUrl: String, modifier: Modifier = Modifier) {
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
            Text(
                text = "实时画面",
                color = Color(0xFFFFF4D7),
                style = MaterialTheme.typography.titleMedium
            )

            if (streamUrl.isBlank()) {
                EmptyVideoCard(text = "请先在状态页保存视频地址")
            } else {
                val context = LocalContext.current
                var playerState by remember(streamUrl) { mutableIntStateOf(Player.STATE_IDLE) }
                var playerError by remember(streamUrl) { mutableStateOf<String?>(null) }
                val rtspPlayer = remember(streamUrl) {
                    ExoPlayer.Builder(context).build().apply {
                        playWhenReady = true
                        volume = 1f

                        setMediaItem(MediaItem.fromUri(Uri.parse(streamUrl)))
                        prepare()
                        play()
                    }
                }

                // 播放器跟随地址重建，避免切换地址后仍占用旧连接。
                DisposableEffect(rtspPlayer) {
                    val listener = object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) {
                            playerState = state
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            playerError = error.message ?: "播放失败"
                        }
                    }

                    rtspPlayer.addListener(listener)
                    onDispose {
                        rtspPlayer.removeListener(listener)
                        rtspPlayer.release()
                    }
                }

                Box {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f),
                        factory = {
                            PlayerView(it).apply {
                                useController = false
                                player = rtspPlayer
                            }
                        },
                        update = { view ->
                            view.player = rtspPlayer
                        }
                    )

                    val overlayText = when {
                        playerError != null -> playerError
                        playerState == Player.STATE_BUFFERING -> "视频连接中..."
                        playerState == Player.STATE_IDLE -> "准备播放..."
                        else -> null
                    }

                    if (overlayText != null) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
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
private fun JoystickPad(onCommand: (String) -> Unit) {
    var padDiameter by remember { mutableFloatStateOf(0f) }
    var knobOffset by remember { mutableStateOf(Offset.Zero) }
    val radius = if (padDiameter <= 0f) 0f else padDiameter * 0.30f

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
                            knobOffset = clampJoystick(knobOffset + dragAmount, radius)
                            dispatchJoystick(knobOffset, radius, onCommand)
                        },
                        onDragEnd = {
                            knobOffset = Offset.Zero
                            onCommand("stop")
                        },
                        onDragCancel = {
                            knobOffset = Offset.Zero
                            onCommand("stop")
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

private fun dispatchJoystick(offset: Offset, radius: Float, onCommand: (String) -> Unit) {
    if (radius <= 0f) return
    val distance = sqrt(offset.x * offset.x + offset.y * offset.y)
    if (distance < radius * 0.18f) {
        onCommand("stop")
        return
    }

    val angle = atan2(-offset.y, offset.x) * 180f / PI.toFloat()
    val normalized = (angle + 360f) % 360f
    when {
        normalized in 45f..135f -> onCommand("forward")
        normalized in 135f..225f -> onCommand("left")
        normalized in 225f..315f -> onCommand("backward")
        else -> onCommand("right")
    }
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
            InfoRow(
                "小车",
                if (location.valid && location.latitude != null && location.longitude != null) {
                    "${location.latitude}, ${location.longitude}"
                } else {
                    "--"
                }
            )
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
private fun ActionButton(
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

private data class MetricCardData(
    val title: String,
    val value: String,
    val accent: Color
)
