package com.autonavi.testproxy

/**
 * 导航数据模型 (对应 Navi服务端 发送的 JSON 格式，字段一一匹配)
 */
data class NaviData(
    val type: String = "",
    // 基础导航
    val naviType: Int = 0,
    val iconType: Int = -1,
    val segRemainDist: Int = 0,
    val routeRemainDist: Int = 0,
    val routeAllDist: Int = 0,          // 全程总距离(m)
    val routeRemainTime: Int = 0,
    val currentSpeed: Int = 0,
    val speedLimit: Int = 0,
    val currentRoadName: String = "",
    val nextRoadName: String = "",
    val routeRemainLightCount: Int = 0,
    val routeTotalLightCount: Int = 0,  // 全程红绿灯总数
    val exitName: String = "",
    val exitDirection: String = "",     // 出口方向
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val etaTime: String = "",
    val gpsSpeed: Int = 0,
    val carDirection: Int = -1,
    // 红绿灯
    val tlStatus: Int = -1,
    val tlDir: Int = -1,
    val tlCountdown: Int = 0,
    val tlList: List<TrafficLightItem> = emptyList(),
    // 车道线
    val laneCount: Int = 0,
    val laneInfoList: List<Int> = emptyList(),
    val laneActiveList: List<Int> = emptyList(),
    val laneRawJson: String = "",       // 车道线原始JSON (透传自NaviProxy)
    // TMC
    val tmcSegments: List<TmcSegment> = emptyList(),
    val tmcRawJson: String = "",        // TMC路况原始JSON (透传自NaviProxy)
    // 昼夜
    val isNightMode: Boolean = false,
    // 电子眼/违章摄像头
    val cameraType: Int = -1,
    val cameraDistance: Int = 0,
    val cameraSpeedLimit: Int = 0,
    val cameraList: List<CameraItem> = emptyList(),
    // 终点信息
    val destName: String = "",
    val destRemainDist: Int = 0,
    val destRemainTime: Int = 0,
    // 服务区
    val sapaName: String = "",
    val sapaDist: String = "",
    val nextSapaName: String = "",
    val nextSapaDist: String = "",
    val timestamp: Long = 0L
)

data class TrafficLightItem(
    val dir: Int = 0,
    val status: Int = -1,
    val cd: Int = 0
)

data class TmcSegment(
    val type: Int = 0,
    val length: Int = 0
)

data class CameraItem(
    val type: Int = 0,
    val distance: Int = 0,
    val speedLimit: Int = 0,
    val name: String = ""
)
