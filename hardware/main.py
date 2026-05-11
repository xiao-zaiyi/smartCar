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
except ImportError as exc:
    raise RuntimeError("RPi.GPIO is required on the Raspberry Pi") from exc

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
        GPIO.output(BUZZER, GPIO.LOW)
        with self._lock:
            self.state.motion = "stop"

    def buzzer_on(self) -> None:
        GPIO.output(BUZZER, GPIO.HIGH)

    def buzzer_off(self) -> None:
        GPIO.output(BUZZER, GPIO.LOW)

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
        distance = self._read_distance()
        ir_left_blocked = GPIO.input(IR_LEFT) == GPIO.LOW
        ir_right_blocked = GPIO.input(IR_RIGHT) == GPIO.LOW
        gas_warning = GPIO.input(MQ_SENSOR) == GPIO.LOW

        with self._lock:
            self.state.distance_cm = distance
            self.state.ir_left_blocked = ir_left_blocked
            self.state.ir_right_blocked = ir_right_blocked
            self.state.gas_warning = gas_warning

    def _read_temperature_humidity(self) -> None:
        # DHT 读取频率不能太高，所以独立线程每隔几秒采样一次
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
            self.buzzer_on()
            return

        self.buzzer_off()

        if distance is not None and distance < SAFE_DISTANCE_CM:
            self.stop()
            self.buzzer_on()
            self._sleep_interruptible(0.15)
            self.buzzer_off()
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
                self.buzzer_on()
            else:
                self.buzzer_off()

            if mode == "auto" and not gas_warning:
                self._apply_auto_logic()

            self._sleep_interruptible(SENSOR_INTERVAL)

    def _dht_loop(self) -> None:
        while not self._stop_event.is_set():
            self._read_temperature_humidity()
            self._sleep_interruptible(DHT_INTERVAL)

    def _telemetry_loop(self) -> None:
        while not self._stop_event.is_set():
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

    def _snapshot_telemetry(self) -> dict:
        with self._lock:
            return {
                "mode": self.state.mode,
                "motion": self.state.motion,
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

    def _handle_message(self, message: dict) -> None:
        # 只处理三类核心消息：控制、模式、心跳
        msg_type = message.get("type")
        payload = message.get("data") or {}

        if msg_type == "control":
            action = str(payload.get("action", "stop"))
            with self._lock:
                self.state.last_heartbeat = time.monotonic()
            if self.state.mode == "manual" or action == "stop":
                self._apply_manual_action(action)
        elif msg_type == "mode":
            self._set_mode(str(payload.get("mode", "manual")))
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
