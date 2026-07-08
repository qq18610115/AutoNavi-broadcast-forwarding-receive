package com.byd.naviproxy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * 开机自启接收器 - 检查设置后自动启动Navi服务
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
        const val PREFS_NAME = "settings"
        const val KEY_AUTO_START = "auto_start"
        const val KEY_KEEP_ALIVE = "keep_alive"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val autoStart = prefs.getBoolean(KEY_AUTO_START, false)

        if (!autoStart) {
            Log.d(TAG, "开机自启未开启，跳过")
            return
        }

        Log.i(TAG, "开机自启：启动Navi服务")
        val serviceIntent = Intent(context, NaviServerService::class.java).apply {
            action = NaviServerService.ACTION_START
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "启动服务失败: ${e.message}")
        }
    }
}
