package com.autonavi.testproxy

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * 高德地图广播模拟器 - 使用真实高德广播Key还原所有广播
 *
 * 将 Navi服务端 的 TCP JSON 数据还原为高德地图广播格式
 * 广播 Action: AUTONAVI_STANDARD_BROADCAST_SEND
 *
 * 参考: https://github.com/shuhao1022/Navi-Link
 * 真实KEY_TYPE: 10001(导航/巡航), 60073(红绿灯), 13012(车道线), 13011(TMC), 10019(昼夜)
 * 注意: 摄像头/终点/出口/服务区/红绿灯统计 都嵌入在10001内，不是独立广播!
 */
object GaodeBroadcastSimulator {

    private const val TAG = "GaodeSim"

    // 高德广播 Action
    const val ACTION_AMAP_BROADCAST = "AUTONAVI_STANDARD_BROADCAST_SEND"

    // 真实存在的KEY_TYPE (只有这5种!)
    const val KEY_TYPE = "KEY_TYPE"
    const val TYPE_NAVI_INFO = 10001       // 导航/巡航 (含摄像头/终点/出口/服务区/红绿灯统计)
    const val TYPE_TRAFFIC_LIGHT = 60073   // 红绿灯
    const val TYPE_LANE = 13012            // 车道线
    const val TYPE_TMC = 13011             // TMC路况
    const val TYPE_DAY_NIGHT = 10019       // 昼夜模式

    // ============================================================
    // 持久化缓存：车道线和TMC原始JSON透传，不解析重构
    // 解决: 高德13012/13011广播频率低，必须嵌入10001确保navi-link收到
    // navi-link的LaneLineView和TmcProgressBar有独立的JSON解析，必须接收原始格式
    // ============================================================
    private var cachedLaneRawJson: String = ""
    private var cachedTmcRawJson: String = ""
    // 去重：仅当数据变化时才发送独立广播，避免Android广播限流
    private var lastSentLaneRawJson: String = ""
    private var lastSentTmcRawJson: String = ""
    private var lastSentTlFingerprint: String = ""      // 红绿灯状态指纹(status|countdown|dir|tlList)
    private var lastSentIsNightMode: Boolean? = null     // 昼夜模式去重
    // 摘要信息 (仅用于日志/预览)
    private var cachedLaneCount: Int = 0
    private var cachedLaneInfoList: List<Int> = emptyList()

    // ============================================================
    // 广播Extra字段名 (与真实高德广播完全一致)
    // ============================================================

    // --- 10001 导航/巡航 ---
    private const val EXTRA_STATE = "EXTRA_STATE"
    private const val EXTRA_ICON = "ICON"
    private const val EXTRA_NEW_ICON = "NEW_ICON"
    private const val EXTRA_SEG_REMAIN_DIST = "SEG_REMAIN_DIS_AUTO"      // String: "1.2公里"
    private const val EXTRA_ROUTE_REMAIN_DIST = "ROUTE_REMAIN_DIS"       // Int: 米
    private const val EXTRA_ROUTE_ALL_DIS = "ROUTE_ALL_DIS"              // Int: 总距离
    private const val EXTRA_ROUTE_REMAIN_DIST_STR = "ROUTE_REMAIN_DIS_AUTO" // String
    private const val EXTRA_ROUTE_REMAIN_TIME = "ROUTE_REMAIN_TIME_AUTO" // String: "15分钟"
    private const val EXTRA_CUR_SPEED = "CUR_SPEED"                     // Int: km/h
    private const val EXTRA_SPEED_LIMIT = "LIMITED_SPEED"               // Int: km/h
    private const val EXTRA_CUR_ROAD_NAME = "CUR_ROAD_NAME"
    private const val EXTRA_NEXT_ROAD_NAME = "NEXT_ROAD_NAME"
    private const val EXTRA_ETA_TIME = "ETA_TEXT"                       // String: "14:30"
    private const val EXTRA_LAT = "LAT"
    private const val EXTRA_LNG = "LNG"
    private const val EXTRA_CAR_DIRECTION = "CAR_DIRECTION"

