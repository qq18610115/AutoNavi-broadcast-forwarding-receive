package com.byd.naviproxy

import android.os.Bundle
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * 高德地图广播数据解析器 - 全面解析所有KEY_TYPE
 * 解析 AUTONAVI_STANDARD_BROADCAST_SEND 广播中的导航数据
 *
 * 参考: https://github.com/shuhao1022/Navi-Link
 */
object NaviDataParser {

    private const val TAG = "NaviDataParser"

    // 高德广播KEY_TYPE类型
    const val KEY_TYPE = "KEY_TYPE"
    const val TYPE_NAVI_INFO = 10001      // 导航/巡航信息 (含摄像头/终点/出口/服务区/红绿灯统计)
    const val TYPE_TRAFFIC_LIGHT = 60073  // 红绿灯数据
    const val TYPE_DAY_NIGHT = 10019      // 昼夜模式/前后台/导航巡航结束
    const val TYPE_TMC = 13011            // TMC路况
    const val TYPE_LANE = 13012           // 车道线指引

    // 广播Extra字段名 (参考: Navi-Link by shuhao1022)
    const val EXTRA_NAVI_TYPE = "EXTRA_STATE"
    const val EXTRA_ICON = "ICON"
    const val EXTRA_ICON_NEW = "NEW_ICON"
    const val EXTRA_SEG_REMAIN_DIST = "SEG_REMAIN_DIS_AUTO"    // String: "1.2公里"
    const val EXTRA_ROUTE_REMAIN_DIST = "ROUTE_REMAIN_DIS"     // Int: 米
    const val EXTRA_ROUTE_ALL_DIS = "ROUTE_ALL_DIS"            // Int: 全程总距离(米)
    const val EXTRA_ROUTE_REMAIN_DIST_STR = "ROUTE_REMAIN_DIS_AUTO" // String: "5.3公里"
    const val EXTRA_ROUTE_REMAIN_TIME = "ROUTE_REMAIN_TIME_AUTO"    // String: "15分钟"
    const val EXTRA_CUR_SPEED = "CUR_SPEED"                   // Int: km/h
    const val EXTRA_SPEED_LIMIT = "LIMITED_SPEED"             // Int: km/h
    const val EXTRA_CUR_ROAD_NAME = "CUR_ROAD_NAME"
    const val EXTRA_NEXT_ROAD_NAME = "NEXT_ROAD_NAME"
    const val EXTRA_ETA_TIME = "ETA_TEXT"                     // String: "14:30"
    const val EXTRA_LAT = "LAT"
    const val EXTRA_LNG = "LNG"
    const val EXTRA_CAR_DIRECTION = "CAR_DIRECTION"           // Int: 0-359

    // 红绿灯相关
    const val EXTRA_TL_STATUS = "trafficLightStatus"
    const val EXTRA_TL_DIR = "dir"
    const val EXTRA_TL_COUNTDOWN = "redLightCountDownSeconds" // Int: 秒
    const val EXTRA_TL_LIGHTS_JSON = "lightsData"             // JSONArray (巡航模式)

    // 车道线
    const val EXTRA_DRIVE_WAY = "EXTRA_DRIVE_WAY"

    // TMC路况
    const val EXTRA_TMC_SEGMENT = "EXTRA_TMC_SEGMENT"

    // 电子眼/摄像头
    const val EXTRA_CAMERA_TYPE = "CAMERA_TYPE"
    const val EXTRA_CAMERA_DISTANCE = "CAMERA_DIST"           // Int: 米
    const val EXTRA_CAMERA_SPEED = "CAMERA_SPEED"             // Int: km/h

    // 红绿灯统计
    const val EXTRA_TOTAL_LIGHT_NUM = "TRAFFIC_LIGHT_NUM"     // 全程红绿灯总数
    const val EXTRA_REMAIN_LIGHT_NUM = "routeRemainTrafficLightNum" // 剩余红绿灯数

    // 出口信息
    const val EXTRA_EXIT_NAME = "EXIT_NAME_INFO"
    const val EXTRA_EXIT_DIRECTION = "EXIT_DIRECTION_INFO"

    // 终点/目的地
    const val EXTRA_DEST_NAME = "endPOIName"

