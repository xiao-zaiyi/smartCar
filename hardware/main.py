import json
import logging
import os
import random
import socket
import threading
import time
from dataclasses import dataclass, field
from typing import Optional

try:
    import RPi.GPIO as GPIO
    GPIO_AVAILABLE = True
except ImportError:
    GPIO_AVAILABLE = False

    class _MockGPIO:
        BCM = "BCM"
        OUT = "OUT"
        IN = "IN"
        LOW = 0
        HIGH = 1
        PUD_UP = "PUD_UP"

        @staticmethod
        def setwarnings(flag):
            return None

        @staticmethod
        def setmode(mode):
            return None

        @staticmethod
        def setup(pin, mode, pull_up_down=None):
            return None

        @staticmethod
        def output(pin, value):
            return None

        @staticmethod
        def input(pin):
            return _MockGPIO.HIGH

        @staticmethod
        def cleanup():
            return None

    GPIO = _MockGPIO()

try:
    import serial
except ImportError:
    serial = None

try:
    import Adafruit_DHT
except ImportError:
    Adafruit_DHT = None


logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(message)s",
)


HOST = "0.0.0.0"
CONTROL_PORT = 8001
TELEMETRY_INTERVAL = 0.5
SENSOR_INTERVAL = 0.1
HEARTBEAT_TIMEOUT = 3.0
SAFE_DISTANCE_CM = 20.0
GPS_BAUDRATE = 9600
GPS_PORTS = ("/dev/serial0", "/dev/ttyAMA0", "/dev/ttyS0", "/dev/ttyUSB0")
DHT_PIN = 4
DHT_SENSOR_TYPE = os.environ.get("DHT_SENSOR_TYPE", "DHT11").upper()
DHT_INTERVAL = 2.0


# 电机驱动
IN1, IN2 = 17, 27
IN3, IN4 = 22, 23

# 传感器
TRIG, ECHO = 5, 6
IR_LEFT, IR_RIGHT = 13, 19
BUZZER = 26
MQ_SENSOR = 21


@dataclass
class CarState:
    mode: str = "manual"
    motion: str = "stop"
    sensor_data_source: str = "mock"
    pwm: int = 0
    buzzer_on: bool = False
    buzzer_manual_override: bool = False
    buzzer_manual_state: bool = False
    distance_cm: Optional[float] = None
    ir_left_blocked: bool = False
    ir_right_blocked: bool = False
    gas_warning: bool = False
    temperature_c: Optional[float] = None
    humidity_pct: Optional[float] = None
    last_heartbeat: float = 0.0
    location: dict = field(
        default_factory=lambda: {
            "source": "ATK1218-BD",
            "valid": False,
            "latitude": None,
            "longitude": None,
            "altitude_m": None,
            "speed_mps": None,
            "heading_deg": None,
            "satellites": None,
        }
    )