    // 摄像头 (10001内嵌)
    private const val EXTRA_CAMERA_TYPE = "CAMERA_TYPE"
    private const val EXTRA_CAMERA_DIST = "CAMERA_DIST"                 // Int: 米
    private const val EXTRA_CAMERA_SPEED = "CAMERA_SPEED"

    // 红绿灯统计 (10001内嵌)
    private const val EXTRA_TOTAL_LIGHT_NUM = "TRAFFIC_LIGHT_NUM"       // 全程红绿灯总数
    private const val EXTRA_REMAIN_LIGHT_NUM = "routeRemainTrafficLightNum" // 剩余红绿灯数

    // 出口 (10001内嵌)
    private const val EXTRA_EXIT_NAME = "EXIT_NAME_INFO"
    private const val EXTRA_EXIT_DIRECTION = "EXIT_DIRECTION_INFO"

    // 终点 (10001内嵌)
    private const val EXTRA_DEST_NAME = "endPOIName"

    // 服务区 (10001内嵌)
    private const val EXTRA_SAPA_NAME = "SAPA_NAME"
    private const val EXTRA_SAPA_DIST = "SAPA_DIST_AUTO"
    private const val EXTRA_NEXT_SAPA_NAME = "NEXT_SAPA_NAME"
    private const val EXTRA_NEXT_SAPA_DIST = "NEXT_SAPA_DIST_AUTO"

    // --- 60073 红绿灯 ---
    private const val EXTRA_TL_STATUS = "trafficLightStatus"
    private const val EXTRA_TL_DIR = "dir"
    private const val EXTRA_TL_COUNTDOWN = "redLightCountDownSeconds"
    private const val EXTRA_TL_LIGHTS_JSON = "lightsData"

    // --- 13012 车道线 ---
    private const val EXTRA_DRIVE_WAY = "EXTRA_DRIVE_WAY"

    // --- 13011 TMC ---
    private const val EXTRA_TMC_SEGMENT = "EXTRA_TMC_SEGMENT"

    // --- 10019 昼夜 ---
    // EXTRA_STATE: 37=白天, 38=夜晚

