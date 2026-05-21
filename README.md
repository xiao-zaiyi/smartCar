# smartCar

树莓派智能小车项目，目标是实现局域网 App 控制、环境感知、RTSP 视频图传、手机与小车定位展示以及自动避障。

## 文档说明

- [产品需求文档 PRD](./doc/PRD.md)
- [通信协议文档 API](./doc/API.md)
- [论文基础说明 THESIS](./doc/THESIS_SYSTEM_OVERVIEW.md)

## 项目结构

- `app/`：Android 客户端
- `hardware/`：树莓派侧硬件控制与服务端代码
- `doc/`：需求、设计、PRD 等项目文档

## 当前范围

- 局域网内遥控智能小车运动
- 查看环境与状态数据
- 接收树莓派视频流
- 显示手机与小车位置
- 支持手动模式与自动避障模式切换

## 联调说明

- `hardware/main.py` 直接读取真实硬件数据和北斗串口定位
- Android App 仅保留真实小车连接、状态显示、地图和视频入口

## 树莓派开机自启

- 树莓派侧在 `/home/admin/smartcar/hardware` 下执行：`sudo ./install_autostart.sh`
- 开机后会自动拉起控制服务和 `mediamtx` 视频服务
- 视频由 `mediamtx.service` 提供，RTMP 默认监听 `rtmp://127.0.0.1:1935/stream`
- 如果你只想手动启动，可直接运行：`./start_smartcar.sh`，视频服务用 `systemctl start mediamtx`

## 维护约定

- 根目录 `README.md` 只保留项目简介与文档导航
- 详细 PRD、需求变更、设计说明统一放在 `doc/` 目录