    // 服务区
    const val EXTRA_SAPA_NAME = "SAPA_NAME"
    const val EXTRA_SAPA_DIST = "SAPA_DIST_AUTO"
    const val EXTRA_NEXT_SAPA_NAME = "NEXT_SAPA_NAME"
    const val EXTRA_NEXT_SAPA_DIST = "NEXT_SAPA_DIST_AUTO"

    /**
     * 解析广播bundle中的导航数据
     * @param bundle 广播携带的extra数据
     * @param currentData 当前已有数据 (用于增量更新)
     * @return 更新后的导航数据
     */
    fun parse(bundle: Bundle?, currentData: NaviData): NaviData {
        bundle ?: return currentData

        val keyType = bundle.getInt(KEY_TYPE, -1)
        val data = currentData.copy()
        data.lastUpdateTime = System.currentTimeMillis()

        when (keyType) {
            TYPE_NAVI_INFO -> parseNaviInfo(bundle, data)
            TYPE_TRAFFIC_LIGHT -> parseTrafficLight(bundle, data)
            TYPE_LANE -> {
                Log.d(TAG, "收到车道线广播(13012), bundle keys: ${bundle.keySet()}")
                parseLaneInfo(bundle, data)
            }
            TYPE_TMC -> {
                Log.d(TAG, "收到TMC路况广播(13011), bundle keys: ${bundle.keySet()}")
                parseTmcInfo(bundle, data)
            }
            TYPE_DAY_NIGHT -> parseDayNight(bundle, data)
            else -> Log.w(TAG, "未知KEY_TYPE=$keyType, bundle keys: ${bundle.keySet()}")
        }

        return data
    }

