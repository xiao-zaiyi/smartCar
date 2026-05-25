import json
import logging
import os
import random
import socket
import threading
import time
from dataclasses import dataclass, field
from math import atan2, cos, radians, sin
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
        def setup(pin, mode, pull_up_down=None, initial=None):
            return None

        @staticmethod
        def output(pin, value):
            return None

        @staticmethod
        def input(pin):
            return _MockGPIO.HIGH

        @staticmethod
        def PWM(pin, frequency):
            return _MockPWM(pin, frequency)

        @staticmethod
        def cleanup():
            return None

    class _MockPWM:
        def __init__(self, pin, frequency):
            self.pin = pin
            self.frequency = frequency
            self.duty_cycle = 0

        def start(self, duty_cycle):
            self.duty_cycle = duty_cycle

        def ChangeDutyCycle(self, duty_cycle):
            self.duty_cycle = duty_cycle

        def stop(self):
            self.duty_cycle = 0

    GPIO = _MockGPIO()

try:
    import serial
except ImportError:
    serial = None

import adafruit_dht
from board import D4


logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(message)s",
)


# TCP 控制服务监听地址，0.0.0.0 表示接受局域网任意来源连接
HOST = "0.0.0.0"
# App 与树莓派通信所用的控制端口
CONTROL_PORT = 8001
# 遥测与定位状态上报周期，单位秒
TELEMETRY_INTERVAL = 0.5
# 传感器主循环的执行周期，单位秒
SENSOR_INTERVAL = 0.1
# 心跳超时阈值，当前保留但不再参与停车/报警逻辑
HEARTBEAT_TIMEOUT = 3.0
# 超声波安全距离阈值，小于该值视为前方有危险
SAFE_DISTANCE_CM = 20.0
# 蜂鸣器报警时单次鸣叫持续时间，单位秒
BUZZER_ON_DURATION = 0.15
# 蜂鸣器报警时两次鸣叫之间的停顿时间，单位秒
BUZZER_OFF_DURATION = 0.35
# L298N PWM 输出频率，数值越高越安静，但过高可能影响低速扭矩
PWM_FREQUENCY_HZ = 200
# 手机手动控制未显式传入 PWM 时使用的默认速度
DEFAULT_MANUAL_PWM = 70
# 自动避障/自动巡航默认前进速度，可通过环境变量覆盖
AUTO_DRIVE_PWM = int(os.environ.get("AUTO_DRIVE_PWM", "30"))
# 自动导航修正方向时的默认转向速度，可通过环境变量覆盖
NAVIGATION_TURN_PWM = int(os.environ.get("NAVIGATION_TURN_PWM", "40"))
# 导航时允许的航向误差，超过该角度才执行转向修正
NAVIGATION_TURN_THRESHOLD_DEG = 18.0
# 导航到目标点的判定半径，进入该范围就视为到达
NAVIGATION_REACHED_DISTANCE_M = 1.5
# 左侧电机方向是否整体取反，用于适配减速箱朝向或接线反向
LEFT_MOTOR_REVERSED = True
# 右侧电机方向是否整体取反，用于适配减速箱朝向或接线反向
RIGHT_MOTOR_REVERSED = True
# GPS/北斗模块串口波特率，NEO 系列常见默认值为 9600
GPS_BAUDRATE = int(os.environ.get("GPS_BAUDRATE", "9600"))
# 定位模块名称，默认按 NEO GPS 显示，可通过环境变量覆盖
GPS_SOURCE = os.environ.get("GPS_SOURCE", "GPS-NEO").strip() or "GPS-NEO"
# 静止时小于该速度视为未移动，用于抑制 GPS 抖动
GPS_STATIONARY_SPEED_MPS = float(os.environ.get("GPS_STATIONARY_SPEED_MPS", "0.8"))
# 静止时小于该距离的跳动直接忽略，单位米
GPS_STATIONARY_JITTER_METERS = float(os.environ.get("GPS_STATIONARY_JITTER_METERS", "1.0"))
# 发生真实位移后，对位置做低通平滑，避免点位一跳一跳
GPS_POSITION_SMOOTHING_ALPHA = float(os.environ.get("GPS_POSITION_SMOOTHING_ALPHA", "0.35"))
# 小于该位移时启用平滑，超过后直接跟随，单位米
GPS_POSITION_SMOOTHING_MAX_METERS = float(os.environ.get("GPS_POSITION_SMOOTHING_MAX_METERS", "15.0"))
# 刚设置导航目标后的保护时间，避免残留手动控制消息立刻把导航取消
NAVIGATION_MANUAL_INTERRUPT_GRACE_SECONDS = float(
    os.environ.get("NAVIGATION_MANUAL_INTERRUPT_GRACE_SECONDS", "1.0")
)
# 按优先级尝试打开的 GPS 串口设备列表
GPS_PORTS = (
    os.environ.get("GPS_PORT", "").strip(),
    "/dev/serial0",
    "/dev/ttyAMA0",
    "/dev/ttyS0",
    "/dev/ttyUSB0",
)
# DHT11 使用的 BCM 引脚
DHT_PIN = 4
# DHT11 采样周期，读取太快容易失败
DHT_INTERVAL = 4.0


