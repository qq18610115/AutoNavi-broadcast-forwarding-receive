package com.autonavi.testproxy

import android.util.Log
import kotlinx.coroutines.*
import kotlin.coroutines.coroutineContext
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * TCP客户端 - 连接车机 Navi-Proxy (8899端口)
 * 接收JSON导航数据
 */
class TcpClient(
    private val onDataReceived: (String) -> Unit,
    private val onStatusChanged: (Status) -> Unit
) {
    enum class Status { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

    companion object {
        private const val TAG = "TcpClient"
        private const val CONNECT_TIMEOUT = 5000
        private const val RECONNECT_DELAY = 1500L           // 1.5秒快速重连
        private const val HEARTBEAT_INTERVAL = 4000L        // 4秒心跳 (远小于服务端15秒超时)
    }

    private var socket: Socket? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private var job: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var host: String = ""
    private var port: Int = 8899

    fun connect(host: String, port: Int = 8899) {
        this.host = host
        this.port = port
        disconnect()
        onStatusChanged(Status.CONNECTING)
        job = scope.launch { connectLoop() }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        closeConnection()
        onStatusChanged(Status.DISCONNECTED)
    }

    fun isConnected(): Boolean = socket?.isConnected == true && !socket?.isClosed!!

    private suspend fun connectLoop() {
        while (coroutineContext.isActive) {
            try {
                socket = Socket()
                socket?.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT)
                socket?.tcpNoDelay = true   // 禁用Nagle，减少延迟
                socket?.keepAlive = true    // TCP keepalive探测断连
                socket?.soTimeout = 0       // 读取不超时，靠心跳保活

                reader = BufferedReader(InputStreamReader(socket!!.getInputStream(), "UTF-8"))
                writer = BufferedWriter(OutputStreamWriter(socket!!.getOutputStream(), "UTF-8"))

                Log.i(TAG, "已连接到 $host:$port")
                onStatusChanged(Status.CONNECTED)

                // 心跳
                startHeartbeat()

                // 读数据 (超时不中断，只有真断才重连)
                var disconnectReason = "正常退出"
                var line: String?
                while (coroutineContext.isActive) {
                    try {
                        line = reader?.readLine()
                        if (line == null) {
                            disconnectReason = "流关闭(服务端关闭)"
                            break
                        }
                        if (line.isNotEmpty() && line != "PONG") {
                            onDataReceived(line)
                        }
                    } catch (e: SocketTimeoutException) {
                        // 读超时继续等，不算断连
                        continue
                    } catch (e: IOException) {
                        disconnectReason = "IO异常: ${e.message}"
                        Log.w(TAG, "读取异常: ${e.message}")
                        break
                    }
                }
                Log.i(TAG, "读循环退出: $disconnectReason")
            } catch (e: Exception) {
                Log.w(TAG, "连接失败: ${e.message}")
                onStatusChanged(Status.ERROR)
            } finally {
                Log.d(TAG, "关闭连接，将重连...")
                closeConnection()
            }

            if (coroutineContext.isActive) {
                Log.i(TAG, "${RECONNECT_DELAY / 1000}s后重连 $host:$port")
                delay(RECONNECT_DELAY)
                onStatusChanged(Status.CONNECTING)
            }
        }
    }

    private fun startHeartbeat() {
        scope.launch {
            while (coroutineContext.isActive && socket?.isConnected == true) {
                try {
                    writer?.write("PING\n")
                    writer?.flush()
                } catch (e: Exception) {
                    Log.w(TAG, "心跳发送失败: ${e.message}")
                    break
                }
                delay(HEARTBEAT_INTERVAL)
            }
            Log.d(TAG, "心跳协程退出")
        }
    }

    private fun closeConnection() {
        try { reader?.close() } catch (_: Exception) {}
        try { writer?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        reader = null
        writer = null
        socket = null
    }

    fun destroy() {
        disconnect()
        scope.cancel()
    }

    /**
     * 通过TCP发送数据到 Navi-Proxy
     * 用于跨设备场景下，将模拟数据直接发给车机端的Navi-Proxy
     */
    fun sendData(data: String): Boolean {
        return try {
            val jsonWithNewline = if (data.endsWith("\n")) data else data + "\n"
            writer?.write(jsonWithNewline)
            writer?.flush()
            Log.d(TAG, "TCP发送成功: ${data.take(80)}...")
            true
        } catch (e: Exception) {
            Log.e(TAG, "TCP发送失败: ${e.message}")
            false
        }
    }
}
