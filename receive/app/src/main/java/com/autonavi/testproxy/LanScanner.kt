package com.autonavi.testproxy

import android.util.Log
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * 局域网Navi服务端扫描器
 * 发送UDP广播发现服务端，返回可用服务器列表
 */
object LanScanner {
    private const val TAG = "LanScanner"
    private const val REQUEST_MSG = "NAVI_DISCOVER"
    private const val RESPONSE_PREFIX = "NAVI_SERVER:"
    private const val UDP_PORT = 8898
    private const val SCAN_TIMEOUT = 3000L

    data class DiscoveredServer(
        val ip: String,
        val port: Int,
        val displayName: String
    )

    suspend fun scan(): List<DiscoveredServer> = withContext(Dispatchers.IO) {
        val results = mutableListOf<DiscoveredServer>()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = SCAN_TIMEOUT.toInt()
            }

            val msg = REQUEST_MSG.toByteArray()
            val broadcastAddr = InetAddress.getByName("255.255.255.255")
            val sendPacket = DatagramPacket(msg, msg.size, broadcastAddr, UDP_PORT)
            socket.send(sendPacket)
            Log.d(TAG, "已发送UDP广播扫描请求")

            val buf = ByteArray(256)
            val receiveTime = System.currentTimeMillis()
            while (System.currentTimeMillis() - receiveTime < SCAN_TIMEOUT) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val resp = String(packet.data, 0, packet.length).trim()

                    if (resp.startsWith(RESPONSE_PREFIX)) {
                        val content = resp.removePrefix(RESPONSE_PREFIX)
                        val parts = content.split(":")
                        if (parts.size >= 2) {
                            val ip = parts[0]
                            val port = parts[1].toIntOrNull() ?: 8899

                            if (results.none { it.ip == ip && it.port == port }) {
                                results.add(DiscoveredServer(ip, port, "Navi服务端 ($ip:$port)"))
                                Log.i(TAG, "发现服务端: $ip:$port")
                            }
                        }
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "UDP接收异常: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "扫描失败: ${e.message}", e)
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
        Log.i(TAG, "扫描完成, 找到 ${results.size} 个服务端")
        return@withContext results
    }
}