    /**
     * 解析导航/巡航信息 (KEY_TYPE=10001)
     * 字段名参考: Navi-Link by shuhao1022
     * 该广播包含: 转向图标、速度、距离、道路名、摄像头、出口、终点、服务区、红绿灯统计
     */
    private fun parseNaviInfo(bundle: Bundle, data: NaviData) {
        // --- 转向图标 (NEW_ICON 优先, 回退 ICON) ---
        var icon = bundle.getInt(EXTRA_ICON_NEW, -1)
        if (icon <= 0) icon = bundle.getInt(EXTRA_ICON, -1)
        data.iconType = icon
        data.naviType = if (icon != 0) 1 else 0

        // --- 速度与限速 (均为Int) ---
        data.currentSpeed = bundle.getInt(EXTRA_CUR_SPEED, data.currentSpeed)
        data.speedLimit = bundle.getInt(EXTRA_SPEED_LIMIT, data.speedLimit)

        // --- 车辆方向 ---
        data.carDirection = bundle.getInt(EXTRA_CAR_DIRECTION, data.carDirection)

        // --- GPS坐标 ---
        data.lat = bundle.getDouble(EXTRA_LAT, data.lat)
        data.lng = bundle.getDouble(EXTRA_LNG, data.lng)

        // --- 道路名 ---
        data.currentRoadName = bundle.getString(EXTRA_CUR_ROAD_NAME) ?: data.currentRoadName
        data.nextRoadName = bundle.getString(EXTRA_NEXT_ROAD_NAME) ?: data.nextRoadName

        // --- 摄像头数据 (在10001内!) ---
        data.cameraType = bundle.getInt(EXTRA_CAMERA_TYPE, data.cameraType)
        data.cameraDistance = bundle.getInt(EXTRA_CAMERA_DISTANCE, data.cameraDistance)
        data.cameraSpeedLimit = bundle.getInt(EXTRA_CAMERA_SPEED, data.cameraSpeedLimit)

        // --- 红绿灯统计 (在10001内!) ---
        data.routeTotalLightCount = bundle.getInt(EXTRA_TOTAL_LIGHT_NUM, data.routeTotalLightCount)
        data.routeRemainLightCount = bundle.getInt(EXTRA_REMAIN_LIGHT_NUM, data.routeRemainLightCount)

        // --- 车道线数据 (兼容: 某些高德版本可能嵌入在10001里) ---
        val laneJson = bundle.getString(EXTRA_DRIVE_WAY)
        if (!laneJson.isNullOrEmpty()) {
            // 直接透传原始JSON
            data.laneRawJson = laneJson
            Log.d(TAG, "从10001中提取车道线原始JSON")
            // 尝试提取摘要
            try {
                val laneObj = JSONObject(laneJson)
                val lc = laneObj.optInt("drive_way_size", laneObj.optInt("drive_way_len", 0))
                if (lc > 0) {
                    data.laneCount = lc
                    val infoArr = laneObj.optJSONArray("drive_way_info")
                    if (infoArr != null) {
                        val icons = mutableListOf<Int>()
                        for (i in 0 until infoArr.length()) {
                            val item = infoArr.opt(i)
                            when (item) {
                                is JSONObject -> {
                                    val iconStr = item.optString("drive_way_lane_Back_icon", "")
                                    icons.add(iconStr.toIntOrNull() ?: 0)
                                }
                                is Int -> icons.add(item)
                                else -> icons.add(infoArr.optInt(i, 0))
                            }
                        }
                        data.laneInfoList = icons
                    }
                }
            } catch (_: Exception) {}
        }

        // --- TMC路况数据 (兼容: 某些高德版本可能嵌入在10001里) ---
        val tmcJson = bundle.getString(EXTRA_TMC_SEGMENT)
        if (!tmcJson.isNullOrEmpty()) {
            // 直接透传原始JSON
            data.tmcRawJson = tmcJson
            Log.d(TAG, "从10001中提取TMC原始JSON")
            // 尝试提取摘要
            try {
                val rootObj = JSONObject(tmcJson)
                val tmcInfoArr = rootObj.optJSONArray("tmc_info")
                if (tmcInfoArr != null && tmcInfoArr.length() > 0) {
                    val segments = mutableListOf<TmcSegment>()
                    for (i in 0 until tmcInfoArr.length()) {
                        val seg = tmcInfoArr.getJSONObject(i)
                        segments.add(TmcSegment(
                            type = seg.optInt("tmc_status", 0),
                            length = seg.optInt("tmc_segment_distance", 0)
                        ))
                    }
                    data.tmcSegments = segments
                }
            } catch (_: Exception) {
                try {
                    val tmcArr = JSONArray(tmcJson)
                    if (tmcArr.length() > 0) {
                        val segments = mutableListOf<TmcSegment>()
                        for (i in 0 until tmcArr.length()) {
                            val segObj = tmcArr.getJSONObject(i)
                            segments.add(TmcSegment(
                                type = segObj.optInt("type", segObj.optInt("status", 0)),
                                length = segObj.optInt("length", segObj.optInt("len", 0))
                            ))
                        }
                        data.tmcSegments = segments
                    }
                } catch (_: Exception) {}
            }
        }

        // --- 巡航模式 (icon==0): 仅以上字段有效 ---
        if (icon != 0) {
            // ===== 导航模式额外字段 =====

            // 段剩余距离: String "X.X公里" 或 "X米" → 解析为米
            data.segRemainDist = parseDistanceStr(
                bundle.getString(EXTRA_SEG_REMAIN_DIST)
            )

            // 全程剩余距离: Int(米) 优先, 回退 String 解析
            data.routeRemainDist = bundle.getInt(EXTRA_ROUTE_REMAIN_DIST, -1)
            if (data.routeRemainDist <= 0) {
                data.routeRemainDist = parseDistanceStr(
                    bundle.getString(EXTRA_ROUTE_REMAIN_DIST_STR)
                )
            }

            // 全程总距离: Int(米)
            data.routeAllDist = bundle.getInt(EXTRA_ROUTE_ALL_DIS, data.routeAllDist)

            // 全程剩余时间: String "XX分钟" → 解析为秒
            data.routeRemainTime = parseTimeStr(
                bundle.getString(EXTRA_ROUTE_REMAIN_TIME)
            )

            // ETA到达时间: String "HH:mm"
            data.etaTime = bundle.getString(EXTRA_ETA_TIME) ?: data.etaTime

            // 出口信息
            data.exitName = bundle.getString(EXTRA_EXIT_NAME) ?: data.exitName
            data.exitDirection = bundle.getString(EXTRA_EXIT_DIRECTION) ?: data.exitDirection

            // 目的地
            data.destName = bundle.getString(EXTRA_DEST_NAME) ?: data.destName

            // 服务区
            data.sapaName = bundle.getString(EXTRA_SAPA_NAME) ?: data.sapaName
            data.sapaDist = bundle.getString(EXTRA_SAPA_DIST) ?: data.sapaDist
            data.nextSapaName = bundle.getString(EXTRA_NEXT_SAPA_NAME) ?: data.nextSapaName
            data.nextSapaDist = bundle.getString(EXTRA_NEXT_SAPA_DIST) ?: data.nextSapaDist

            // 摄像头列表(如果有JSON)
            val cameraJson = bundle.getString("EXTRA_CAMERA_JSON")
            if (!cameraJson.isNullOrEmpty()) {
                try {
                    val arr = JSONArray(cameraJson)
                    val list = mutableListOf<CameraItem>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        list.add(CameraItem(
                            type = obj.optInt("type", obj.optInt("cameraType", 0)),
                            distance = obj.optInt("distance", obj.optInt("dist", 0)),
                            speedLimit = obj.optInt("speed", obj.optInt("speedLimit", 0)),
                            name = obj.optString("name", obj.optString("desc", ""))
                        ))
                    }
                    if (list.isNotEmpty()) data.cameraList = list
                } catch (_: Exception) {}
            }
            // 单摄像头兜底
            if (data.cameraList.isEmpty() && data.cameraType > 0) {
                data.cameraList = listOf(CameraItem(
                    type = data.cameraType,
                    distance = data.cameraDistance,
                    speedLimit = data.cameraSpeedLimit
                ))
            }
        }

