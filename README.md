# smartCar

`smartCar` 是一个基于树莓派与 Android App 的智能小车项目，面向局域网环境下的远程操控、环境感知、视频图传、定位展示与目标点导航场景。

当前实现以“能联调、能跑通、便于扩展”为目标，包含树莓派侧真实硬件控制程序、Android 客户端、地图交互、视频播放与基础自动导航能力。

## 项目简介

系统由两部分组成：

- 树莓派端：负责电机控制、传感器采集、GPS 定位解析、视频服务与 TCP 控制服务
- Android 端：负责遥控、状态展示、地图交互、视频播放与导航目标下发

当前项目已经支持：

- 局域网内手动控制小车前进、后退、左转、右转、停止
- 自动避障模式
- 传感器数据实时回传
- 小车 GPS 定位与手机定位展示
- 基于地图选点的目标点导航
- RTMP/RTSP 视频流播放
- 树莓派端 systemd 开机自启

## 主要功能

### 1. 运动控制

- 支持手动模式和自动模式
- 手动模式下可通过 App 摇杆/按钮控制小车运动
- 自动模式下基于超声波和红外传感器执行规则式避障

### 2. 环境感知

当前接入的硬件包括：

- `HC-SR04` 超声波测距
- 左右红外避障模块
- `MQ-2` 烟雾/可燃气体传感器
- `DHT11` 温湿度传感器
- 有源蜂鸣器
- `GPS NEO` 串口定位模块

### 3. 视频图传

- 树莓派通过 `mediamtx` 提供视频服务
- Android 端基于 `Media3 / ExoPlayer` 播放流媒体
- 当前默认使用：
  - `rtmp://<树莓派IP>:1935/stream`
- App 侧支持视频画面 `0° / 180°` 切换，适配摄像头倒装

### 4. 地图与导航

- Android 端集成高德地图 SDK
- 支持显示手机当前位置与小车当前位置
- 支持长按地图选择目标点
- 支持下发导航目标给树莓派
- 地图页提供局部 A* 路径显示

说明：

- 当前地图上的 A* 是“局部栅格路径搜索”，基于小车当前位置、目标点和当前近场障碍信息生成路径
- 车端实际执行的是“目标点跟踪 + 规则式避障”，不是完整的全局路径规划

## 当前控制与导航逻辑

### 避障逻辑

当前避障采用“基于阈值与规则的反应式避障”：

- `MQ-2` 告警：立即停车并报警
- 超声波距离过近：停车、后退、随机转向
- 左右红外同时触发：后退并报警
- 仅左红外触发：向右修正
- 仅右红外触发：向左修正

### 导航逻辑

树莓派端导航采用“目标点跟踪”方式：

- 计算当前位置到目标点的距离
- 计算目标方位角
- 根据当前航向决定左转、右转或前进
- 遇到障碍时优先进入避障逻辑

## 技术栈

### Android 端

- Kotlin
- Jetpack Compose
- Coroutines
- Media3 / ExoPlayer
- 高德地图 SDK

### 树莓派端

- Python 3
- `RPi.GPIO`
- `pyserial`
- `adafruit_dht`
- `socket`
- `threading`
- `mediamtx`

## 目录结构

```text
smartCar/
├─ app/        Android 客户端
├─ hardware/   树莓派侧控制程序、systemd 服务与启动脚本
├─ doc/        PRD、通信协议、论文基础说明与项目图片
└─ README.md
```

## 硬件引脚

当前代码中使用的 BCM 引脚如下：

| 模块 | 引脚 |
| --- | --- |
| L298N 左电机 | `IN1=17` `IN2=27` |
| L298N 右电机 | `IN3=22` `IN4=23` |
| 超声波 | `TRIG=5` `ECHO=6` |
| 左红外 | `13` |
| 右红外 | `19` |
| 蜂鸣器 | `26` |
| MQ-2 | `21` |
| DHT11 | `4` |
| GPS | UART 串口 |

## 通信与默认配置

### 控制通道

- 协议：TCP Socket
- 默认监听：`8001`
- 数据格式：按行分隔的 JSON

### 视频通道

- 默认 RTMP 地址：`rtmp://192.168.31.153:1935/stream`
- `mediamtx` 默认提供：
  - RTSP
  - RTMP
  - HLS
  - WebRTC

### GPS 默认参数

- 默认波特率：`9600`
- 默认来源名：`GPS-NEO`

### Android 默认连接参数

- 小车地址：`192.168.31.153:8001`
- 视频地址：`rtmp://192.168.31.153:1935/stream`

## 快速启动

### 1. Android 端

环境要求：

- JDK 11 或更高版本
- Android Studio / Gradle 8+

高德地图 Key 配置：

1. 在根目录 `local.properties` 中添加：

```properties
AMAP_API_KEY=你的高德Key
```

2. 构建 App：

```bash
./gradlew assembleDebug
```

Windows:

```powershell
.\gradlew.bat assembleDebug
```

### 2. 树莓派端

建议目录：

```bash
/home/admin/smartcar
```

将项目部署到树莓派后，进入：

```bash
cd /home/admin/smartcar/hardware
```

手动启动主控：

```bash
./start_smartcar.sh
```

启动视频服务：

```bash
sudo systemctl start mediamtx
```

### 3. 开机自启

在树莓派执行：

```bash
cd /home/admin/smartcar/hardware
sudo ./install_autostart.sh
```

该脚本会安装并启用：

- `smartcar.service`
- `mediamtx.service`

查看状态：

```bash
systemctl status smartcar.service mediamtx.service
```

## 常用说明

### 手机定位

- 地图页进入后会主动请求手机位置权限
- 若系统未授予定位权限，手机位置无法显示

### GPS 抖动处理

树莓派端已加入基础去抖与平滑逻辑：

- 静止小范围漂移抑制
- 小范围位置平滑

适合 NEO 模块静止时轻微漂移的情况，但不能替代更高精度的 RTK 或差分定位。

### 导航取消机制

- 手动控制优先级高于自动导航
- 用户主动发出有效手动控制指令时，导航会被打断

## 文档

- [产品需求文档 PRD](./doc/PRD.md)
- [通信协议文档 API](./doc/API.md)
- [论文基础说明 THESIS](./doc/THESIS_SYSTEM_OVERVIEW.md)

## 项目展示

### 硬件实物

整车安装示意：

![整车安装示意](doc/images/hardware/hardware-assembly-overview.jpeg)

树莓派接线示意：

![树莓派接线示意](doc/images/hardware/hardware-wiring-diagram.jpeg)

### App 界面

监控状态页：

![监控状态页](doc/images/app/app-monitor.jpg)

控制与视频页：

![控制与视频页](doc/images/app/app-control-video.png)

地图与导航页：

![地图与导航页](doc/images/app/app-map-navigation.png)
