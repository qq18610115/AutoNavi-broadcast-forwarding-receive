package com.byd.naviproxy

import org.json.JSONArray
import org.json.JSONObject

/**
 * 导航数据模型 - 全面覆盖高德广播所有数据类型
 * 同时用于本地存储和JSON序列化传输给接收端/仪表盘
 */
data class NaviData(
    // === 导航基础信息 (KEY_TYPE=10001) ===
    var naviType: Int = 0,              // 0=巡航, 1=导航
    var iconType: Int = -1,             // 转向图标 (高德原始值 0-67)
    var iconTypeNew: Int = -1,          // 转向图标(新)
    var segRemainDist: Int = 0,         // 当前路段剩余距离(m)
    var routeRemainDist: Int = 0,       // 全程剩余距离(m)
    var routeAllDist: Int = 0,          // 全程总距离(m)
    var routeRemainTime: Int = 0,       // 全程剩余时间(秒)
    var currentSpeed: Int = 0,          // 当前速度(km/h)
    var speedLimit: Int = 0,           // 当前路段限速
    var currentRoadName: String = "",   // 当前道路名称
    var nextRoadName: String = "",      // 下一条道路名称
    var routeRemainLightCount: Int = 0, // 剩余红绿灯数 (routeRemainTrafficLightNum)
    var routeTotalLightCount: Int = 0,  // 全程红绿灯总数 (TRAFFIC_LIGHT_NUM)
    var exitName: String = "",          // 出口名称
    var exitDirection: String = "",     // 出口方向
    var lat: Double = 0.0,
    var lng: Double = 0.0,
    var etaTime: String = "",           // 预计到达时间
    var gpsSpeed: Int = 0,              // GPS速度(km/h)
    var carDirection: Int = -1,         // 车辆行驶方向/角度 (0-359, -1=未知)

    // === 红绿灯数据 (KEY_TYPE=60073) ===
    var trafficLightStatus: Int = -1,   // 灯状态 (1=绿 4=红)
    var trafficLightDir: Int = -1,      // 方向 (1=直行 2=左 3=右 4=调头)
    var trafficLightCountdown: Int = 0, // 倒计时(秒)
    var trafficLightList: List<TrafficLightItem> = emptyList(),

    // === 车道线 (KEY_TYPE=13012) ===
    var laneCount: Int = 0,             // 车道总数 (从原始JSON推断，非高德原始字段)
    var laneInfoList: List<Int> = emptyList(), // 车道方向列表
    var laneActiveList: List<Int> = emptyList(), // 推荐车道列表
    var laneRawJson: String = "",       // 车道线原始JSON (透传，navi-link真实格式)

    // === TMC路况 (KEY_TYPE=13011) ===
    var tmcSegments: List<TmcSegment> = emptyList(),
    var tmcRawJson: String = "",        // TMC路况原始JSON (透传，navi-link真实格式)

    // === 昼夜模式 (KEY_TYPE=10019) ===
    var isNightMode: Boolean = false,

    // === 电子眼/违章摄像头 (KEY_TYPE=10001内置) ===
    var cameraType: Int = -1,
    var cameraDistance: Int = 0,        // 距离(米)
    var cameraSpeedLimit: Int = 0,      // 该摄像头限速值
    var cameraList: List<CameraItem> = emptyList(),

    // === 终点信息 (KEY_TYPE=10020) ===
    var destName: String = "",          // 目的地名称
    var destRemainDist: Int = 0,        // 到目的地距离(m)
    var destRemainTime: Int = 0,        // 到目的地时间(秒)

    // === 服务区 (KEY_TYPE=10001内置) ===
    var sapaName: String = "",          // 当前服务区名称
    var sapaDist: String = "",          // 当前服务区距离(文本)
    var nextSapaName: String = "",      // 下一个服务区名称
    var nextSapaDist: String = "",      // 下一个服务区距离(文本)

    // === 交通事件 (KEY_TYPE=10034) ===
    var eventType: Int = -1,
    var eventDistance: Int = 0,
    var eventDesc: String = "",

    // 最后更新时间
    var lastUpdateTime: Long = 0L
) {
    /**
     * 序列化为JSON，用于TCP传输给接收端/仪表盘
     * 字段名与JSON key一一对应，接收端使用相同key解析
     */
    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("type", "navi_data")
            // 基础导航
            put("naviType", naviType)
            put("iconType", iconType)
            put("segRemainDist", segRemainDist)
            put("routeRemainDist", routeRemainDist)
            put("routeAllDist", routeAllDist)
            put("routeRemainTime", routeRemainTime)
            put("currentSpeed", currentSpeed)
            put("speedLimit", speedLimit)
            put("currentRoadName", currentRoadName)
            put("nextRoadName", nextRoadName)
            put("routeRemainLightCount", routeRemainLightCount)
            put("routeTotalLightCount", routeTotalLightCount)
            put("exitName", exitName)
            put("exitDirection", exitDirection)
            put("lat", lat)
            put("lng", lng)
            put("etaTime", etaTime)
            put("gpsSpeed", gpsSpeed)
            put("carDirection", carDirection)

            // 红绿灯
            put("tlStatus", trafficLightStatus)
            put("tlDir", trafficLightDir)
            put("tlCountdown", trafficLightCountdown)
            if (trafficLightList.isNotEmpty()) {
                val arr = JSONArray()
                trafficLightList.forEach { arr.put(it.toJson()) }
                put("tlList", arr)
            }

            // 车道线 (保留兼容字段 + 新增原始JSON透传)
            put("laneCount", laneCount)
            put("laneInfoList", JSONArray(laneInfoList))
            put("laneActiveList", JSONArray(laneActiveList))
            if (laneRawJson.isNotEmpty()) {
                put("laneRawJson", laneRawJson)
            }

            // 路况 (保留兼容字段 + 新增原始JSON透传)
            if (tmcSegments.isNotEmpty()) {
                val arr = JSONArray()
                tmcSegments.forEach { arr.put(it.toJson()) }
                put("tmcSegments", arr)
            }
            if (tmcRawJson.isNotEmpty()) {
                put("tmcRawJson", tmcRawJson)
            }

            put("isNightMode", isNightMode)

            // 电子眼/违章摄像头
            put("cameraType", cameraType)
            put("cameraDistance", cameraDistance)
            put("cameraSpeedLimit", cameraSpeedLimit)
            if (cameraList.isNotEmpty()) {
                val arr = JSONArray()
                cameraList.forEach { arr.put(it.toJson()) }
                put("cameraList", arr)
            }

            // 终点信息
            put("destName", destName)
            put("destRemainDist", destRemainDist)
            put("destRemainTime", destRemainTime)

            // 服务区
            put("sapaName", sapaName)
            put("sapaDist", sapaDist)
            put("nextSapaName", nextSapaName)
            put("nextSapaDist", nextSapaDist)

            // 交通事件
            put("eventType", eventType)
            put("eventDistance", eventDistance)
            put("eventDesc", eventDesc)

            put("timestamp", lastUpdateTime)
        }
    }

    /**
     * 转为JSON字符串 (带换行分隔符，用于TCP流传输)
     */
    fun toJsonString(): String = toJson().toString() + "\n"
}

/**
 * 红绿灯单项数据
 */
data class TrafficLightItem(
    val direction: Int,      // 方向
    val status: Int,         // 灯状态 (1=绿 4=红)
    val countdown: Int       // 倒计时(秒)
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("dir", direction)
        put("status", status)
        put("cd", countdown)
    }
}

/**
 * TMC路况分段
 */
data class TmcSegment(
    val type: Int,           // 0=畅通 1=缓行 2=拥堵 3=严重拥堵 4=未知
    val length: Int          // 该段长度(米)
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        put("length", length)
    }
}

/**
 * 违章摄像头/电子眼信息
 */
data class CameraItem(
    val type: Int,           // 摄像头类型 (1-10)
    val distance: Int,       // 距离(米)
    val speedLimit: Int,     // 该摄像头限速(0=不涉及限速)
    val name: String = ""    // 描述名称
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        put("distance", distance)
        put("speedLimit", speedLimit)
        put("name", name)
    }
}
