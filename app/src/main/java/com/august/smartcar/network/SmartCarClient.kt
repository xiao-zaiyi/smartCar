package com.august.smartcar.network

import com.august.smartcar.SmartCarSnapshotStore
import com.august.smartcar.SmartCarApplication
import com.august.smartcar.model.CarLocation
import com.august.smartcar.model.CarTelemetry
import com.august.smartcar.model.ConnectionStatus
import com.august.smartcar.model.NavigationState
import com.august.smartcar.model.SmartCarUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

class SmartCarClient {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendMutex = Mutex()

    private val _uiState = MutableStateFlow(SmartCarUiState())
    val uiState: StateFlow<SmartCarUiState> = _uiState.asStateFlow()

    private var socket: Socket? = null
    private var writer: BufferedWriter? = null
    private var connectionJob: Job? = null
    private var heartbeatJob: Job? = null

    fun connect(carAddress: String) {
        val endpoint = parseEndpoint(carAddress)
        if (endpoint == null) {
            _uiState.update {
                it.copy(
                    connectionStatus = ConnectionStatus.ERROR,
                    connectionMessage = "请输入小车地址，例如 192.168.1.100:8001"
                )
            }
            return
        }

        disconnect()
        connectionJob = scope.launch {
            runConnection(endpoint.first, endpoint.second)
        }
    }

    fun updateStreamUrl(streamUrl: String) {
        _uiState.update {
            it.copy(
                streamUrl = streamUrl.trim(),
                recentLogs = prependLog(it.recentLogs, "RTSP 地址已更新")
            )
        }
    }