    /**
     * 处理从 Navi服务端 接收到的 JSON 数据，构造并发送高德广播
     * @return Pair(广播描述列表, 实际发送的广播次数)
     */
    fun processAndBroadcast(context: Context, jsonStr: String): Pair<List<String>, Int> {
        val results = mutableListOf<String>()
        var actualSendCount = 0
        try {
            val obj = JSONObject(jsonStr)
            val type = obj.optString("type", "")
            if (type != "navi_data") return Pair(results, 0)

            val data = parseJsonToNaviData(obj)

            // 更新缓存：车道线和TMC原始JSON透传，始终保持最新值
            if (data.laneRawJson.isNotEmpty()) {
                cachedLaneRawJson = data.laneRawJson
                cachedLaneCount = data.laneCount
                cachedLaneInfoList = data.laneInfoList
                Log.d(TAG, "缓存车道线: count=${data.laneCount} rawJson=${data.laneRawJson.take(60)}...")
            }
            if (data.tmcRawJson.isNotEmpty()) {
                cachedTmcRawJson = data.tmcRawJson
                Log.d(TAG, "缓存TMC: rawJson=${data.tmcRawJson.take(60)}...")
            }

            // 构造包含所有数据的合并对象（用缓存原始JSON填充可能缺失的字段）
            val mergedData = data.copy(
                laneRawJson = if (data.laneRawJson.isNotEmpty()) data.laneRawJson else cachedLaneRawJson,
                laneCount = if (data.laneCount > 0) data.laneCount else cachedLaneCount,
                laneInfoList = if (data.laneInfoList.isNotEmpty()) data.laneInfoList else cachedLaneInfoList,
                tmcRawJson = if (data.tmcRawJson.isNotEmpty()) data.tmcRawJson else cachedTmcRawJson,
                tmcSegments = if (data.tmcSegments.isNotEmpty()) data.tmcSegments else emptyList()
            )

            // 1. 发送导航/巡航信息 (KEY_TYPE=10001) — 包含所有内嵌数据(含车道+TMC)
            sendNaviInfo(context, mergedData)
            actualSendCount++
            val naviDesc = buildString {
                if (data.iconType > 0) append("icon=$data.iconType ")
                append("speed=${data.currentSpeed}")
                if (data.routeRemainDist > 0) append(" dist=${data.routeRemainDist}m")
                if (data.cameraType > 0) append(" camType=${data.cameraType}@${data.cameraDistance}m")
                if (data.destName.isNotEmpty()) append(" dest=${data.destName}")
            }
            results.add("导航信息: $naviDesc")

            // 2. 发送红绿灯数据 (KEY_TYPE=60073) — 仅数据变化时发送，避免高频重复广播被系统限流
            val tlFingerprint = if (data.tlList.isNotEmpty()) {
                "L|${data.tlList.joinToString(",") { "${it.dir},${it.status},${it.cd}" }}"
            } else {
                "S|${data.tlStatus}|${data.tlDir}|${data.tlCountdown}"
            }
            val hasTlData = data.tlStatus > 0 || data.tlCountdown > 0 || data.tlList.isNotEmpty()
            if (hasTlData && tlFingerprint != lastSentTlFingerprint) {
                lastSentTlFingerprint = tlFingerprint
                sendTrafficLight(context, data)
                actualSendCount++
                val tlDesc = if (data.tlList.isNotEmpty()) {
                    "巡航${data.tlList.size}灯"
                } else {
                    "status=${data.tlStatus} countdown=${data.tlCountdown}s"
                }
                results.add("红绿灯: $tlDesc [变更]")
            } else if (hasTlData) {
                results.add("红绿灯: [未变更]")
            }

            // 3. 发送车道线 (KEY_TYPE=13012) — 仅数据变化时发送，避免高频重复广播被系统限流
            val currentLaneJson = mergedData.laneRawJson
            if (currentLaneJson.isNotEmpty() && currentLaneJson != lastSentLaneRawJson) {
                lastSentLaneRawJson = currentLaneJson
                sendLaneInfo(context, mergedData)
                actualSendCount++
                results.add("车道线: count=${mergedData.laneCount} [变更]")
            } else if (currentLaneJson.isNotEmpty()) {
                results.add("车道线: count=${mergedData.laneCount} [已嵌入10001]")
            }

            // 4. 发送TMC路况 (KEY_TYPE=13011) — 仅数据变化时发送，避免高频重复广播被系统限流
            val currentTmcJson = mergedData.tmcRawJson
            if (currentTmcJson.isNotEmpty() && currentTmcJson != lastSentTmcRawJson) {
                lastSentTmcRawJson = currentTmcJson
                sendTmcInfo(context, mergedData)
                actualSendCount++
                results.add("TMC路况: [变更]")
            } else if (currentTmcJson.isNotEmpty()) {
                results.add("TMC路况: [已嵌入10001]")
            }

            // 5. 发送昼夜模式 (KEY_TYPE=10019) — 仅数据变化时发送
            if (data.isNightMode != lastSentIsNightMode) {
                lastSentIsNightMode = data.isNightMode
                sendDayNight(context, data)
                actualSendCount++
                results.add("昼夜: ${if (data.isNightMode) "夜晚" else "白天"} [变更]")
            } else {
                results.add("昼夜: [未变更]")
            }

        } catch (e: Exception) {
            Log.e(TAG, "处理广播数据失败", e)
            results.add("错误: ${e.message}")
        }
        return Pair(results, actualSendCount)
    }

