package com.byd.naviproxy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 高德地图导航广播接收器
 * 监听 AUTONAVI_STANDARD_BROADCAST_SEND 广播
 * 解析导航数据后转发给TCP Server
 */
class AmapNaviReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "AmapNaviReceiver"
        const val ACTION_AMAP_BROADCAST = "AUTONAVI_STANDARD_BROADCAST_SEND"

        // 单例引用，用于数据回传
        var dataCallback: ((NaviData) -> Unit)? = null
    }

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != ACTION_AMAP_BROADCAST) return

        context ?: return

        try {
            val bundle = intent.extras ?: return

            // 忽略来自模拟器的广播，避免数据循环
            if (bundle.getBoolean("__SIMULATED_BY_AUTONAVI_TEST_PROXY__", false)) {
                Log.d(TAG, "跳过模拟器广播，避免循环转发")
                return
            }

            // 获取当前数据（从服务中的单例获取）
            val currentData = NaviServerService.currentNaviData ?: NaviData()

            // 解析数据
            val updatedData = NaviDataParser.parse(bundle, currentData)

            // 更新服务中的缓存
            NaviServerService.currentNaviData = updatedData

            // 通知TcpServer发送数据
            dataCallback?.invoke(updatedData)

        } catch (e: Exception) {
            Log.e(TAG, "处理高德广播异常: ${e.message}", e)
        }
    }
}
