# 高德地图车机版 - 导航广播转发与接收

一套完整的 Android 应用方案，用于将高德地图车机版的导航广播数据通过局域网实时转发到其他设备，实现跨设备导航信息同步（如车机 → 仪表盘）。

> **作者**: 小可 | [xiaoke.name](https://xiaoke.name)
> 
> **测试包下载地址**: https://pan.xunlei.com/s/VOx-qIfx_So08vWJfiyc2VysA1?pwd=xy3c#
>  
>**适用场景**: 比亚迪 DiLink 车机、Android 车机等  
> 
> **最低 Android 版本**: 5.0 (API 21) | **目标 SDK**: 34

---

## 📦 项目构成

| 模块 | 包名 | 功能 |
|------|------|------|
| **[forwarding](./forwarding/)** | `com.byd.naviproxy` | 安装在**车机多媒体端**，监听高德广播并通过 TCP 转发 |
| **[receive](./receive/)** | `com.autonavi.testproxy` | 安装在**仪表盘/接收端**，接收 TCP 数据并还原为高德广播 |

---

## 🏗️ 系统架构

```
┌──────────────────────────┐          ┌─────────────────────────────────┐
│        车机端             │          │          接收端 (仪表盘/副屏)     │
│                          │          │                                 │
│  ┌──────────────────┐    │          │   ┌─────────────────────────┐   │
│  │ 高德地图车机版     │    │          │   │  第三方 HUD/仪表盘应用    │   │
│  │ AUTONAVI_STANDARD │    │          │   │  (如 Navi-Link)         │   │
│  │ _BROADCAST_SEND   │    │          │   └───────────▲─────────────┘   │
│  └────────┬─────────┘    │          │               │                 │
│           │ 广播          │          │     高德广播还原                │
│           ▼              │          │               │                 │
│  ┌──────────────────┐    │   TCP    │   ┌───────────┴─────────────┐   │
│  │   forwarding      │────┼──────────┼──▶│       receive           │   │
│  │  (Navi-Proxy)     │ port:8899 │   │  (AutonaviTestProxy)     │   │
│  │                   │◄───┼──────────┼───│                         │   │
│  │  解析广播→JSON转发 │    │  心跳PING │   │  JSON接收→广播还原      │   │
│  └──────────────────┘    │          │   └─────────────────────────┘   │
│           │              │          │                                 │
│  UDP:8898 │ 自动发现      │          │   UDP 广播: "NAVI_DISCOVER"      │
│           └──────────────┼──────────┼───────────────────────────────┘
│                          │          │
└──────────────────────────┘          └─────────────────────────────────┘
```

### 数据流说明

1. **高德地图车机版** 在导航/巡航时通过 `AUTONAVI_STANDARD_BROADCAST_SEND` 发送广播
2. **forwarding** 监听广播，解析所有导航字段，封装为 JSON
3. 通过 **TCP Server (端口 8899)** 推送 JSON 数据给所有已连接的接收端
4. **receive** 通过 TCP Client 接收 JSON，还原为高德标准广播格式
5. 接收端的第三方应用（如 Navi-Link）即可像本地高德地图一样获取导航数据

---

## 📡 支持的数据类型

| KEY_TYPE | 数据类型 | 包含内容 |
|:--------:|----------|----------|
| 10001 | 导航/巡航信息 | 转向图标、速度、限速、道路名、剩余距离/时间、ETA、GPS、出口、服务区、摄像头、红绿灯统计 |
| 60073 | 红绿灯 | 灯状态(红/绿)、方向、倒计时秒数、多灯列表 |
| 13012 | 车道线 | 车道数、各车道方向图标、推荐车道（**原始 JSON 透传**） |
| 13011 | TMC 路况 | 路径分段拥堵状态（畅通/缓行/拥堵/严重拥堵）（**原始 JSON 透传**） |
| 10019 | 昼夜模式 | 白天(37) / 夜晚(38) |

> **设计亮点**: 车道线和 TMC 数据采用「**原始 JSON 透传 + 摘要提取**」双重策略，确保与 Navi-Link 等第三方库完全兼容。

---

## 🚀 快速开始

### 1. 环境要求

- Android Studio Hedgehog (2023.1) 或更高版本
- JDK 17
- Gradle 8.2+
- Android SDK 34

### 2. 构建

```bash
# 构建 forwarding
cd forwarding
./gradlew assembleRelease

# 构建 receive
cd ../receive
./gradlew assembleRelease
```

### 3. 安装与使用

#### forwarding（安装在车机端）

1. 将 `forwarding/app/build/outputs/apk/release/app-release.apk` 安装到车机
2. 在车机上打开高德地图车机版
3. 打开 **Navi服务端** App，点击「启动服务」
4. 记下界面显示的 **本机 IP 地址**

#### receive（安装在接收端/仪表盘）

1. 将 `receive/app/build/outputs/apk/release/app-release.apk` 安装到接收端设备
2. 打开 **Navi接收端** App
3. 点击「搜索服务端」自动发现，或手动输入车机 IP
4. 连接成功后，接收端设备上的第三方应用即可收到导航数据

### 4. 开机自启（可选）

两个 App 均支持开机自启动：
- 在设置中开启「开机自启」开关
- 车机每次启动后会自动运行服务

---

## 🔧 forwarding - 技术细节

### 核心组件

| 组件 | 类型 | 职责 |
|------|------|------|
| `NaviServerService` | Foreground Service | 核心调度：注册广播接收器 → 解析数据 → TCP 转发 |
| `AmapNaviReceiver` | BroadcastReceiver | 监听 `AUTONAVI_STANDARD_BROADCAST_SEND` |
| `NaviDataParser` | Object | 解析 5 种 KEY_TYPE 的全部字段（532 行） |
| `NaviData` | Data Class | 完整导航数据模型 + JSON 序列化 |
| `TcpServer` | Class | 多客户端 TCP Server（端口 8899），支持心跳 |
| `DiscoveryService` | Class | UDP 自动发现（端口 8898） |
| `BootReceiver` | BroadcastReceiver | 开机自启 |
| `MainActivity` | Activity | 状态监控 + 配置界面 |

### 网络协议

- **TCP 端口**: `8899` — JSON 数据推送，每行一条，`\n` 分隔
- **UDP 端口**: `8898` — 自动发现协议
  - 请求: `NAVI_DISCOVER`
  - 响应: `NAVI_SERVER:IP:8899`
- **心跳**: 客户端发送 `PING`，服务端回复 `PONG`

### 保活策略

- ✅ 前台服务 (Foreground Service) + 常驻通知
- ✅ `START_STICKY` — 被杀后自动重启
- ✅ `PARTIAL_WAKE_LOCK` — 防止 CPU 休眠
- ✅ 开机自启 (`BOOT_COMPLETED`)

---

## 🔧 receive - 技术细节

### 核心组件

| 组件 | 类型 | 职责 |
|------|------|------|
| `MainActivity` | Activity | 主界面：设备搜索、TCP 连接管理、日志显示 |
| `LanScanner` | Object | UDP 局域网服务扫描 |
| `TcpClient` | Class | TCP 长连接客户端，自动重连 |
| `GaodeBroadcastSimulator` | Object | 核心引擎：JSON → 高德广播还原 |
| `NaviData` | Data Class | 导航数据模型（与服务端对称） |
| `KeepAliveService` | Foreground Service | 前台保活 |
| `BootReceiver` | BroadcastReceiver | 开机自启 |

### 关键特性

- **去重机制**: 红绿灯、车道线、TMC、昼夜模式均有变更检测，避免 Android 广播限流
- **数据嵌入**: 车道线和 TMC 原始 JSON 同时嵌入 10001 广播，确保 Navi-Link 稳定接收
- **自动重连**: TCP 断线后 1.5 秒自动重连
- **日志三模式**: 详细 / 简洁 / 关闭

---

## 📁 项目结构

```
AutoNavi-broadcast-forwarding-receive/
├── README.md                       # 本文件
├── forwarding/                     # Navi-Proxy 转发端
│   ├── app/
│   │   ├── src/main/
│   │   │   ├── AndroidManifest.xml
│   │   │   ├── java/com/byd/naviproxy/
│   │   │   │   ├── MainActivity.kt           # 主界面
│   │   │   │   ├── AmapNaviReceiver.kt       # 高德广播接收
│   │   │   │   ├── NaviDataParser.kt         # 数据解析引擎
│   │   │   │   ├── NaviData.kt               # 数据模型
│   │   │   │   ├── TcpServer.kt              # TCP 服务器
│   │   │   │   ├── NaviServerService.kt      # 前台服务
│   │   │   │   ├── DiscoveryService.kt       # UDP 发现
│   │   │   │   └── BootReceiver.kt           # 开机自启
│   │   │   └── res/
│   │   └── build.gradle.kts
│   └── build.gradle.kts
├── receive/                        # Navi接收端
│   ├── app/
│   │   ├── src/main/
│   │   │   ├── AndroidManifest.xml
│   │   │   ├── java/com/autonavi/testproxy/
│   │   │   │   ├── MainActivity.kt            # 主界面
│   │   │   │   ├── GaodeBroadcastSimulator.kt # 广播还原引擎
│   │   │   │   ├── NaviData.kt                # 数据模型
│   │   │   │   ├── TcpClient.kt               # TCP 客户端
│   │   │   │   ├── LanScanner.kt              # 局域网扫描
│   │   │   │   ├── KeepAliveService.kt        # 保活服务
│   │   │   │   └── BootReceiver.kt            # 开机自启
│   │   │   └── res/
│   │   └── build.gradle.kts
│   └── build.gradle.kts
└── .gitignore
```

---

## 🔌 网络要求

- 车机和接收端需在同一局域网（连接同一 WiFi 热点）
- 车机需开放 TCP 端口 `8899` 和 UDP 端口 `8898`
- 比亚迪 DiLink 系统默认无防火墙限制，无需额外配置

---

## 📄 兼容性

- **2024 款元 Plus 荣耀版 430 超越型** (DiLink 系统) ✅
- 高德地图车机版（需支持 `AUTONAVI_STANDARD_BROADCAST_SEND` 广播）
- 第三方 HUD/仪表盘应用兼容 Navi-Link（[shuhao1022/Navi-Link](https://github.com/shuhao1022/Navi-Link)）数据格式

---

## ⚠️ 注意事项

1. **安装权限**: 部分车机需通过 ADB 或工程模式安装第三方 APK
2. **权限授予**: 首次启动需手动授予通知权限（Android 13+）和前台服务权限
3. **电池优化**: 建议将两个 App 加入电池白名单，避免被系统休眠

---

## 📜 License

MIT License

Copyright (c) 2025 小可 (xiaoke.name)