class SmartCarController:
    def __init__(self) -> None:
        self.state = CarState()
        self._lock = threading.RLock()
        self._stop_event = threading.Event()
        self._client_socket: Optional[socket.socket] = None
        self._client_lock = threading.Lock()
        self._gps_lock = threading.Lock()
        self._gps_handle = None
        self._dht_sensor = self._resolve_dht_sensor()

        self._setup_gpio()
        self._set_sensor_data_source(self.state.sensor_data_source)

    def _is_mock_source(self) -> bool:
        with self._lock:
            return self.state.sensor_data_source == "mock"

    def _resolve_dht_sensor(self):
        # 通过环境变量切换 DHT11 / DHT22，默认按 DHT11 处理
        if Adafruit_DHT is None:
            return None
        if DHT_SENSOR_TYPE == "DHT11":
            return Adafruit_DHT.DHT11
        return Adafruit_DHT.DHT22

    def _setup_gpio(self) -> None:
        # GPIO 统一使用 BCM 编码，避免和物理针脚混淆
        GPIO.setwarnings(False)
        GPIO.setmode(GPIO.BCM)

        for pin in (IN1, IN2, IN3, IN4, TRIG, BUZZER):
            GPIO.setup(pin, GPIO.OUT)
            GPIO.output(pin, GPIO.LOW)

        GPIO.setup(ECHO, GPIO.IN)
        GPIO.setup(IR_LEFT, GPIO.IN, pull_up_down=GPIO.PUD_UP)
        GPIO.setup(IR_RIGHT, GPIO.IN, pull_up_down=GPIO.PUD_UP)
        GPIO.setup(MQ_SENSOR, GPIO.IN, pull_up_down=GPIO.PUD_UP)

        self.stop()

    def start(self) -> None:
        if not GPIO_AVAILABLE:
            logging.warning("RPi.GPIO not installed, running in development-safe mode")
        if self._dht_sensor is None:
            logging.warning("DHT sensor disabled: Adafruit_DHT not installed")
        else:
            logging.info("DHT sensor enabled on GPIO %s (%s)", DHT_PIN, DHT_SENSOR_TYPE)

        threads = [
            threading.Thread(target=self._control_server_loop, daemon=True),
            threading.Thread(target=self._sensor_loop, daemon=True),
            threading.Thread(target=self._dht_loop, daemon=True),
            threading.Thread(target=self._telemetry_loop, daemon=True),
            threading.Thread(target=self._gps_loop, daemon=True),
        ]

        for thread in threads:
            thread.start()

        logging.info("smartCar controller started")

        try:
            while not self._stop_event.is_set():
                time.sleep(1.0)
        except KeyboardInterrupt:
            logging.info("shutdown requested")
        finally:
            self.shutdown()

    def shutdown(self) -> None:
        self._stop_event.set()
        self.stop()
        self._close_client()
        self._close_gps()
        GPIO.cleanup()
        logging.info("GPIO cleaned up")

    def _sleep_interruptible(self, seconds: float) -> None:
        # 分段睡眠，保证退出时可以尽快打断线程
        deadline = time.monotonic() + seconds
        while not self._stop_event.is_set() and time.monotonic() < deadline:
            time.sleep(0.02)

    def move_forward(self) -> None:
        GPIO.output(IN1, GPIO.HIGH)
        GPIO.output(IN2, GPIO.LOW)
        GPIO.output(IN3, GPIO.HIGH)
        GPIO.output(IN4, GPIO.LOW)
        with self._lock:
            self.state.motion = "forward"

    def move_backward(self) -> None:
        GPIO.output(IN1, GPIO.LOW)
        GPIO.output(IN2, GPIO.HIGH)
        GPIO.output(IN3, GPIO.LOW)
        GPIO.output(IN4, GPIO.HIGH)
        with self._lock:
            self.state.motion = "backward"

    def turn_left(self) -> None:
        GPIO.output(IN1, GPIO.LOW)
        GPIO.output(IN2, GPIO.HIGH)
        GPIO.output(IN3, GPIO.HIGH)
        GPIO.output(IN4, GPIO.LOW)
        with self._lock:
            self.state.motion = "left"

    def turn_right(self) -> None:
        GPIO.output(IN1, GPIO.HIGH)
        GPIO.output(IN2, GPIO.LOW)
        GPIO.output(IN3, GPIO.LOW)
        GPIO.output(IN4, GPIO.HIGH)
        with self._lock:
            self.state.motion = "right"

    def stop(self) -> None:
        GPIO.output(IN1, GPIO.LOW)
        GPIO.output(IN2, GPIO.LOW)
        GPIO.output(IN3, GPIO.LOW)
        GPIO.output(IN4, GPIO.LOW)
        with self._lock:
            self.state.motion = "stop"

    def buzzer_on(self) -> None:
        GPIO.output(BUZZER, GPIO.HIGH)
        with self._lock:
            self.state.buzzer_on = True

    def buzzer_off(self) -> None:
        GPIO.output(BUZZER, GPIO.LOW)
        with self._lock:
            self.state.buzzer_on = False

    def _apply_buzzer_state(self, auto_requested: bool) -> None:
        # 蜂鸣器支持两种来源：
        # 1. App 手动开关，优先级最高，用户切换后保持不变
        # 2. 自动安全策略，在未手动接管时根据传感器状态决定
        with self._lock:
            manual_override = self.state.buzzer_manual_override
            manual_state = self.state.buzzer_manual_state

        target_enabled = manual_state if manual_override else auto_requested
        if target_enabled:
            self.buzzer_on()
        else:
            self.buzzer_off()

    def _read_distance(self) -> Optional[float]:
        # HC-SR04 通过拉高 TRIG 触发一次测距，再根据回波时长换算距离
        GPIO.output(TRIG, GPIO.LOW)
        self._sleep_interruptible(0.0002)

        GPIO.output(TRIG, GPIO.HIGH)
        self._sleep_interruptible(0.00001)
        GPIO.output(TRIG, GPIO.LOW)

        timeout = time.monotonic() + 0.03
        while GPIO.input(ECHO) == 0:
            if time.monotonic() > timeout:
                return None

        start_time = time.monotonic()
        timeout = start_time + 0.03
        while GPIO.input(ECHO) == 1:
            if time.monotonic() > timeout:
                break

        end_time = time.monotonic()
        distance = (end_time - start_time) * 34300 / 2
        return round(distance, 1)

    def _read_inputs(self) -> None:
        if self._is_mock_source():
            self._apply_mock_sensor_data()
            return

        distance = self._read_distance()
        ir_left_blocked = GPIO.input(IR_LEFT) == GPIO.LOW
        ir_right_blocked = GPIO.input(IR_RIGHT) == GPIO.LOW
        gas_warning = GPIO.input(MQ_SENSOR) == GPIO.LOW

        with self._lock:
            self.state.distance_cm = distance
            self.state.ir_left_blocked = ir_left_blocked
            self.state.ir_right_blocked = ir_right_blocked
            self.state.gas_warning = gas_warning

    def _apply_mock_sensor_data(self) -> None:
        # Mock 数据保持小幅波动，便于前端联调，同时不要跳变得太夸张。
        now = time.time()
        distance = round(35 + 12 * random.uniform(-1.0, 1.0), 1)
        temperature = round(25 + 3 * random.uniform(-1.0, 1.0), 1)
        humidity = round(58 + 8 * random.uniform(-1.0, 1.0), 1)
        left_blocked = int(now) % 9 == 0
        right_blocked = int(now + 3) % 11 == 0
        gas_warning = int(now) % 23 == 0

        with self._lock:
            self.state.distance_cm = max(distance, 8.0)
            self.state.ir_left_blocked = left_blocked
            self.state.ir_right_blocked = right_blocked
            self.state.gas_warning = gas_warning
            self.state.temperature_c = temperature
            self.state.humidity_pct = humidity

    def _read_temperature_humidity(self) -> None:
        # DHT 读取频率不能太高，所以独立线程每隔几秒采样一次
        if self._is_mock_source():
            return
        if self._dht_sensor is None:
            return

        humidity, temperature = Adafruit_DHT.read_retry(self._dht_sensor, DHT_PIN)
        if humidity is None or temperature is None:
            return

        with self._lock:
            self.state.temperature_c = round(float(temperature), 1)
            self.state.humidity_pct = round(float(humidity), 1)

    def _apply_manual_action(self, action: str) -> None:
        if action == "forward":
            self.move_forward()
        elif action == "backward":
            self.move_backward()
        elif action == "left":
            self.turn_left()
        elif action == "right":
            self.turn_right()
        else:
            self.stop()

    def _update_control_state(self, payload: dict) -> None:
        # 当前控制协议只保留方向和 PWM，方便树莓派端直接映射到电机控制。
        with self._lock:
            self.state.pwm = max(0, min(100, self._safe_int(payload.get("pwm")) or 0))

    def _apply_auto_logic(self) -> None:
        # 自动模式优先级：
        # 1. 气体报警直接停机并鸣笛
        # 2. 正前方过近先后退，再随机转向
        # 3. 左右红外触发时做方向修正
        with self._lock:
            gas_warning = self.state.gas_warning
            distance = self.state.distance_cm
            left_blocked = self.state.ir_left_blocked
            right_blocked = self.state.ir_right_blocked

        if gas_warning:
            self.stop()
            self._apply_buzzer_state(auto_requested=True)
            return

        self._apply_buzzer_state(auto_requested=False)

        if distance is not None and distance < SAFE_DISTANCE_CM:
            self.stop()
            self._apply_buzzer_state(auto_requested=True)
            self._sleep_interruptible(0.15)
            self._apply_buzzer_state(auto_requested=False)
            self.move_backward()
            self._sleep_interruptible(0.2)
            self.stop()
            if random.choice((True, False)):
                self.turn_left()
            else:
                self.turn_right()
            self._sleep_interruptible(0.2)
            self.stop()
            return

        if left_blocked and right_blocked:
            self.move_backward()
            self._sleep_interruptible(0.2)
            self.stop()
            return

        if left_blocked:
            self.turn_right()
            self._sleep_interruptible(0.1)
            return

        if right_blocked:
            self.turn_left()
            self._sleep_interruptible(0.1)
            return

        self.move_forward()

    def _sensor_loop(self) -> None:
        while not self._stop_event.is_set():
            self._read_inputs()

            with self._lock:
                mode = self.state.mode
                gas_warning = self.state.gas_warning
                last_heartbeat = self.state.last_heartbeat

            if last_heartbeat and time.monotonic() - last_heartbeat > HEARTBEAT_TIMEOUT:
                # 超过心跳超时时间，认为上位机已掉线，必须停车
                logging.warning("heartbeat timeout, stopping car")
                self.stop()
                with self._lock:
                    self.state.mode = "manual"
                self._sleep_interruptible(0.05)
                continue

            if gas_warning:
                self.stop()

            self._apply_buzzer_state(auto_requested=gas_warning)

            if mode == "auto" and not gas_warning:
                self._apply_auto_logic()

            self._sleep_interruptible(SENSOR_INTERVAL)

    def _dht_loop(self) -> None:
        while not self._stop_event.is_set():
            self._read_temperature_humidity()
            self._sleep_interruptible(DHT_INTERVAL)

    def _telemetry_loop(self) -> None:
        while not self._stop_event.is_set():
            self._update_mock_location()
            # 状态和定位分两类上报，App 侧更容易分别消费
            self._send_json(
                {
                    "type": "telemetry",
                    "timestamp": int(time.time()),
                    "data": self._snapshot_telemetry(),
                }
            )
            self._send_json(
                {
                    "type": "location",
                    "timestamp": int(time.time()),
                    "data": self._snapshot_location(),
                }
            )
            self._sleep_interruptible(TELEMETRY_INTERVAL)

    def _update_mock_location(self) -> None:
        if not self._is_mock_source():
            return

        # Mock 小车沿小范围矩形轨迹缓慢移动，方便地图页直观看到位置变化
        now = time.time()
        phase = int(now / TELEMETRY_INTERVAL) % 40
        base_lat = 31.230416
        base_lng = 121.473701
        step = 0.00003

        if phase < 10:
            lat = base_lat
            lng = base_lng + step * phase
            heading = 90.0
        elif phase < 20:
            lat = base_lat + step * (phase - 10)
            lng = base_lng + step * 10
            heading = 0.0
        elif phase < 30:
            lat = base_lat + step * 10
            lng = base_lng + step * (30 - phase)
            heading = 270.0
        else:
            lat = base_lat + step * (40 - phase)
            lng = base_lng
            heading = 180.0

        with self._lock:
            self.state.location.update(
                {
                    "source": "MOCK",
                    "valid": True,
                    "latitude": round(lat, 6),
                    "longitude": round(lng, 6),
                    "altitude_m": 12.5,
                    "speed_mps": 0.6,
                    "heading_deg": heading,
                    "satellites": 10,
                }
            )

    def _snapshot_telemetry(self) -> dict:
        with self._lock:
            return {
                "mode": self.state.mode,
                "motion": self.state.motion,
                "pwm": self.state.pwm,
                "buzzer_on": self.state.buzzer_on,
                "sensor_data_source": self.state.sensor_data_source,
                "distance_cm": self.state.distance_cm,
                "ir_left_blocked": self.state.ir_left_blocked,
                "ir_right_blocked": self.state.ir_right_blocked,
                "gas_warning": self.state.gas_warning,
                "temperature_c": self.state.temperature_c,
                "humidity_pct": self.state.humidity_pct,
            }

    def _snapshot_location(self) -> dict:
        with self._lock:
            return dict(self.state.location)

    def _set_mode(self, mode: str) -> None:
        if mode not in ("manual", "auto"):
            return

        with self._lock:
            self.state.mode = mode

        self.stop()
        logging.info("mode changed to %s", mode)

    def _set_sensor_data_source(self, source: str) -> None:
        normalized = source.strip().lower()
        if normalized not in ("mock", "real"):
            return

        with self._lock:
            self.state.sensor_data_source = normalized
            if normalized == "mock":
                self.state.location.update(
                    {
                        "source": "MOCK",
                        "valid": True,
                        "latitude": 31.230416,
                        "longitude": 121.473701,
                        "altitude_m": 12.5,
                        "speed_mps": 0.0,
                        "heading_deg": 90.0,
                        "satellites": 10,
                    }
                )
            else:
                self.state.location.update(
                    {
                        "source": "ATK1218-BD",
                        "valid": False,
                        "latitude": None,
                        "longitude": None,
                        "altitude_m": None,
                        "speed_mps": None,
                        "heading_deg": None,
                        "satellites": None,
                    }
                )

        logging.info("sensor data source changed to %s", normalized)

    def _set_buzzer(self, enabled: bool) -> None:
        with self._lock:
            self.state.buzzer_manual_override = True
            self.state.buzzer_manual_state = enabled

        self._apply_buzzer_state(auto_requested=False)
        logging.info("buzzer changed to %s", enabled)

    def _log_incoming_message(self, message: dict) -> None:
        msg_type = str(message.get("type", "unknown"))
        payload = message.get("data") or {}

        # 联调阶段统一打印安卓端下发的数据，便于观察摇杆、模式和配置切换是否到位。
        logging.info("android -> pi raw: %s", json.dumps(message, ensure_ascii=False))

        if msg_type == "control":
            logging.info(
                "control action=%s pwm=%s",
                payload.get("action", "stop"),
                payload.get("pwm"),
            )
        elif msg_type == "buzzer":
            logging.info("buzzer enabled=%s", payload.get("enabled", False))
        elif msg_type == "mode":
            logging.info("mode change requested: %s", payload.get("mode", "manual"))
        elif msg_type == "config":
            logging.info(
                "config sensor_data_source=%s",
                payload.get("sensor_data_source", "mock"),
            )
        elif msg_type == "heartbeat":
            pass
            # logging.info("heartbeat client=%s", payload.get("client", "unknown"))

    def _handle_message(self, message: dict) -> None:
        # 只处理三类核心消息：控制、模式、心跳
        msg_type = message.get("type")
        payload = message.get("data") or {}
        self._log_incoming_message(message)

        if msg_type == "control":
            action = str(payload.get("action", "stop"))
            self._update_control_state(payload)
            with self._lock:
                self.state.last_heartbeat = time.monotonic()
            if self.state.mode == "manual" or action == "stop":
                self._apply_manual_action(action)
        elif msg_type == "buzzer":
            self._set_buzzer(bool(payload.get("enabled", False)))
        elif msg_type == "mode":
            self._set_mode(str(payload.get("mode", "manual")))
        elif msg_type == "config":
            self._set_sensor_data_source(str(payload.get("sensor_data_source", "mock")))
        elif msg_type == "heartbeat":
            with self._lock:
                self.state.last_heartbeat = time.monotonic()
        else:
            logging.warning("unknown message type: %s", msg_type)

    def _control_server_loop(self) -> None:
        # 这里使用 TCP 长连接 + 换行 JSON，便于调试和后续替换为 WebSocket
        server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        server.bind((HOST, CONTROL_PORT))
        server.listen(1)
        server.settimeout(1.0)
        logging.info("control server listening on %s:%s", HOST, CONTROL_PORT)

        try:
            while not self._stop_event.is_set():
                try:
                    conn, addr = server.accept()
                except socket.timeout:
                    continue

                logging.info("client connected: %s:%s", *addr)
                self._set_client(conn)
                with self._lock:
                    self.state.last_heartbeat = time.monotonic()
                conn.settimeout(1.0)
                buffer = ""

                try:
                    self._send_json(
                        {
                            "type": "hello",
                            "timestamp": int(time.time()),
                            "data": {
                                "message": "smartCar ready",
                                "mode": self.state.mode,
                            },
                        }
                    )

                    while not self._stop_event.is_set():
                        try:
                            data = conn.recv(4096)
                        except socket.timeout:
                            continue

                        if not data:
                            break

                        buffer += data.decode("utf-8", errors="ignore")
                        # 兼容粘包：按换行拆分完整 JSON 消息
                        while "\n" in buffer:
                            line, buffer = buffer.split("\n", 1)
                            line = line.strip()
                            if not line:
                                continue
                            try:
                                message = json.loads(line)
                            except json.JSONDecodeError:
                                self._send_json(
                                    {
                                        "type": "error",
                                        "timestamp": int(time.time()),
                                        "data": {"message": "invalid json"},
                                    }
                                )
                                continue

                            self._handle_message(message)
                            self._send_json(
                                {
                                    "type": "ack",
                                    "timestamp": int(time.time()),
                                    "data": {"received_type": message.get("type")},
                                }
                            )
                finally:
                    self._close_client()
        finally:
            server.close()

    def _set_client(self, conn: socket.socket) -> None:
        with self._client_lock:
            self._close_client_locked()
            self._client_socket = conn

    def _close_client(self) -> None:
        with self._client_lock:
            self._close_client_locked()

    def _close_client_locked(self) -> None:
        if self._client_socket is not None:
            try:
                self._client_socket.close()
            except OSError:
                pass
            self._client_socket = None
        self.stop()

    def _send_json(self, payload: dict) -> None:
        # 每条消息以换行结尾，客户端按行读取即可
        data = (json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8")
        with self._client_lock:
            if self._client_socket is None:
                return
            try:
                self._client_socket.sendall(data)
            except OSError:
                self._close_client_locked()

    def _open_gps_port(self):
        # 按常见串口名逐个尝试，避免不同系统下端口名不一致
        if serial is None:
            return None

        for port in GPS_PORTS:
            try:
                handle = serial.Serial(port, GPS_BAUDRATE, timeout=1)
                logging.info("gps port opened: %s", port)
                return handle
            except Exception:
                continue
        return None

    def _close_gps(self) -> None:
        with self._gps_lock:
            if self._gps_handle is not None:
                try:
                    self._gps_handle.close()
                except Exception:
                    pass
                self._gps_handle = None

    def _gps_loop(self) -> None:
        if serial is None:
            logging.warning("pyserial not installed, GPS disabled")
            return

        while not self._stop_event.is_set():
            if self._is_mock_source():
                self._sleep_interruptible(1.0)
                continue

            handle = self._open_gps_port()
            if handle is None:
                self._sleep_interruptible(2.0)
                continue

            with self._gps_lock:
                self._gps_handle = handle

            try:
                while not self._stop_event.is_set():
                    raw = handle.readline().decode("utf-8", errors="ignore").strip()
                    if not raw.startswith("$"):
                        continue

                    # 只解析常见的 RMC/GGA 语句，先保证稳定可用
                    location = self._parse_nmea(raw)
                    if location is None:
                        continue

                    with self._lock:
                        self.state.location.update(location)
            except Exception as exc:
                logging.warning("gps loop error: %s", exc)
            finally:
                with self._gps_lock:
                    if self._gps_handle is handle:
                        self._gps_handle = None
                try:
                    handle.close()
                except Exception:
                    pass

    def _parse_nmea(self, sentence: str) -> Optional[dict]:
        # 北斗模块通常输出 NMEA 语句，优先解析 RMC 和 GGA
        parts = sentence.split(",")
        if len(parts) < 6:
            return None

        msg_type = parts[0]

        if msg_type.endswith("RMC"):
            # RMC 含有效标志、经纬度、速度和航向，适合做主定位字段
            valid = len(parts) > 2 and parts[2] == "A"
            lat = self._nmea_to_decimal(parts[3], parts[4])
            lon = self._nmea_to_decimal(parts[5], parts[6] if len(parts) > 6 else "")
            speed = self._safe_float(parts[7]) if len(parts) > 7 else None
            heading = self._safe_float(parts[8]) if len(parts) > 8 else None
            if lat is None or lon is None:
                return None
            return {
                "valid": valid,
                "latitude": lat,
                "longitude": lon,
                "speed_mps": None if speed is None else round(speed * 0.514444, 3),
                "heading_deg": heading,
            }

        if msg_type.endswith("GGA"):
            # GGA 含定位质量、经纬度、海拔和卫星数，适合作补充字段
            fix_quality = parts[6] if len(parts) > 6 else "0"
            valid = fix_quality not in ("0", "")
            lat = self._nmea_to_decimal(parts[2], parts[3] if len(parts) > 3 else "")
            lon = self._nmea_to_decimal(parts[4], parts[5] if len(parts) > 5 else "")
            if lat is None or lon is None:
                return None
            return {
                "valid": valid,
                "latitude": lat,
                "longitude": lon,
                "altitude_m": self._safe_float(parts[9]) if len(parts) > 9 else None,
                "satellites": self._safe_int(parts[7]) if len(parts) > 7 else None,
            }

        return None

    @staticmethod
    def _nmea_to_decimal(raw_value: str, hemisphere: str) -> Optional[float]:
        if not raw_value or not hemisphere:
            return None

        try:
            value = float(raw_value)
        except ValueError:
            return None

        degrees = int(value // 100)
        minutes = value - degrees * 100
        decimal = degrees + minutes / 60.0
        if hemisphere in ("S", "W"):
            decimal = -decimal
        return round(decimal, 6)

    @staticmethod
    def _safe_float(value: str) -> Optional[float]:
        try:
            return float(value)
        except (TypeError, ValueError):
            return None

    @staticmethod
    def _safe_int(value: str) -> Optional[int]:
        try:
            return int(value)
        except (TypeError, ValueError):
            return None


def main() -> None:
    controller = SmartCarController()
    controller.start()


if __name__ == "__main__":
    main()
