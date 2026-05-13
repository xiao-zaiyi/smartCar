package com.august.smartcar.model

enum class ConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class CarTelemetry(
    val mode: String = "manual",
    val motion: String = "stop",
    val pwm: Int = 0,
    val buzzerOn: Boolean = false,
    val distanceCm: Float? = null,
    val irLeftBlocked: Boolean = false,
    val irRightBlocked: Boolean = false,
    val gasWarning: Boolean = false,
    val temperatureC: Float? = null,
    val humidityPct: Float? = null,
    val sensorDataSource: String = "mock"
)

data class CarLocation(
    val source: String = "ATK1218-BD",
    val valid: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitudeM: Double? = null,
    val speedMps: Double? = null,
    val headingDeg: Double? = null,
    val satellites: Int? = null
)

data class SmartCarUiState(
    val connectionStatus: ConnectionStatus = ConnectionStatus.DISCONNECTED,
    val connectionMessage: String = "等待连接",
    val telemetry: CarTelemetry = CarTelemetry(),
    val location: CarLocation = CarLocation(),
    val streamUrl: String = "",
    val lastCommand: String = "stop",
    val lastUpdatedAt: Long? = null,
    val recentLogs: List<String> = emptyList()
)
