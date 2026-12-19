# Navi-Proxy 导航数据转发服务

安装在**车机多媒体端**的导航数据转发应用。监听高德地图车机版的导航广播，通过 TCP 和 BLE GATT 将导航数据转发到仪表盘 APP。

## 工作原理

```
┌──────────────────┐    广播监听     ┌──────────────┐   TCP/BLE转发  ┌──────────────┐
│  高德地图车机版   │ ─────────────→ │  Navi-Proxy  │ ────────────→ │  BYD仪表盘    │
│  (发送导航广播)   │               │  (车机端App)  │ TCP 或 BLE GATT│  (接收+显示)  │
└──────────────────┘               └──────────────┘               └──────────────┘
```

1. 高德地图车机版在导航/巡航时，通过 `AUTONAVI_STANDARD_BROADCAST_SEND` 广播发送导航数据
2. **Navi-Proxy** 监听该广播，解析所有导航字段
3. 将数据封装为JSON，通过 TCP Server (端口8899) 和 BLE GATT 通知推送
4. 接收端可通过 TCP 连接接收；BLE 接收端需实现下述 GATT 服务和分片协议

## 支持的高德广播数据类型

| KEY_TYPE | 数据内容 | 说明 |
|----------|---------|------|
| 10001 | 导航/巡航基础信息 | 转向图标、剩余距离、道路名、速度、限速、ETA等 |
| 60073 | 红绿灯数据 | 灯状态(红/绿)、方向、倒计时秒数、等待轮次 |
| 13012 | 车道线指引 | 车道总数、各车道方向、推荐车道 |
| 13011 | TMC路况 | 路径分段拥堵状态（畅通/缓行/拥堵/严重拥堵） |
| 10019 | 昼夜模式 | 白天/夜晚模式切换 |

## 安装配置

### 1. 在车机端安装

将 `app/build/outputs/apk/release/app-release.apk` 安装到车机多媒体系统。

### 2. 启动服务

打开 Navi-Proxy App：
- 点击 **"启动服务"** 按钮
- 记下显示的 **本机IP地址**（如 `192.168.1.100`）
- 确保车机和仪表盘设备在同一WiFi网络

### 3. 在仪表盘端连接

在当前 TCP 模式的 BYD 仪表盘 APP 中：
- 首次启动会弹出配置对话框
- 输入车机的IP地址，点击"连接"
- 或点击右下角蓝牙图标旁的导航设置按钮

### 4. 开始导航

在车机上打开高德地图车机版，开始导航/巡航，数据会自动同步到仪表盘。

## 技术栈

| 层级 | 技术 |
|------|------|
| 语言 | Kotlin |
| 最低SDK | Android 5.0 (API 21) |
| 目标SDK | Android 14 (API 34) |
| 数据接收 | BroadcastReceiver (高德广播) |
| 数据转发 | 原生TCP Server Socket (端口8899) |
| 数据格式 | JSON (UTF-8编码, 每行一条) |
| 前台服务 | Foreground Service 保活 |

## 文件结构

```
NaviProxy/
├── app/src/main/java/com/byd/naviproxy/
│   ├── MainActivity.kt           # 主配置界面
│   ├── AmapNaviReceiver.kt       # 高德广播接收器
│   ├── NaviDataParser.kt         # 广播数据解析器
│   ├── NaviData.kt               # 导航数据模型 + JSON序列化
│   ├── TcpServer.kt              # TCP多客户端服务器
│   └── NaviServerService.kt      # 前台服务(管理TCP Server)
├── app/src/main/res/
│   ├── layout/activity_main.xml
│   ├── drawable/status_card_bg.xml
│   └── values/
└── build.gradle.kts
```

## TCP 网络架构

- **TCP Server**: 车机端运行，监听 `0.0.0.0:8899`
- **客户端**: 仪表盘端TCP Client，连接车机IP:8899
- **心跳机制**: 客户端每30秒发送 `PING`，服务端回复 `PONG`
- **自动重连**: 断线后每5秒自动重连
- **多客户端**: 支持多个仪表盘同时连接

## BLE GATT 协议（转发端）

转发端同时运行 BLE GATT 外设，TCP 仍保留作为兼容和回退通道。设备需支持 BLE 外设广播；Android 12 及以上需授予“附近设备”权限并开启蓝牙。

- **服务 UUID**: `6e400001-b5a3-f393-e0a9-e50e24dcca9e`
- **导航数据特征 UUID**: `6e400003-b5a3-f393-e0a9-e50e24dcca9e`（Notification）
- **数据格式**: 将每条 UTF-8 JSON（末尾含 `\n`）切分为通知包；每包前 6 字节为无符号大端序头部：消息 ID（2 字节）、分片序号（2 字节，从 0 开始）、分片总数（2 字节），其余为数据。每包数据长度不超过协商 MTU 减 3。
- 接收端需启用该特征的 CCCD 通知、按消息 ID 和序号重组完整 JSON，再按换行符解析。若传输中收到同一消息的新 ID，应丢弃未完整的旧消息。

**注意**：本次仅改造转发端，现有接收端仍使用 TCP，尚不能通过 BLE 接收。接收端完成 GATT 客户端适配后，才能端到端使用 BLE。

## TCP协议格式

每行一个JSON对象，`\n` 分隔:

```json
{
  "type": "navi_data",
  "naviType": 1,
  "iconType": 2,
  "segRemainDist": 350,
  "routeRemainDist": 5200,
  "routeRemainTime": 720,
  "currentSpeed": 45,
  "speedLimit": 60,
  "currentRoadName": "科技路",
  "nextRoadName": "高新六路",
  "etaTime": "15:30",
  "tlStatus": 4,
  "tlCountdown": 25,
  "tlWaitNum": 1,
  "laneCount": 4,
  "laneInfoList": [1, 0, 0, 2],
  "laneActiveList": [0, 0, 1, 1],
  "tmcSegments": [
    {"type": 0, "length": 2000},
    {"type": 2, "length": 500}
  ],
  "isNightMode": false,
  "timestamp": 1719500000000
}
```

## 适配说明

- **2024款元Plus荣耀版 430超越型**: 车机为DiLink系统，支持安装第三方APK，WiFi功能正常
- 高德车机版版本: 需支持 `AUTONAVI_STANDARD_BROADCAST_SEND` 广播（大多数版本均支持）
- 如车机不支持直接安装APK，可通过ADB安装或使用工程模式

## License

MIT License
