# smartCar 通信协议说明

## 1. 目标

本文档用于约定 Android App 与树莓派小车之间的通信协议，覆盖：

- 控制指令
- 模式切换
- 状态回传
- 定位数据
- 视频流地址

当前版本以“稳妥、简单、易调试”为原则，优先满足局域网控制与状态展示。

## 2. 通信方案

### 2.1 控制与状态通道

- 推荐协议：`WebSocket`
- 备选协议：`TCP Socket`
- 推荐端口：`8001`
- 数据格式：`JSON`
- 编码：`UTF-8`

推荐优先使用 `WebSocket`，因为它比裸 TCP 更容易双向通信，也更方便 Android 侧调试。

当前参考实现先使用 `TCP Socket` 的换行 JSON 方案，后续可平滑切换到 `WebSocket`。

### 2.2 视频流通道

- 推荐协议：`RTSP`
- 推荐编码：`H.264`
- 推荐端口：`8554`

推荐地址示例：

```text
rtsp://<raspberrypi-ip>:8554/stream
```

## 3. 连接约定

### 3.1 App 连接流程

1. App 连接树莓派 `WebSocket`
2. App 发送心跳或初始化消息
3. 树莓派返回当前状态
4. App 根据返回状态更新界面
5. App 通过 RTSP 地址拉取视频流

### 3.2 安全约定

- App 与树莓派断开连接后，小车必须自动停车
- 超过设定时间未收到控制心跳，小车必须自动停车
- MQ-2 报警时，无论当前模式如何，小车必须强制停车并报警

建议心跳超时：

- 心跳发送间隔：`1s`
- 超时停车阈值：`3s`

## 4. 消息格式

所有消息统一采用以下基础结构：

```json
{
  "type": "message_type",
  "timestamp": 1710000000,
  "data": {}
}
```

字段说明：

- `type`：消息类型
- `timestamp`：Unix 时间戳，单位秒或毫秒，双方保持一致即可
- `data`：具体业务数据

## 5. App -> 小车

### 5.1 运动控制

```json
{
  "type": "control",
  "timestamp": 1710000000,
  "data": {
    "action": "forward",
    "pwm": 93
  }
}
```

`action` 可选值：

- `forward`
- `backward`
- `left`
- `right`
- `stop`

附加字段说明：

- `pwm`：当前速度值，范围 `0 ~ 100`

### 5.2 模式切换

```json
{
  "type": "mode",
  "timestamp": 1710000000,
  "data": {
    "mode": "manual"
  }
}
```

`mode` 可选值：

- `manual`
- `auto`

### 5.3 蜂鸣器控制

```json
{
  "type": "buzzer",
  "timestamp": 1710000000,
  "data": {
    "enabled": true
  }
}
```

字段说明：

- `enabled`：`true` 为开启蜂鸣器，`false` 为关闭蜂鸣器

### 5.4 心跳

```json
{
  "type": "heartbeat",
  "timestamp": 1710000000,
  "data": {
    "client": "android"
  }
}
```

### 5.5 数据源配置

```json
{
  "type": "config",
  "timestamp": 1710000000,
  "data": {
    "sensor_data_source": "mock"
  }
}
```

`sensor_data_source` 可选值：

- `mock`
- `real`

约定：

- 第一版默认使用 `mock`
- App 连接成功后会主动下发当前配置
- 树莓派收到后立即切换数据来源

## 6. 小车 -> App

### 6.1 状态回传

```json
{
  "type": "telemetry",
  "timestamp": 1710000000,
  "data": {
    "mode": "manual",
    "motion": "stop",
    "pwm": 93,
    "buzzer_on": false,
    "sensor_data_source": "mock",
    "distance_cm": 34.6,
    "ir_left_blocked": false,
    "ir_right_blocked": false,
    "gas_warning": false,
    "temperature_c": 26.3,
    "humidity_pct": 61.5
  }
}
```

字段说明：

- `mode`：`manual` / `auto`
- `motion`：当前运动状态
- `pwm`：当前速度值，默认按 PWM 百分比理解
- `buzzer_on`：蜂鸣器当前是否开启
- `sensor_data_source`：当前传感器数据来源，`mock` / `real`
- `distance_cm`：超声波距离
- `ir_left_blocked`：左侧红外是否触发
- `ir_right_blocked`：右侧红外是否触发
- `gas_warning`：MQ-2 是否报警
- `temperature_c`：温度
- `humidity_pct`：湿度

推荐回传频率：

- `2 Hz` 到 `5 Hz`

第一版建议：

- 状态回传固定为 `2 Hz`

### 6.2 定位回传

```json
{
  "type": "location",
  "timestamp": 1710000000,
  "data": {
    "source": "ATK1218-BD",
    "valid": true,
    "latitude": 31.230416,
    "longitude": 121.473701,
    "altitude_m": 12.5,
    "speed_mps": 0.0,
    "heading_deg": 90.0,
    "satellites": 12
  }
}
```

字段说明：

- `source`：定位来源，固定为 `ATK1218-BD`
- `valid`：当前定位是否有效
- `latitude`：纬度
- `longitude`：经度
- `altitude_m`：海拔，可选
- `speed_mps`：速度，可选
- `heading_deg`：航向角，可选
- `satellites`：卫星数量，可选

第一版最小字段建议：

- `valid`
- `latitude`
- `longitude`

### 6.3 告警回传

```json
{
  "type": "alert",
  "timestamp": 1710000000,
  "data": {
    "level": "warning",
    "code": "gas_detected",
    "message": "MQ-2 alarm triggered"
  }
}
```

`code` 建议值：

- `gas_detected`
- `obstacle_too_close`
- `network_timeout`
- `location_invalid`

## 7. 视频流约定

推荐仅约定 RTSP 播放地址，不通过控制通道传输视频内容。

推荐格式：

```json
{
  "type": "stream_info",
  "timestamp": 1710000000,
  "data": {
    "protocol": "rtsp",
    "url": "rtsp://192.168.1.100:8554/stream",
    "codec": "h264"
  }
}
```

## 8. 地图显示约定

App 地图页面同时显示两个点位：

- 手机当前位置
- 小车当前位置

显示建议：

- 手机使用高德定位 SDK 获取
- 小车位置使用树莓派上报的 `location` 消息
- 两者使用不同 Marker 样式，避免混淆

第一版暂不实现：

- 自动导航
- 自动路径规划
- 轨迹纠偏
- 电子围栏

## 9. 动态路径规划预留

为后续路径规划预留消息结构，但第一版不要求实现。

示例：

```json
{
  "type": "path_plan",
  "timestamp": 1710000000,
  "data": {
    "target_latitude": 31.230500,
    "target_longitude": 121.473900
  }
}
```

后续如实现路径规划，建议新增专门文档：

- `doc/PATH_PLANNING.md`

## 10. 第一版最小落地范围

建议第一版只做以下内容：

- `WebSocket` 控制通道
- `RTSP + H.264` 视频流
- 前进、后退、左转、右转、停止
- 手动模式 / 自动避障模式切换
- 状态回传
- 小车定位点位上报
- App 地图展示手机与小车位置

暂不纳入第一版：

- 蓝牙控制
- 路径规划
- 远程云端控制
- 多车协同