        // 调试日志
        if (data.currentSpeed == 0 && data.routeRemainDist == 0) {
            val keys = bundle.keySet().joinToString(", ") { "$it=${bundle.get(it)}" }
            Log.w(TAG, "NAVI_INFO keys(debug): $keys")
        }

        Log.d(TAG, "导航: icon=$icon, speed=${data.currentSpeed}km/h, " +
            "limit=${data.speedLimit}, dist=${data.routeRemainDist}m, " +
            "camType=${data.cameraType}@${data.cameraDistance}m, " +
            "dest=${data.destName}, light=${data.routeRemainLightCount}/${data.routeTotalLightCount}")
    }

    /** 解析距离字符串: "1.2公里" → 1200, "350米" → 350 */
    private fun parseDistanceStr(str: String?): Int {
        if (str.isNullOrEmpty()) return 0
        return try {
            when {
                str.endsWith("公里") -> (str.removeSuffix("公里").toDouble() * 1000).toInt()
                str.endsWith("米") -> str.removeSuffix("米").toIntOrNull() ?: 0
                str.endsWith("km") -> (str.removeSuffix("km").toDouble() * 1000).toInt()
                str.endsWith("m") -> str.removeSuffix("m").toIntOrNull() ?: 0
                else -> str.toDoubleOrNull()?.toInt() ?: 0
            }
        } catch (_: Exception) { 0 }
    }

    /** 解析时间字符串: "15分钟" → 900(秒) */
    private fun parseTimeStr(str: String?): Int {
        if (str.isNullOrEmpty()) return 0
        return try {
            when {
                str.contains("小时") || str.contains("时") -> {
                    val parts = str.split("小时", "时")
                    val h = parts[0].toIntOrNull() ?: 0
                    val m = parts.getOrNull(1)?.removeSuffix("分钟")?.removeSuffix("分")?.trim()?.toIntOrNull() ?: 0
                    h * 3600 + m * 60
                }
                str.endsWith("分钟") -> (str.removeSuffix("分钟").toIntOrNull() ?: 0) * 60
                str.endsWith("分") -> (str.removeSuffix("分").toIntOrNull() ?: 0) * 60
                str.endsWith("秒") -> str.removeSuffix("秒").toIntOrNull() ?: 0
                else -> str.toDoubleOrNull()?.toInt() ?: 0
            }
        } catch (_: Exception) { 0 }
    }

    /**
     * 解析红绿灯数据 (KEY_TYPE=60073)
     * 导航模式: trafficLightStatus, dir, redLightCountDownSeconds
     * 巡航模式: lightsData (JSONArray)
     */
    private fun parseTrafficLight(bundle: Bundle, data: NaviData) {
        data.trafficLightStatus = bundle.getInt(EXTRA_TL_STATUS, data.trafficLightStatus)
        data.trafficLightDir = bundle.getInt(EXTRA_TL_DIR, data.trafficLightDir)
        data.trafficLightCountdown = bundle.getInt(EXTRA_TL_COUNTDOWN, data.trafficLightCountdown)

        // 巡航模式多灯数据
        val lightsData = bundle.getString(EXTRA_TL_LIGHTS_JSON)
        if (!lightsData.isNullOrEmpty()) {
            try {
                val arr = JSONArray(lightsData)
                val list = mutableListOf<TrafficLightItem>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    list.add(TrafficLightItem(
                        direction = obj.optInt("dir", obj.optInt("direction", 0)),
                        status = obj.optInt("status", obj.optInt("trafficLightStatus", -1)),
                        countdown = obj.optInt("cd", obj.optInt("redLightCountDownSeconds", 0))
                    ))
                }
                if (list.isNotEmpty()) data.trafficLightList = list
            } catch (e: Exception) {
                Log.w(TAG, "解析红绿灯列表失败: $lightsData", e)
            }
        }
    }

    /**
     * 解析车道线指引 (KEY_TYPE=13012)
     * 参考: Navi-Link by shuhao1022 → LaneLineView.java
     * 
     * 真实高德JSON格式 (EXTRA_DRIVE_WAY):
     *   {"drive_way_enabled":true, "drive_way_size":3,
     *    "drive_way_info":[{"drive_way_number":0,"drive_way_lane_Back_icon":"1"},...]}
     * 
     * 核心策略：直接透传原始JSON，不做解析重构。
     * navi-link的LaneLineView有自己的解析逻辑，必须接收原始格式。
     */
    private fun parseLaneInfo(bundle: Bundle, data: NaviData) {
        val driveWayJson = bundle.getString(EXTRA_DRIVE_WAY)
        if (driveWayJson.isNullOrEmpty()) {
            Log.w(TAG, "车道线广播(13012)缺少 EXTRA_DRIVE_WAY 字段! bundle keys: ${bundle.keySet().joinToString()}")
            return
        }
        // 直接透传原始JSON
        data.laneRawJson = driveWayJson
        Log.i(TAG, "车道线原始JSON: ${driveWayJson.take(200)}")

        // 同时尝试提取摘要信息 (用于预览显示，非关键路径)
        try {
            val obj = JSONObject(driveWayJson)
            data.laneCount = obj.optInt("drive_way_size", obj.optInt("drive_way_len", 0))
            val infoArr = obj.optJSONArray("drive_way_info")
            if (infoArr != null && infoArr.length() > 0) {
                // 尝试提取图标编号 (drive_way_lane_Back_icon)
                val icons = mutableListOf<Int>()
                for (i in 0 until infoArr.length()) {
                    val item = infoArr.opt(i)
                    when (item) {
                        is JSONObject -> {
                            val iconStr = item.optString("drive_way_lane_Back_icon", "")
                            icons.add(iconStr.toIntOrNull() ?: 0)
                        }
                        is Int -> icons.add(item)
                        else -> icons.add(infoArr.optInt(i, 0))
                    }
                }
                if (data.laneCount == 0) data.laneCount = icons.size
                data.laneInfoList = icons
            }
            Log.d(TAG, "车道线摘要: count=${data.laneCount}, icons=${data.laneInfoList}")
        } catch (e: Exception) {
            Log.w(TAG, "车道线摘要提取失败(原始JSON已透传): ${e.message}")
        }
    }

    /**
     * 解析TMC路况 (KEY_TYPE=13011)
     * 参考: Navi-Link by shuhao1022 → TmcProgressBar.java
     * 
     * 真实高德JSON格式 (EXTRA_TMC_SEGMENT):
     *   {"total_distance":5200, "finish_distance":1200,
     *    "tmc_info":[{"tmc_status":1,"tmc_segment_distance":800},...]}
     * 
     * 核心策略：直接透传原始JSON，不做解析重构。
     * navi-link的TmcProgressBar有自己的解析逻辑，必须接收原始格式。
     */
    private fun parseTmcInfo(bundle: Bundle, data: NaviData) {
        val tmcJson = bundle.getString(EXTRA_TMC_SEGMENT)
        if (tmcJson.isNullOrEmpty()) {
            Log.w(TAG, "TMC路况广播(13011)缺少 EXTRA_TMC_SEGMENT 字段! bundle keys: ${bundle.keySet().joinToString()}")
            return
        }
        // 直接透传原始JSON
        data.tmcRawJson = tmcJson
        Log.i(TAG, "TMC原始JSON: ${tmcJson.take(200)}")

        // 同时尝试提取摘要信息 (用于预览显示，非关键路径)
        try {
            val rootObj = JSONObject(tmcJson)
            val tmcInfoArr = rootObj.optJSONArray("tmc_info")
            if (tmcInfoArr != null && tmcInfoArr.length() > 0) {
                val segments = mutableListOf<TmcSegment>()
                for (i in 0 until tmcInfoArr.length()) {
                    val seg = tmcInfoArr.getJSONObject(i)
                    segments.add(TmcSegment(
                        type = seg.optInt("tmc_status", 0),
                        length = seg.optInt("tmc_segment_distance", 0)
                    ))
                }
                data.tmcSegments = segments
                Log.d(TAG, "TMC摘要: ${segments.size}段, ${segments.map { "(${it.type},${it.length}m)" }}")
            }
        } catch (e: Exception) {
            // 也尝试直接JSONArray格式 (兼容旧版或不同实现)
            try {
                val arr = JSONArray(tmcJson)
                val segments = mutableListOf<TmcSegment>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    segments.add(TmcSegment(
                        type = obj.optInt("type", obj.optInt("status", obj.optInt("state", 0))),
                        length = obj.optInt("length", obj.optInt("len", obj.optInt("dist", 0)))
                    ))
                }
                data.tmcSegments = segments
                Log.d(TAG, "TMC摘要(数组格式): ${segments.size}段")
            } catch (e2: Exception) {
                Log.w(TAG, "TMC摘要提取失败(原始JSON已透传): ${e2.message}")
            }
        }
    }

    /**
     * 解析昼夜模式 (KEY_TYPE=10019)
     * EXTRA_STATE: 37=白天, 38=夜晚
     */
    private fun parseDayNight(bundle: Bundle, data: NaviData) {
        val state = bundle.getInt("EXTRA_STATE", -1)
        data.isNightMode = (state == 38)
    }

    /**
     * 高德转向图标映射到我们的箭头类型
     * 便于仪表盘统一渲染
     */
    fun mapGaoDeIconToArrow(icon: Int): Int = when (icon) {
        // 靠左
        1, 2, 3, 4, 5, 6, 7, 8 -> 4
        // 靠右
        9, 10, 11, 12, 13, 14, 15, 16 -> 5
        // 左转
        17, 18, 19, 20, 21, 22, 23, 24, 25 -> 1
        // 右转
        26, 27, 28, 29, 30, 31, 32, 33, 34 -> 2
        // 左前方
        35, 36, 37, 38, 39, 40, 41, 42 -> 6
        // 右前方
        43, 44, 45, 46, 47, 48, 49, 50 -> 7
        // 左后方调头
        51, 52, 53, 54 -> 3
        // 右后方调头
        55, 56, 57, 58 -> 3
        // 直行
        59, 60, 61, 62, 63, 64, 65, 66, 67 -> 0
        0 -> 0
        else -> icon
    }

    /**
     * 获取摄像头类型的中文描述
     */
    fun getCameraTypeName(type: Int): String = when (type) {
        1 -> "超速抓拍"
        2 -> "变道抓拍"
        3 -> "闯红灯抓拍"
        4 -> "限速抓拍"
        5 -> "非机动车道"
        6 -> "违停抓拍"
        7 -> "公交车道"
        8 -> "应急车道"
        9 -> "压线抓拍"
        10 -> "其他抓拍"
        else -> "未知($type)"
    }

    /**
     * 获取事件类型中文描述
     */
    fun getEventTypeName(type: Int): String = when (type) {
        1 -> "事故"
        2 -> "施工"
        3 -> "管制"
        4 -> "拥堵"
        5 -> "封路"
        6 -> "其他"
        else -> "未知"
    }
}