    fun disconnect() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        connectionJob?.cancel()
        connectionJob = null
        closeTransport()
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.DISCONNECTED,
                connectionMessage = "已断开连接"
            )
        }
    }

    fun sendControl(data: JSONObject) {
        val action = data.optString("action", "stop")
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            _uiState.update {
                it.copy(
                    recentLogs = prependLog(it.recentLogs, "未连接，忽略动作: $action")
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                lastCommand = action
            )
        }
        sendMessage(
            type = "control",
            data = data
        )
    }

    fun sendMode(mode: String) {
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            _uiState.update {
                it.copy(
                    recentLogs = prependLog(it.recentLogs, "未连接，忽略模式切换: $mode")
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                telemetry = it.telemetry.copy(mode = mode),
                recentLogs = prependLog(it.recentLogs, "切换模式: $mode")
            )
        }
        sendMessage(
            type = "mode",
            data = JSONObject().put("mode", mode)
        )
    }

    fun sendBuzzer(enabled: Boolean) {
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) return

        _uiState.update {
            it.copy(
                telemetry = it.telemetry.copy(buzzerOn = enabled)
            )
        }

        sendMessage(
            type = "buzzer",
            data = JSONObject().put("enabled", enabled)
        )
    }

    fun sendNavigationTarget(latitude: Double, longitude: Double) {
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            _uiState.update {
                it.copy(
                    recentLogs = prependLog(it.recentLogs, "未连接，忽略导航目标")
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                navigation = it.navigation.copy(
                    active = true,
                    status = "pending",
                    message = "已发送导航目标",
                    targetLatitude = latitude,
                    targetLongitude = longitude
                ),
                recentLogs = prependLog(
                    it.recentLogs,
                    "发送导航目标: %.6f, %.6f".format(latitude, longitude)
                )
            )
        }

        sendMessage(
            type = "navigate_to",
            data = JSONObject()
                .put("latitude", latitude)
                .put("longitude", longitude)
        )
    }

    fun cancelNavigation() {
        if (_uiState.value.connectionStatus != ConnectionStatus.CONNECTED) {
            _uiState.update {
                it.copy(
                    navigation = it.navigation.copy(
                        active = false,
                        status = "cancelled",
                        message = "导航已取消"
                    ),
                    recentLogs = prependLog(it.recentLogs, "未连接，本地取消导航状态")
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                navigation = it.navigation.copy(
                    active = false,
                    status = "cancelled",
                    message = "已发送取消导航"
                ),
                recentLogs = prependLog(it.recentLogs, "发送取消导航")
            )
        }

        sendMessage(
            type = "cancel_navigation",
            data = JSONObject()
        )
    }

    fun close() {
        disconnect()
    }

    private fun parseEndpoint(value: String): Pair<String, Int>? {
        val clean = value.trim()
        if (clean.isEmpty()) return null

        val parts = clean.split(":")
        if (parts.size != 2) return null

        val host = parts[0].trim()
        val port = parts[1].trim().toIntOrNull() ?: return null
        if (host.isEmpty() || port <= 0) return null
        return host to port
    }

    private suspend fun runConnection(host: String, port: Int) {
        _uiState.update {
            it.copy(
                connectionStatus = ConnectionStatus.CONNECTING,
                connectionMessage = "正在连接 $host:$port"
            )
        }

        try {
            val activeSocket = Socket()
            activeSocket.connect(InetSocketAddress(host, port), 4000)
            socket = activeSocket
            writer = BufferedWriter(OutputStreamWriter(activeSocket.getOutputStream(), Charsets.UTF_8))

            val reader = BufferedReader(InputStreamReader(activeSocket.getInputStream(), Charsets.UTF_8))

            _uiState.update {
                it.copy(
                    connectionStatus = ConnectionStatus.CONNECTED,
                    connectionMessage = "小车在线"
                )
            }

            heartbeatJob = scope.launch {
                while (true) {
                    sendMessage(
                        type = "heartbeat",
                        data = JSONObject().put("client", "android")
                    )
                    delay(1000)
                }
            }

            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                handleIncoming(line)
            }

            _uiState.update {
                it.copy(
                    connectionStatus = ConnectionStatus.DISCONNECTED,
                    connectionMessage = "连接已关闭"
                )
            }
        } catch (error: Exception) {
            _uiState.update {
                it.copy(
                    connectionStatus = ConnectionStatus.ERROR,
                    connectionMessage = error.message ?: "连接失败",
                    recentLogs = prependLog(it.recentLogs, "连接失败: ${error.message ?: "unknown"}")
                )
            }
        } finally {
            heartbeatJob?.cancel()
            heartbeatJob = null
            closeTransport()
        }
    }

    private fun sendMessage(type: String, data: JSONObject) {
        scope.launch {
            val payload = JSONObject()
                .put("type", type)
                .put("timestamp", System.currentTimeMillis())
                .put("data", data)

            sendMutex.withLock {
                val activeWriter = writer ?: return@withLock
                try {
                    activeWriter.write(payload.toString())
                    activeWriter.write("\n")
                    activeWriter.flush()
                } catch (_: Exception) {
                    _uiState.update {
                        it.copy(
                            connectionStatus = ConnectionStatus.ERROR,
                            connectionMessage = "消息发送失败"
                        )
                    }
                }
            }
        }
    }

    private fun handleIncoming(rawMessage: String) {
        val json = JSONObject(rawMessage)
        val type = json.optString("type")
        val data = json.optJSONObject("data") ?: JSONObject()

        when (type) {
            "hello" -> {
                _uiState.update {
                    it.copy(
                        connectionMessage = data.optString("message", "小车已响应"),
                        recentLogs = prependLog(it.recentLogs, "收到欢迎消息")
                    )
                }
            }

            "telemetry" -> {
                _uiState.update {
                    it.copy(
                        telemetry = CarTelemetry(
                            mode = data.optString("mode", it.telemetry.mode),
                            motion = data.optString("motion", it.telemetry.motion),
                            pwm = data.optInt("pwm", it.telemetry.pwm),
                            buzzerOn = data.optBoolean("buzzer_on", it.telemetry.buzzerOn),
                            distanceCm = data.optNumberOrNull("distance_cm")?.toFloat(),
                            irLeftBlocked = data.optBoolean("ir_left_blocked", false),
                            irRightBlocked = data.optBoolean("ir_right_blocked", false),
                            gasWarning = data.optBoolean("gas_warning", false),
                            temperatureC = data.optNumberOrNull("temperature_c")?.toFloat(),
                            humidityPct = data.optNumberOrNull("humidity_pct")?.toFloat()
                        ),
                        lastUpdatedAt = System.currentTimeMillis()
                    )
                }
            }

            "location" -> {
                _uiState.update {
                    val location = CarLocation(
                            source = data.optString("source", "ATK1218-BD"),
                            valid = data.optBoolean("valid", false),
                            latitude = data.optNumberOrNull("latitude"),
                            longitude = data.optNumberOrNull("longitude"),
                            altitudeM = data.optNumberOrNull("altitude_m"),
                            speedMps = data.optNumberOrNull("speed_mps"),
                            headingDeg = data.optNumberOrNull("heading_deg"),
                            satellites = data.optIntOrNull("satellites")
                        )
                    SmartCarSnapshotStore.saveLocation(SmartCarApplication.instance, location)
                    it.copy(
                        location = location,
                        lastUpdatedAt = System.currentTimeMillis()
                    )
                }
            }

            "navigation" -> {
                _uiState.update {
                    it.copy(
                        navigation = NavigationState(
                            active = data.optBoolean("active", false),
                            status = data.optString("status", "idle"),
                            message = data.optString("message", "导航状态未知"),
                            targetLatitude = data.optNumberOrNull("target_latitude"),
                            targetLongitude = data.optNumberOrNull("target_longitude"),
                            distanceM = data.optNumberOrNull("distance_m"),
                            bearingDeg = data.optNumberOrNull("bearing_deg")
                        ),
                        lastUpdatedAt = System.currentTimeMillis()
                    )
                }
            }

            "ack" -> {
                _uiState.update {
                    it.copy(
                        recentLogs = prependLog(
                            it.recentLogs,
                            "小车确认: ${data.optString("received_type", "unknown")}"
                        )
                    )
                }
            }

            "error" -> {
                _uiState.update {
                    it.copy(
                        connectionStatus = ConnectionStatus.ERROR,
                        connectionMessage = data.optString("message", "小车返回错误"),
                        recentLogs = prependLog(it.recentLogs, "错误: ${data.optString("message", "unknown")}")
                    )
                }
            }
        }
    }

    private fun closeTransport() {
        try {
            writer?.close()
        } catch (_: Exception) {
        }
        writer = null

        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    private fun prependLog(existing: List<String>, next: String): List<String> {
        return listOf(next) + existing.take(5)
    }
}

private fun JSONObject.optNumberOrNull(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    return optDouble(key)
}

private fun JSONObject.optIntOrNull(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return optInt(key)
}
