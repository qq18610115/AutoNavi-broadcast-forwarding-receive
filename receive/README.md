# Navi接收端 (AutonaviTestProxy)

**Navi接收端** 是运行在仪表盘/副屏设备上的 Android 应用，通过 TCP 接收车机端的导航数据，并将其还原为标准高德地图广播格式，使第三方 HUD/仪表盘应用能够获取导航信息。

> **配对应用**: [Navi-Proxy 转发端](../forwarding/)  
> **作者**: 小可 | [xiaoke.name](https://xiaoke.name)

---

## 工作原理

```
┌─────────────────┐     TCP:8899      ┌──────────────────┐     本地广播      ┌──────────────────┐
│  Navi-Proxy     │ ─────────────────▶│  Navi接收端       │ ───────────────▶│  Navi-Link       │
│  (车机转发端)    │   JSON 数据流      │  (本应用)         │  AUTO_NAVI_STD  │  等第三方应用     │
└─────────────────┘                   └──────────────────┘                  └──────────────────┘
```

1. 通过 **UDP 广播** 自动发现局域网内的 Navi-Proxy 服务端
2. 建立 **TCP 长连接**，持续接收 JSON 导航数据
3. 将 JSON 还原为高德地图标准广播 `AUTONAVI_STANDARD_BROADCAST_SEND`
4. 本地第三方应用即可像直接连接高德地图一样收到导航信息

---

## 数据覆盖范围

| 类型 | 说明 | 广播 KEY_TYPE |
|------|------|:---:|
| 导航/巡航信息 | 速度、转向图标、道路名、剩余距离、ETA、摄像头、出口、服务区等 | 10001 |
| 红绿灯 | 灯状态(红/绿)、方向、倒计时秒数 | 60073 |
| 车道线指引 | 车道数、各车道方向图标 | 13012 |
| TMC 路况 | 路径分段拥堵状态（畅通/缓行/拥堵/严重拥堵） | 13011 |
| 昼夜模式 | 白天(37) / 夜晚(38) | 10019 |

---

## 安装与使用

### 1. 安装

将 `app/build/outputs/apk/release/app-release.apk` 安装到接收端设备。

### 2. 连接服务端

- **自动发现**: 点击「搜索服务端」按钮，通过 UDP 自动发现同局域网内的 Navi-Proxy
- **手动连接**: 输入车机的 IP 地址和端口（默认 8899），点击连接

### 3. 配置

- **开机自启**: 开启后设备启动时自动运行
- **保活 (WakeLock)**: 防止 CPU 休眠导致数据中断
- **日志模式**: 支持详细/简洁/关闭三种模式

---

## 核心组件

| 组件 | 类型 | 职责 |
|------|------|------|
| `MainActivity` | Activity | 主界面：搜索、连接、配置、日志 |
| `LanScanner` | Object | UDP 广播扫描，自动发现服务端 |
| `TcpClient` | Class | TCP 长连接客户端，支持心跳和自动重连 |
| `GaodeBroadcastSimulator` | Object | JSON → 高德广播还原引擎（509 行） |
| `NaviData` | Data Class | 完整导航数据模型 |
| `KeepAliveService` | Foreground Service | 前台保活 + WakeLock |
| `BootReceiver` | BroadcastReceiver | 开机自启监听 |

---

## 技术特点

### 智能去重
红绿灯、车道线、TMC、昼夜模式均采用 **变更检测 + 指纹对比**，仅在数据实际变化时发送独立广播，避免 Android 系统广播限流。

### 原始 JSON 透传
车道线和 TMC 数据保留原始 JSON 格式，不做解析重构。同时将原始 JSON **嵌入 10001 广播**中，确保 Navi-Link 等第三方库稳定接收（因为其 13012/13011 独立广播发送频率较低）。

### 自动重连
TCP 连接意外断开后，1.5 秒内自动重连，确保数据不中断。

### 心跳保活
每 4 秒发送 `PING`，保持 TCP 连接活跃，防止服务端超时断开。

---

## 网络协议

- **与 forwarding 通信**: TCP 长连接 (端口 8899)
  - 数据格式: JSON + `\n` 分隔
  - 心跳: `PING` / `PONG`
- **服务发现**: UDP 广播 (端口 8898)
  - 请求: `NAVI_DISCOVER`
  - 响应: `NAVI_SERVER:IP:8899`

---

## 权限说明

| 权限 | 用途 |
|------|------|
| `INTERNET` | TCP/UDP 网络通信 |
| `ACCESS_NETWORK_STATE` | 检测网络连接状态 |
| `ACCESS_WIFI_STATE` | 获取 WiFi 信息 |
| `FOREGROUND_SERVICE` | 前台服务保活 |
| `POST_NOTIFICATIONS` | 显示通知 (Android 13+) |
| `RECEIVE_BOOT_COMPLETED` | 开机自启动 |
| `WAKE_LOCK` | 防止 CPU 休眠 |

---

## 技术栈

| 层级 | 技术 |
|------|------|
| 语言 | Kotlin |
| 最低 SDK | Android 5.0 (API 21) |
| 目标 SDK | Android 14 (API 34) |
| 网络 | 原生 Socket (TCP + UDP) |
| 数据格式 | JSON (UTF-8) |
| 异步 | Kotlin Coroutines |

---

## License

MIT License - 详见项目根目录 [LICENSE](../LICENSE)