    private fun parseJsonToNaviData(obj: JSONObject): NaviData {
        return NaviData(
            type = obj.optString("type", "navi_data"),
            naviType = obj.optInt("naviType", 0),
            iconType = obj.optInt("iconType", -1),
            segRemainDist = obj.optInt("segRemainDist", 0),
            routeRemainDist = obj.optInt("routeRemainDist", 0),
            routeAllDist = obj.optInt("routeAllDist", 0),
            routeRemainTime = obj.optInt("routeRemainTime", 0),
            currentSpeed = obj.optInt("currentSpeed", 0),
            speedLimit = obj.optInt("speedLimit", 0),
            currentRoadName = obj.optString("currentRoadName", ""),
            nextRoadName = obj.optString("nextRoadName", ""),
            routeRemainLightCount = obj.optInt("routeRemainLightCount", 0),
            routeTotalLightCount = obj.optInt("routeTotalLightCount", 0),
            exitName = obj.optString("exitName", ""),
            exitDirection = obj.optString("exitDirection", ""),
            lat = obj.optDouble("lat", 0.0),
            lng = obj.optDouble("lng", 0.0),
            etaTime = obj.optString("etaTime", ""),
            gpsSpeed = obj.optInt("gpsSpeed", 0),
            carDirection = obj.optInt("carDirection", -1),
            tlStatus = obj.optInt("tlStatus", -1),
            tlDir = obj.optInt("tlDir", -1),
            tlCountdown = obj.optInt("tlCountdown", 0),
            tlList = parseTrafficLightList(obj.optJSONArray("tlList")),
            laneCount = obj.optInt("laneCount", 0),
            laneInfoList = jsonArrayToIntList(obj.optJSONArray("laneInfoList")),
            laneActiveList = jsonArrayToIntList(obj.optJSONArray("laneActiveList")),
            laneRawJson = obj.optString("laneRawJson", ""),
            tmcSegments = parseTmcSegments(obj.optJSONArray("tmcSegments")),
            tmcRawJson = obj.optString("tmcRawJson", ""),
            isNightMode = obj.optBoolean("isNightMode", false),
            cameraType = obj.optInt("cameraType", -1),
            cameraDistance = obj.optInt("cameraDistance", 0),
            cameraSpeedLimit = obj.optInt("cameraSpeedLimit", 0),
            cameraList = parseCameraList(obj.optJSONArray("cameraList")),
            destName = obj.optString("destName", ""),
            destRemainDist = obj.optInt("destRemainDist", 0),
            destRemainTime = obj.optInt("destRemainTime", 0),
            sapaName = obj.optString("sapaName", ""),
            sapaDist = obj.optString("sapaDist", ""),
            nextSapaName = obj.optString("nextSapaName", ""),
            nextSapaDist = obj.optString("nextSapaDist", ""),
            timestamp = obj.optLong("timestamp", 0L)
        )
    }