# 电机驱动引脚，采用 BCM 编码
IN1, IN2 = 17, 27
IN3, IN4 = 22, 23

# 传感器与蜂鸣器引脚，采用 BCM 编码
TRIG, ECHO = 5, 6
IR_LEFT, IR_RIGHT = 13, 19
BUZZER = 26
MQ_SENSOR = 21


@dataclass
class CarState:
    mode: str = "manual"
    motion: str = "stop"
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
    navigation: dict = field(
        default_factory=lambda: {
            "active": False,
            "status": "idle",
            "message": "未设置目标点",
            "target_latitude": None,
            "target_longitude": None,
            "distance_m": None,
            "bearing_deg": None,
        }
    )
    location: dict = field(
        default_factory=lambda: {
            "source": GPS_SOURCE,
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
        self._navigation_started_at = 0.0
        self._dht_sensor = self._resolve_dht_sensor()
        self._buzzer_pattern_on = False
        self._buzzer_pattern_switched_at = time.monotonic()
        self._last_buzzer_signature = None
        self._motor_pwm = {}
        self._last_motor_signature = None

        self._setup_gpio()

    def _resolve_dht_sensor(self):
        return adafruit_dht.DHT11(D4, use_pulseio=True)

    def _setup_gpio(self) -> None:
        # GPIO 统一使用 BCM 编码，避免和物理针脚混淆
        GPIO.setwarnings(False)
        GPIO.setmode(GPIO.BCM)

        for pin in (IN1, IN2, IN3, IN4, TRIG):
            GPIO.setup(pin, GPIO.OUT, initial=GPIO.LOW)
            GPIO.output(pin, GPIO.LOW)

        self._setup_motor_pwm()

        # 低电平触发蜂鸣器：初始化为输出时直接拉高，尽量避免上电瞬间误响
        GPIO.setup(BUZZER, GPIO.OUT, initial=GPIO.HIGH)
        GPIO.output(BUZZER, GPIO.HIGH)

        GPIO.setup(ECHO, GPIO.IN)
        GPIO.setup(IR_LEFT, GPIO.IN, pull_up_down=GPIO.PUD_UP)
        GPIO.setup(IR_RIGHT, GPIO.IN, pull_up_down=GPIO.PUD_UP)
        GPIO.setup(MQ_SENSOR, GPIO.IN, pull_up_down=GPIO.PUD_UP)

        self.stop()

    def _setup_motor_pwm(self) -> None:
        for pin in (IN1, IN2, IN3, IN4):
            try:
                pwm = GPIO.PWM(pin, PWM_FREQUENCY_HZ)
                pwm.start(0)
                self._motor_pwm[pin] = pwm
            except Exception as exc:
                logging.warning("motor pwm init failed on GPIO %s: %s", pin, exc)

        if len(self._motor_pwm) == 4:
            logging.info(
                "motor pwm enabled on IN1/IN2/IN3/IN4 at %sHz; L298N ENA/ENB can stay jumpered high",
                PWM_FREQUENCY_HZ,
            )

    def _stop_motor_pwm(self) -> None:
        for pwm in self._motor_pwm.values():
            try:
                pwm.stop()
            except Exception:
                pass
        self._motor_pwm.clear()

    def start(self) -> None:
        if not GPIO_AVAILABLE:
            logging.warning("RPi.GPIO not installed, running in development-safe mode")
        if self._dht_sensor is None:
            logging.warning("DHT sensor disabled: no supported DHT library installed")
        else:
            logging.info("DHT sensor enabled on GPIO %s (DHT11)", DHT_PIN)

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
        if self._dht_sensor is not None:
            try:
                self._dht_sensor.exit()
            except Exception:
                pass
        self._stop_motor_pwm()
        GPIO.cleanup()
        logging.info("GPIO cleaned up")

    def _sleep_interruptible(self, seconds: float) -> None:
        # 分段睡眠，保证退出时可以尽快打断线程
        deadline = time.monotonic() + seconds
        while not self._stop_event.is_set() and time.monotonic() < deadline:
            time.sleep(0.02)

    def _clamp_pwm(self, pwm: Optional[int], default_value: int = 0) -> int:
        if pwm is None:
            return default_value
        return max(0, min(100, int(pwm)))

    def _set_pin_duty(self, pin: int, duty_cycle: float) -> None:
        duty_cycle = max(0.0, min(100.0, float(duty_cycle)))
        pwm = self._motor_pwm.get(pin)
        if pwm is not None:
            pwm.ChangeDutyCycle(duty_cycle)
        else:
            GPIO.output(pin, GPIO.HIGH if duty_cycle > 0 else GPIO.LOW)

    def _set_motor_side(self, forward_pin: int, backward_pin: int, speed: int) -> None:
        speed = max(-100, min(100, int(speed)))
        if speed > 0:
            self._set_pin_duty(forward_pin, speed)
            self._set_pin_duty(backward_pin, 0)
        elif speed < 0:
            self._set_pin_duty(forward_pin, 0)
            self._set_pin_duty(backward_pin, abs(speed))
        else:
            self._set_pin_duty(forward_pin, 0)
            self._set_pin_duty(backward_pin, 0)

    def _drive(self, left_speed: int, right_speed: int, motion: str) -> None:
        left_speed = max(-100, min(100, int(left_speed)))
        right_speed = max(-100, min(100, int(right_speed)))
        effective_left_speed = -left_speed if LEFT_MOTOR_REVERSED else left_speed
        effective_right_speed = -right_speed if RIGHT_MOTOR_REVERSED else right_speed
        self._set_motor_side(IN1, IN2, effective_left_speed)
        self._set_motor_side(IN3, IN4, effective_right_speed)

        with self._lock:
            self.state.motion = motion

        signature = (motion, left_speed, right_speed)
        if signature != self._last_motor_signature:
            logging.info(
                "motor motion=%s left=%s right=%s pwm=%s",
                motion,
                left_speed,
                right_speed,
                max(abs(left_speed), abs(right_speed)),
            )
            self._last_motor_signature = signature

    def move_forward(self, pwm: Optional[int] = None) -> None:
        applied_pwm = self._clamp_pwm(pwm)
        self._drive(applied_pwm, applied_pwm, "forward")

    def move_backward(self, pwm: Optional[int] = None) -> None:
        applied_pwm = self._clamp_pwm(pwm)
        self._drive(-applied_pwm, -applied_pwm, "backward")

    def turn_left(self, pwm: Optional[int] = None) -> None:
        applied_pwm = self._clamp_pwm(pwm)
        self._drive(-applied_pwm, applied_pwm, "left")

    def turn_right(self, pwm: Optional[int] = None) -> None:
        applied_pwm = self._clamp_pwm(pwm)
        self._drive(applied_pwm, -applied_pwm, "right")

    def stop(self) -> None:
        self._drive(0, 0, "stop")

    def buzzer_on(self) -> None:
        GPIO.output(BUZZER, GPIO.LOW)
        with self._lock:
            self.state.buzzer_on = True

    def buzzer_off(self) -> None:
        GPIO.output(BUZZER, GPIO.HIGH)
        with self._lock:
            self.state.buzzer_on = False

    def _log_buzzer_state(self, enabled: bool, reason: str) -> None:
        signature = (enabled, reason)
        if signature == self._last_buzzer_signature:
            return
        self._last_buzzer_signature = signature
        logging.info("buzzer effective=%s reason=%s gpio=%s", enabled, reason, BUZZER)

    def _apply_buzzer_state(self, auto_requested: bool, reason: str = "manual") -> None:
        # 蜂鸣器支持两种来源：
        # 1. 自动安全策略，优先级最高，遇到紧急情况必须报警
        # 2. App 手动开关，只有在无紧急情况时才生效
        with self._lock:
            manual_override = self.state.buzzer_manual_override
            manual_state = self.state.buzzer_manual_state

        if auto_requested:
            now = time.monotonic()
            interval = BUZZER_ON_DURATION if self._buzzer_pattern_on else BUZZER_OFF_DURATION
            if now - self._buzzer_pattern_switched_at >= interval:
                self._buzzer_pattern_on = not self._buzzer_pattern_on
                self._buzzer_pattern_switched_at = now

            if self._buzzer_pattern_on:
                self.buzzer_on()
                self._log_buzzer_state(True, reason)
            else:
                self.buzzer_off()
                self._log_buzzer_state(False, f"{reason}_gap")
            return

        if not manual_override:
            self.buzzer_off()
            self._buzzer_pattern_on = False
            self._buzzer_pattern_switched_at = time.monotonic()
            self._log_buzzer_state(False, "idle")
            return

        if manual_state:
            self.buzzer_on()
            self._log_buzzer_state(True, "manual_on")
        else:
            self.buzzer_off()
            self._log_buzzer_state(False, "manual_off")
        self._buzzer_pattern_on = manual_state
        self._buzzer_pattern_switched_at = time.monotonic()

    @staticmethod
    def _is_emergency_condition(
        distance: Optional[float],
        gas_warning: bool,
        left_blocked: bool,
        right_blocked: bool,
    ) -> bool:
        if gas_warning:
            return True
        if distance is not None and distance < SAFE_DISTANCE_CM:
            return True
        if left_blocked and right_blocked:
            return True
        return False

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

        logging.info("超声波距离=%s cm", distance if distance is not None else "--")
        logging.info("MQ-2 状态=%s GPIO=%s", "告警" if gas_warning else "正常", MQ_SENSOR)

        with self._lock:
            self.state.distance_cm = distance
            self.state.ir_left_blocked = ir_left_blocked
            self.state.ir_right_blocked = ir_right_blocked
            self.state.gas_warning = gas_warning

    def _read_temperature_humidity(self) -> None:
        # DHT 读取频率不能太高，所以独立线程每隔几秒采样一次
        if self._dht_sensor is None:
            return

        humidity = None
        temperature = None
        try:
            temperature = self._dht_sensor.temperature
            humidity = self._dht_sensor.humidity
        except RuntimeError as exc:
            self._log_dht_failure(str(exc))
            return
        except Exception as exc:
            self._log_dht_failure(str(exc))
            return
        if humidity is None or temperature is None:
            self._log_dht_failure("temperature or humidity is None")
            return
        temperature = float(temperature) - 4
        logging.info("DHT 温度=%.1f°C 湿度=%.1f%%", float(temperature), float(humidity))
        with self._lock:
            self.state.temperature_c = round(float(temperature), 1)
            self.state.humidity_pct = round(float(humidity), 1)

    def _log_dht_failure(self, reason: str) -> None:
        logging.warning("DHT read failed: %s", reason)

    def _apply_manual_action(self, action: str) -> None:
        with self._lock:
            requested_pwm = self.state.pwm

        if action == "forward":
            self.move_forward(requested_pwm)
        elif action == "backward":
            self.move_backward(requested_pwm)
        elif action == "left":
            self.turn_left(requested_pwm)
        elif action == "right":
            self.turn_right(requested_pwm)
        else:
            self.stop()

    def _update_control_state(self, payload: dict, action: str) -> None:
        # 当前控制协议只保留方向和 PWM，方便树莓派端直接映射到电机控制。
        requested_pwm = self._safe_int(payload.get("pwm"))
        if action == "stop":
            pwm = 0
        elif requested_pwm is None:
            pwm = DEFAULT_MANUAL_PWM
        else:
            pwm = self._clamp_pwm(requested_pwm)
        with self._lock:
            self.state.pwm = pwm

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
            self._apply_buzzer_state(auto_requested=True, reason="gas")
            return

        self._apply_buzzer_state(auto_requested=False, reason="auto_idle")

        if distance is not None and distance < SAFE_DISTANCE_CM:
            self.stop()
            self._apply_buzzer_state(auto_requested=True, reason="distance")
            self._sleep_interruptible(0.15)
            self._apply_buzzer_state(auto_requested=False, reason="distance_released")
            self.move_backward(AUTO_DRIVE_PWM)
            self._sleep_interruptible(0.2)
            self.stop()
            if random.choice((True, False)):
                self.turn_left(AUTO_DRIVE_PWM)
            else:
                self.turn_right(AUTO_DRIVE_PWM)
            self._sleep_interruptible(0.2)
            self.stop()
            return

        if left_blocked and right_blocked:
            self.move_backward(AUTO_DRIVE_PWM)
            self._sleep_interruptible(0.2)
            self.stop()
            return

        if left_blocked:
            self.turn_right(AUTO_DRIVE_PWM)
            self._sleep_interruptible(0.1)
            return

        if right_blocked:
            self.turn_left(AUTO_DRIVE_PWM)
            self._sleep_interruptible(0.1)
            return

        self.move_forward(AUTO_DRIVE_PWM)

    def _update_navigation_progress(self) -> None:
        with self._lock:
            navigation = dict(self.state.navigation)
            location = dict(self.state.location)

        target_lat = navigation.get("target_latitude")
        target_lng = navigation.get("target_longitude")
        car_lat = location.get("latitude")
        car_lng = location.get("longitude")
        valid = bool(location.get("valid"))

        if target_lat is None or target_lng is None:
            return

        if not valid or car_lat is None or car_lng is None:
            with self._lock:
                self.state.navigation.update(
                    {
                        "active": True,
                        "status": "waiting_fix",
                        "message": "等待小车定位有效后再导航",
                        "distance_m": None,
                        "bearing_deg": None,
                    }
                )
            return

        distance = self._distance_meters(car_lat, car_lng, target_lat, target_lng)
        bearing = self._bearing_degrees(car_lat, car_lng, target_lat, target_lng)

        with self._lock:
            self.state.navigation.update(
                {
                    "distance_m": round(distance, 2),
                    "bearing_deg": round(bearing, 1),
                }
            )

    def _apply_navigation_logic(self) -> bool:
        with self._lock:
            navigation = dict(self.state.navigation)
            location = dict(self.state.location)
            distance = self.state.distance_cm
            gas_warning = self.state.gas_warning
            left_blocked = self.state.ir_left_blocked
            right_blocked = self.state.ir_right_blocked

        if not navigation.get("active"):
            return False

        target_lat = navigation.get("target_latitude")
        target_lng = navigation.get("target_longitude")
        car_lat = location.get("latitude")
        car_lng = location.get("longitude")
        valid = bool(location.get("valid"))

        if target_lat is None or target_lng is None:
            with self._lock:
                self.state.navigation.update(
                    {
                        "active": False,
                        "status": "idle",
                        "message": "目标点为空，已停止导航",
                    }
                )
            self.stop()
            return False

        if not valid or car_lat is None or car_lng is None:
            self.stop()
            with self._lock:
                self.state.navigation.update(
                    {
                        "active": True,
                        "status": "waiting_fix",
                        "message": "定位无效，无法导航",
                        "distance_m": None,
                        "bearing_deg": None,
                    }
                )
            return True

        target_bearing = self._bearing_degrees(car_lat, car_lng, target_lat, target_lng)
        distance_m = self._distance_meters(car_lat, car_lng, target_lat, target_lng)
        current_heading = location.get("heading_deg")

        with self._lock:
            self.state.navigation.update(
                {
                    "distance_m": round(distance_m, 2),
                    "bearing_deg": round(target_bearing, 1),
                }
            )

        if gas_warning:
            self.stop()
            with self._lock:
                self.state.navigation.update(
                    {
                        "active": False,
                        "status": "blocked",
                        "message": "气体报警，导航已停止",
                    }
                )
            return True

        if distance is not None and distance < SAFE_DISTANCE_CM:
            self.stop()
            with self._lock:
                self.state.navigation.update(
                    {
                        "status": "avoiding",
                        "message": "前方障碍过近，正在避让",
                    }
                )
            self._apply_auto_logic()
            return True

        if left_blocked or right_blocked:
            with self._lock:
                self.state.navigation.update(
                    {
                        "status": "avoiding",
                        "message": "红外触发，正在修正路线",
                    }
                )
            self._apply_auto_logic()
            return True

        if distance_m <= NAVIGATION_REACHED_DISTANCE_M:
            self.stop()
            with self._lock:
                self.state.navigation.update(
                    {
                        "active": False,
                        "status": "arrived",
                        "message": "已到达目标点",
                        "distance_m": round(distance_m, 2),
                        "bearing_deg": round(target_bearing, 1),
                    }
                )
            return True

        if current_heading is None:
            self.move_forward(AUTO_DRIVE_PWM)
            with self._lock:
                self.state.navigation.update(
                    {
                        "status": "navigating",
                        "message": "缺少航向角，按前进策略逼近目标",
                    }
                )
            return True

        heading_error = self._normalize_angle(target_bearing - current_heading)
        if heading_error > NAVIGATION_TURN_THRESHOLD_DEG:
            self.turn_right(NAVIGATION_TURN_PWM)
            action_message = "右转校正航向"
        elif heading_error < -NAVIGATION_TURN_THRESHOLD_DEG:
            self.turn_left(NAVIGATION_TURN_PWM)
            action_message = "左转校正航向"
        else:
            self.move_forward(AUTO_DRIVE_PWM)
            action_message = "朝目标点前进"

        with self._lock:
            self.state.navigation.update(
                {
                    "status": "navigating",
                    "message": action_message,
                }
            )
        return True

    def _sensor_loop(self) -> None:
        while not self._stop_event.is_set():
            self._read_inputs()

            with self._lock:
                mode = self.state.mode
                distance = self.state.distance_cm
                gas_warning = self.state.gas_warning
                left_blocked = self.state.ir_left_blocked
                right_blocked = self.state.ir_right_blocked
                last_heartbeat = self.state.last_heartbeat
            self._update_navigation_progress()

            emergency_active = self._is_emergency_condition(
                distance,
                gas_warning,
                left_blocked,
                right_blocked,
            )

            if gas_warning:
                self.stop()

            if gas_warning:
                buzzer_reason = "gas"
            elif distance is not None and distance < SAFE_DISTANCE_CM:
                buzzer_reason = "distance"
            elif left_blocked and right_blocked:
                buzzer_reason = "infrared_both"
            else:
                buzzer_reason = "manual"

            self._apply_buzzer_state(auto_requested=emergency_active, reason=buzzer_reason)

            navigation_handled = self._apply_navigation_logic()

            if mode == "auto" and not gas_warning and not navigation_handled:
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
            self._send_json(
                {
                    "type": "navigation",
                    "timestamp": int(time.time()),
                    "data": self._snapshot_navigation(),
                }
            )
            self._sleep_interruptible(TELEMETRY_INTERVAL)

    def _snapshot_telemetry(self) -> dict:
        with self._lock:
            return {
                "mode": self.state.mode,
                "motion": self.state.motion,
                "pwm": self.state.pwm,
                "buzzer_on": self.state.buzzer_on,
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

    def _snapshot_navigation(self) -> dict:
        with self._lock:
            return dict(self.state.navigation)

    def _set_mode(self, mode: str) -> None:
        if mode not in ("manual", "auto"):
            return

        with self._lock:
            self.state.mode = mode

        self.stop()
        logging.info("mode changed to %s", mode)

    def _set_buzzer(self, enabled: bool) -> None:
        with self._lock:
            self.state.buzzer_manual_override = True
            self.state.buzzer_manual_state = enabled

        self._apply_buzzer_state(auto_requested=False, reason="manual_request")
        logging.info("buzzer changed to %s", enabled)

    def _set_navigation_target(self, latitude: float, longitude: float) -> None:
        with self._lock:
            self.state.navigation.update(
                {
                    "active": True,
                    "status": "pending",
                    "message": "已收到导航目标",
                    "target_latitude": round(float(latitude), 6),
                    "target_longitude": round(float(longitude), 6),
                    "distance_m": None,
                    "bearing_deg": None,
                }
            )
            self.state.mode = "manual"
            self._navigation_started_at = time.monotonic()
        self.stop()
        logging.info("navigation target set: lat=%s lon=%s", latitude, longitude)

    def _cancel_navigation(self) -> None:
        with self._lock:
            self.state.navigation.update(
                {
                    "active": False,
                    "status": "cancelled",
                    "message": "导航已取消",
                    "distance_m": None,
                    "bearing_deg": None,
                }
            )
            self._navigation_started_at = 0.0
        self.stop()
        logging.info("navigation cancelled")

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
        elif msg_type == "navigate_to":
            logging.info(
                "navigation target lat=%s lon=%s",
                payload.get("latitude"),
                payload.get("longitude"),
            )
        elif msg_type == "cancel_navigation":
            logging.info("navigation cancel requested")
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
            pwm = self._clamp_pwm(payload.get("pwm"), default_value=0)
            self._update_control_state(payload, action)
            with self._lock:
                self.state.last_heartbeat = time.monotonic()
                navigation_active = bool(self.state.navigation.get("active"))
                navigation_started_at = self._navigation_started_at
            manual_interrupt_allowed = (
                time.monotonic() - navigation_started_at
                >= NAVIGATION_MANUAL_INTERRUPT_GRACE_SECONDS
            )
            if action != "stop" and pwm > 0 and navigation_active and manual_interrupt_allowed:
                self._cancel_navigation()
            if self.state.mode == "manual" or action == "stop":
                self._apply_manual_action(action)
        elif msg_type == "buzzer":
            self._set_buzzer(bool(payload.get("enabled", False)))
        elif msg_type == "mode":
            self._set_mode(str(payload.get("mode", "manual")))
        elif msg_type == "navigate_to":
            latitude = self._safe_float(payload.get("latitude"))
            longitude = self._safe_float(payload.get("longitude"))
            if latitude is None or longitude is None:
                logging.warning("invalid navigation target: %s", payload)
                return
            with self._lock:
                self.state.last_heartbeat = time.monotonic()
            self._set_navigation_target(latitude, longitude)
        elif msg_type == "cancel_navigation":
            with self._lock:
                self.state.last_heartbeat = time.monotonic()
            self._cancel_navigation()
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
        with self._lock:
            self.state.last_heartbeat = 0.0
            self.state.mode = "manual"
            self.state.buzzer_manual_override = False
            self.state.buzzer_manual_state = False
            self.state.navigation.update(
                {
                    "active": False,
                    "status": "cancelled",
                    "message": "连接已断开，导航已停止",
                    "distance_m": None,
                    "bearing_deg": None,
                }
            )
        self._apply_buzzer_state(auto_requested=False)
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
            if not port:
                continue
            try:
                handle = serial.Serial(port, GPS_BAUDRATE, timeout=1)
                logging.info("gps port opened: %s", port)
                return handle
            except Exception as exc:
                logging.warning("gps open failed: %s (%s)", port, exc)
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
                    raw_bytes = handle.readline()
                    raw = raw_bytes.decode("ascii", errors="ignore").strip()
                    if not raw:
                        continue
                    if not raw.startswith("$"):
                        continue

                    location = self._parse_nmea(raw)
                    if location is None:
                        continue
                    location = self._merge_location(location)
                    # 日志
                    logging.info("gps %s", self._format_location_log(location))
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
        # GPS/北斗模块通常输出 NMEA 语句，优先解析 RMC 和 GGA
        cleaned = sentence.strip()
        if "*" in cleaned:
            cleaned = cleaned.split("*", 1)[0]

        parts = cleaned.split(",")
        if len(parts) < 6:
            return None

        msg_type = parts[0][1:] if parts[0].startswith("$") else parts[0]
        msg_type = msg_type.upper()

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

    def _merge_location(self, update: dict) -> dict:
        with self._lock:
            previous = dict(self.state.location)

        merged = dict(previous)
        merged.update(update)

        prev_lat = previous.get("latitude")
        prev_lng = previous.get("longitude")
        new_lat = merged.get("latitude")
        new_lng = merged.get("longitude")
        prev_valid = bool(previous.get("valid")) and prev_lat is not None and prev_lng is not None
        new_valid = bool(merged.get("valid")) and new_lat is not None and new_lng is not None

        if not prev_valid or not new_valid:
            return merged

        distance = self._distance_meters(prev_lat, prev_lng, new_lat, new_lng)
        speed_mps = merged.get("speed_mps")
        stationary = speed_mps is None or speed_mps <= GPS_STATIONARY_SPEED_MPS

        if stationary and distance <= GPS_STATIONARY_JITTER_METERS:
            merged["latitude"] = prev_lat
            merged["longitude"] = prev_lng
            if previous.get("heading_deg") is not None:
                merged["heading_deg"] = previous.get("heading_deg")
            return merged

        if distance <= GPS_POSITION_SMOOTHING_MAX_METERS:
            alpha = max(0.0, min(1.0, GPS_POSITION_SMOOTHING_ALPHA))
            merged["latitude"] = round(prev_lat + (new_lat - prev_lat) * alpha, 6)
            merged["longitude"] = round(prev_lng + (new_lng - prev_lng) * alpha, 6)

        return merged

    def _format_location_log(self, location: dict) -> str:
        valid = "有效" if location.get("valid") else "无效"
        latitude = location.get("latitude")
        longitude = location.get("longitude")
        altitude = location.get("altitude_m")
        speed = location.get("speed_mps")
        heading = location.get("heading_deg")
        satellites = location.get("satellites")
        return (
            f"定位{valid} "
            f"纬度={latitude if latitude is not None else 'N/A'} "
            f"经度={longitude if longitude is not None else 'N/A'} "
            f"海拔={altitude if altitude is not None else 'N/A'}m "
            f"速度={speed if speed is not None else 'N/A'}m/s "
            f"航向={heading if heading is not None else 'N/A'}° "
            f"卫星数={satellites if satellites is not None else 'N/A'}"
        )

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

    @staticmethod
    def _normalize_angle(angle: float) -> float:
        while angle > 180:
            angle -= 360
        while angle < -180:
            angle += 360
        return angle

    @staticmethod
    def _distance_meters(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
        radius_m = 6371000.0
        phi1 = radians(lat1)
        phi2 = radians(lat2)
        delta_phi = radians(lat2 - lat1)
        delta_lambda = radians(lon2 - lon1)

        a = (
            sin(delta_phi / 2) ** 2
            + cos(phi1) * cos(phi2) * sin(delta_lambda / 2) ** 2
        )
        c = 2 * atan2(a ** 0.5, (1 - a) ** 0.5)
        return radius_m * c

    @staticmethod
    def _bearing_degrees(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
        phi1 = radians(lat1)
        phi2 = radians(lat2)
        delta_lambda = radians(lon2 - lon1)
        y = sin(delta_lambda) * cos(phi2)
        x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(delta_lambda)
        bearing = atan2(y, x)
        return (bearing * 180.0 / 3.141592653589793 + 360.0) % 360.0


def main() -> None:
    controller = SmartCarController()
    controller.start()


if __name__ == "__main__":
    main()
