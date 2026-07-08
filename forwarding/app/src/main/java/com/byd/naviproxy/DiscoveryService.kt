package com.byd.naviproxy

import android.util.Log
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * UDP局域网自动发现服务
 * 监听广播请求并回复本机IP:端口
 */
class DiscoveryService(
    private val tcpPort: Int = 8899,
    private val udpPort: Int = 8898,
    private val onDiscovered: ((requesterIp: String) -> Unit)? = null
) {
    companion object {
        private const val TAG = "DiscoveryService"
        private const val REQUEST_MSG = "NAVI_DISCOVER"
        private const val RESPONSE_PREFIX = "NAVI_SERVER:"
    }

    private var socket: DatagramSocket? = null
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile var isRunning = false
        private set

    fun start() {
        if (isRunning) return
        isRunning = true
        job = scope.launch {
            try {
                socket = DatagramSocket(udpPort)
                socket?.broadcast = true
                socket?.soTimeout = 0 // block forever
                Log.i(TAG, "UDP自动发现服务已启动, 端口=$udpPort")

                val buf = ByteArray(256)
                while (isActive && isRunning) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket?.receive(packet)

                        val msg = String(packet.data, 0, packet.length)
                        if (msg.trim() == REQUEST_MSG) {
                            val requesterIp = packet.address.hostAddress ?: "unknown"
                            onDiscovered?.invoke(requesterIp)
                            val localIp = getLocalIp()
                            if (localIp != null) {
                                val response = "$RESPONSE_PREFIX$localIp:$tcpPort"
                                val respBytes = response.toByteArray()
                                val respPacket = DatagramPacket(
                                    respBytes, respBytes.size,
                                    packet.address, packet.port
                                )
                                socket?.send(respPacket)
                                Log.d(TAG, "响应发现请求: $response → $requesterIp")
                            }
                        }
                    } catch (e: Exception) {
                        if (isRunning) Log.w(TAG, "UDP接收异常: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "UDP服务启动失败: ${e.message}", e)
                isRunning = false
            }
        }
    }

    fun stop() {
        isRunning = false
        job?.cancel()
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        Log.i(TAG, "UDP自动发现服务已停止")
    }

    private fun getLocalIp(): String? {
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (ni.isLoopback || !ni.isUp) continue
                val addresses = ni.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }
}