    private fun jsonArrayToIntList(arr: JSONArray?): List<Int> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { arr.optInt(it, 0) }
    }

    private fun parseTrafficLightList(arr: JSONArray?): List<TrafficLightItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            TrafficLightItem(
                dir = obj.optInt("dir", 0),
                status = obj.optInt("status", -1),
                cd = obj.optInt("cd", 0)
            )
        }
    }

    private fun parseTmcSegments(arr: JSONArray?): List<TmcSegment> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            TmcSegment(type = obj.optInt("type", 0), length = obj.optInt("length", 0))
        }
    }

    private fun parseCameraList(arr: JSONArray?): List<CameraItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { i ->
            val obj = arr.getJSONObject(i)
            CameraItem(
                type = obj.optInt("type", 0),
                distance = obj.optInt("distance", 0),
                speedLimit = obj.optInt("speedLimit", 0),
                name = obj.optString("name", "")
            )
        }
    }

    // ============================================================
    // 各类型广播构造方法 (Key名称与真实高德广播完全一致)
    // ============================================================

    /**
     * KEY_TYPE=10001: 导航/巡航信息
     * 包含: 转向图标、速度、距离、道路名、摄像头、出口、终点、服务区、红绿灯统计
     */
    private fun sendNaviInfo(context: Context, data: NaviData) {
        val bundle = Bundle().apply {
            putInt(KEY_TYPE, TYPE_NAVI_INFO)
            putInt(EXTRA_STATE, data.naviType)

            // --- 转向图标: NEW_ICON优先 ---
            putInt(EXTRA_ICON, data.iconType)
            putInt(EXTRA_NEW_ICON, data.iconType)   // 兼容新旧

            // --- 速度与限速 ---
            putInt(EXTRA_CUR_SPEED, data.currentSpeed)
            putInt(EXTRA_SPEED_LIMIT, data.speedLimit)

            // --- 车辆方向 ---
            putInt(EXTRA_CAR_DIRECTION, data.carDirection)

            // --- GPS坐标 ---
            putDouble(EXTRA_LAT, data.lat)
            putDouble(EXTRA_LNG, data.lng)

            // --- 道路名 ---
            putString(EXTRA_CUR_ROAD_NAME, data.currentRoadName)
            putString(EXTRA_NEXT_ROAD_NAME, data.nextRoadName)

            // --- 内嵌: 摄像头 (真实高德在10001里!) ---
            putInt(EXTRA_CAMERA_TYPE, data.cameraType)
            putInt(EXTRA_CAMERA_DIST, data.cameraDistance)
            putInt(EXTRA_CAMERA_SPEED, data.cameraSpeedLimit)

            // --- 内嵌: 红绿灯统计 (真实高德在10001里!) ---
            putInt(EXTRA_TOTAL_LIGHT_NUM, data.routeTotalLightCount)
            putInt(EXTRA_REMAIN_LIGHT_NUM, data.routeRemainLightCount)

            // --- 导航模式额外字段 (icon>0) ---
            if (data.iconType > 0) {
                // 段剩余距离: String格式
                if (data.segRemainDist > 0) {
                    putString(EXTRA_SEG_REMAIN_DIST, formatDistanceStr(data.segRemainDist))
                }
                // 全程剩余距离: Int(米) + String
                putInt(EXTRA_ROUTE_REMAIN_DIST, data.routeRemainDist)
                putString(EXTRA_ROUTE_REMAIN_DIST_STR, formatDistanceStr(data.routeRemainDist))
                // 全程总距离
                putInt(EXTRA_ROUTE_ALL_DIS, data.routeAllDist)
                // 全程剩余时间: String格式
                if (data.routeRemainTime > 0) {
                    putString(EXTRA_ROUTE_REMAIN_TIME, formatTimeStr(data.routeRemainTime))
                }
                // ETA到达时间
                if (data.etaTime.isNotEmpty()) {
                    putString(EXTRA_ETA_TIME, data.etaTime)
                }
                // 出口
                if (data.exitName.isNotEmpty()) putString(EXTRA_EXIT_NAME, data.exitName)
                if (data.exitDirection.isNotEmpty()) putString(EXTRA_EXIT_DIRECTION, data.exitDirection)
                // 终点
                if (data.destName.isNotEmpty()) putString(EXTRA_DEST_NAME, data.destName)
                // 服务区
                if (data.sapaName.isNotEmpty()) putString(EXTRA_SAPA_NAME, data.sapaName)
                if (data.sapaDist.isNotEmpty()) putString(EXTRA_SAPA_DIST, data.sapaDist)
                if (data.nextSapaName.isNotEmpty()) putString(EXTRA_NEXT_SAPA_NAME, data.nextSapaName)
                if (data.nextSapaDist.isNotEmpty()) putString(EXTRA_NEXT_SAPA_DIST, data.nextSapaDist)
            }

            // ========== 内嵌: 车道线 (KEY_TYPE=13012内容嵌入10001) ==========
            // 直接透传原始JSON — navi-link的LaneLineView和parser均从此读取
            if (data.laneRawJson.isNotEmpty()) {
                putString(EXTRA_DRIVE_WAY, data.laneRawJson)
                Log.d(TAG, "10001内嵌车道线: ${data.laneRawJson.take(60)}...")
            }

            // ========== 内嵌: TMC路况 (KEY_TYPE=13011内容嵌入10001) ==========
            // 直接透传原始JSON — navi-link的TmcProgressBar和parser均从此读取
            if (data.tmcRawJson.isNotEmpty()) {
                putString(EXTRA_TMC_SEGMENT, data.tmcRawJson)
                Log.d(TAG, "10001内嵌TMC: ${data.tmcRawJson.take(60)}...")
            }
        }
        sendBroadcast(context, bundle)
    }

    /**
     * KEY_TYPE=60073: 红绿灯
     * 导航: trafficLightStatus / dir / redLightCountDownSeconds
     * 巡航: lightsData (JSONArray)
     */
    private fun sendTrafficLight(context: Context, data: NaviData) {
        val bundle = Bundle().apply {
            putInt(KEY_TYPE, TYPE_TRAFFIC_LIGHT)

            if (data.tlList.isNotEmpty()) {
                // 巡航模式: 多灯数据
                val arr = JSONArray()
                data.tlList.forEach { item ->
                    arr.put(JSONObject().apply {
                        put("dir", item.dir)
                        put("status", item.status)
                        put("cd", item.cd)
                    })
                }
                putString(EXTRA_TL_LIGHTS_JSON, arr.toString())
                // 也填单灯字段 (取第一个)
                if (data.tlList.firstOrNull() != null) {
                    val first = data.tlList.first()
                    putInt(EXTRA_TL_DIR, first.dir)
                    putInt(EXTRA_TL_STATUS, first.status)
                    putInt(EXTRA_TL_COUNTDOWN, first.cd)
                }
            } else {
                // 导航模式: 单灯
                putInt(EXTRA_TL_DIR, data.tlDir)
                putInt(EXTRA_TL_STATUS, data.tlStatus)
                putInt(EXTRA_TL_COUNTDOWN, data.tlCountdown)
            }
        }
        sendBroadcast(context, bundle)
    }

    /** KEY_TYPE=13012: 车道线 — 直接透传原始JSON (navi-link LaneLineView格式) */
    private fun sendLaneInfo(context: Context, data: NaviData) {
        val rawJson = data.laneRawJson
        if (rawJson.isEmpty()) {
            Log.w(TAG, "车道线发送跳过: rawJson为空")
            return
        }
        val bundle = Bundle().apply {
            putInt(KEY_TYPE, TYPE_LANE)
            putString(EXTRA_DRIVE_WAY, rawJson)
        }
        sendBroadcast(context, bundle)
    }

    /** KEY_TYPE=13011: TMC路况 — 直接透传原始JSON (navi-link TmcProgressBar格式) */
    private fun sendTmcInfo(context: Context, data: NaviData) {
        val rawJson = data.tmcRawJson
        if (rawJson.isEmpty()) {
            Log.w(TAG, "TMC发送跳过: rawJson为空")
            return
        }
        val bundle = Bundle().apply {
            putInt(KEY_TYPE, TYPE_TMC)
            putString(EXTRA_TMC_SEGMENT, rawJson)
        }
        sendBroadcast(context, bundle)
    }

    /** KEY_TYPE=10019: 昼夜模式 EXTRA_STATE: 37=白天, 38=夜晚 */
    private fun sendDayNight(context: Context, data: NaviData) {
        val bundle = Bundle().apply {
            putInt(KEY_TYPE, TYPE_DAY_NIGHT)
            putInt(EXTRA_STATE, if (data.isNightMode) 38 else 37)
        }
        sendBroadcast(context, bundle)
    }

    private fun sendBroadcast(context: Context, bundle: Bundle) {
        bundle.putBoolean("__SIMULATED_BY_AUTONAVI_TEST_PROXY__", true)

        val intent = Intent(ACTION_AMAP_BROADCAST).apply {
            putExtras(bundle)
            // 前台优先级标志: Android 9+ 确保广播不被延迟/丢弃
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            }
        }
        try {
            context.sendBroadcast(intent)
        } catch (e: Exception) {
            Log.e(TAG, "发送广播失败: ${e.message}")
        }
    }

    // ============================================================
    // 工具方法: 将Int数值转为高德原始字符串格式
    // ============================================================

    /** 距离: 1200 → "1.2公里", 350 → "350米" */
    private fun formatDistanceStr(meters: Int): String {
        return when {
            meters <= 0 -> ""
            meters >= 1000 -> "${meters / 1000}.${(meters % 1000) / 100}公里"
            else -> "${meters}米"
        }
    }

    /** 时间: 900 → "15分钟", 7500 → "2小时5分钟" */
    private fun formatTimeStr(seconds: Int): String {
        return when {
            seconds <= 0 -> ""
            seconds >= 3600 -> {
                val h = seconds / 3600
                val m = (seconds % 3600) / 60
                if (m > 0) "${h}小时${m}分钟" else "${h}小时"
            }
            else -> "${seconds / 60}分钟"
        }
    }
}
