package com.byd.naviproxy

import android.util.Log
import kotlinx.coroutines.*
import java.io.*
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * TCP导航数据转发服务器
 *
 * 运行在车机多媒体端，监听仪表盘客户端的TCP连接，
 * 将高德导航数据通过JSON格式实时推送给所有连接的客户端。
 *
 * 默认端口: 8899
 */
class TcpServer(
    private val port: Int = 8899,
    private val onStatusChanged: (ServerStatus) -> Unit = {},
    private val onClientChanged: (List<String>) -> Unit = {},
    private val onDataSent: (() -> Unit)? = null
) {

    companion object {
        private const val TAG = "TcpServer"
        private const val READ_TIMEOUT = 15000        // 15秒超时，远大于心跳间隔避免误断
        private const val MAX_SEND_FAILURES = 5       // 连续失败5次才移除客户端
    }

    enum class ServerStatus {
        STOPPED, STARTING, RUNNING, ERROR
    }

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val clients = ConcurrentLinkedQueue<ClientHandler>()

    @Volatile
    private var isRunning = false

    private var currentStatus = ServerStatus.STOPPED

    // 最新一条导航数据 (待发送)
    @Volatile
    private var pendingData: String? = null

    /**
     * 启动服务器
     */
    fun start() {
        if (isRunning) return
        updateStatus(ServerStatus.STARTING)

        serverJob = scope.launch {
            try {
                serverSocket = ServerSocket()
                serverSocket?.reuseAddress = true
                serverSocket?.bind(InetSocketAddress(port))

                isRunning = true
                updateStatus(ServerStatus.RUNNING)
                Log.i(TAG, "TCP Server started on port $port")

                // 打印本机IP，方便仪表盘配置
                logLocalAddresses()

                while (isActive && isRunning) {
                    try {
                        val clientSocket = serverSocket?.accept() ?: break
                        Log.i(TAG, "Client connected: ${clientSocket.inetAddress.hostAddress}")
                        val handler = ClientHandler(clientSocket)
                        clients.add(handler)
                        notifyClientsChanged()
                        launch { handler.run() }
                    } catch (e: IOException) {
                        if (isRunning) {
                            Log.e(TAG, "Accept error: ${e.message}")
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Server error: ${e.message}", e)
                updateStatus(ServerStatus.ERROR)
            }
        }
    }

    /**
     * 向所有连接的客户端发送导航数据 (实时发送，立即flush)
     * @return 成功发送到的客户端数量
     */
    fun broadcast(data: NaviData): Int {
        val jsonStr = data.toJsonString()
        pendingData = jsonStr

        val deadClients = mutableListOf<ClientHandler>()
        var sentCount = 0
        for (client in clients) {
            try {
                client.send(jsonStr)
                sentCount++
                client.failCount = 0  // 成功后重置
                onDataSent?.invoke()
            } catch (e: Exception) {
                client.failCount++
                Log.w(TAG, "发送到${client.clientIp}失败(${client.failCount}/${MAX_SEND_FAILURES}): ${e.message}")
                if (client.failCount >= MAX_SEND_FAILURES) {
                    deadClients.add(client)
                }
            }
        }

        // 清理连续失败多次的客户端
        if (deadClients.isNotEmpty()) {
            deadClients.forEach { it.close() }
            clients.removeAll(deadClients.toSet())
            Log.d(TAG, "清理了 ${deadClients.size} 个断开的客户端, 剩余 ${clients.size} 个")
            notifyClientsChanged()
        }

        return sentCount
    }

    /**
     * 获取当前连接的客户端数量
     */
    fun getClientCount(): Int = clients.size

    /**
     * 获取当前连接的客户端IP列表
     */
    fun getClientIps(): List<String> = clients.map { it.clientIp }

    /**
     * 停止服务器
     */
    fun stop() {
        isRunning = false
        serverJob?.cancel()

        // 断开所有客户端
        clients.forEach { it.close() }
        clients.clear()
        notifyClientsChanged()

        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        serverSocket = null

        updateStatus(ServerStatus.STOPPED)
        Log.i(TAG, "TCP Server stopped")
    }

    fun destroy() {
        stop()
        scope.cancel()
    }

    fun getStatus(): ServerStatus = currentStatus

    /**
     * 获取本机局域网IP列表
     */
    private fun logLocalAddresses() {
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (ni.isLoopback || !ni.isUp) continue
                val addresses = ni.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                        Log.i(TAG, "Local IP: ${addr.hostAddress} (${ni.displayName})")
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot enumerate IPs: ${e.message}")
        }
    }

    private fun updateStatus(status: ServerStatus) {
        if (currentStatus != status) {
            currentStatus = status
            onStatusChanged(status)
        }
    }

    private fun notifyClientsChanged() {
        onClientChanged(clients.map { it.clientIp })
    }

    /**
     * 客户端连接处理器
     */
    private inner class ClientHandler(private val socket: Socket) {
        val clientIp: String = socket.inetAddress.hostAddress ?: "unknown"
        private var output: BufferedWriter? = null
        private val writeLock = Any()
        val connectTime: Long = System.currentTimeMillis()
        @Volatile var failCount: Int = 0   // 连续发送失败次数

        init {
            socket.soTimeout = READ_TIMEOUT
            socket.tcpNoDelay = true        // 禁用Nagle算法，立即发送小数据包
            socket.keepAlive = true          // TCP keepalive探测断连
        }

        fun run() {
            try {
                output = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), "UTF-8"))

                // 发送缓存的最后一条数据
                pendingData?.let {
                    send(it)
                    onDataSent?.invoke()
                }

                // 保持连接，等待客户端断开
                val input = BufferedReader(InputStreamReader(socket.getInputStream(), "UTF-8"))
                readLoop@ while (isRunning) {
                    try {
                        val line = input.readLine()
                        if (line == null) {
                            Log.w(TAG, "客户端${clientIp}流关闭(null)")
                            break@readLoop
                        }
                        if (line.isEmpty()) continue
                        // 处理客户端心跳或请求
                        if (line.trim() == "PING") {
                            send("PONG\n")
                        }
                    } catch (e: java.net.SocketTimeoutException) {
                        // 超时继续等待（15秒无心跳属正常）
                    } catch (e: java.io.InterruptedIOException) {
                        Log.d(TAG, "客户端${clientIp}读取被中断: ${e.message}")
                        continue
                    }
                }
            } catch (e: java.net.SocketException) {
                Log.w(TAG, "客户端${clientIp}Socket异常: ${e.message}")
            } catch (e: Exception) {
                Log.w(TAG, "客户端${clientIp}断开: ${e.javaClass.simpleName} - ${e.message}")
            } finally {
                Log.i(TAG, "客户端${clientIp}已移除 (存活${(System.currentTimeMillis() - connectTime) / 1000}s)")
                close()
                // 立即从客户端列表中移除，确保状态准确
                clients.remove(this)
                notifyClientsChanged()
            }
        }

        fun send(data: String) {
            synchronized(writeLock) {
                try {
                    // 加换行符确保 readLine() 能立即读取，不用等缓冲区满
                    output?.write(data + "\n")
                    output?.flush()
                } catch (e: Exception) {
                    throw e
                }
            }
        }

        fun close() {
            try { output?.close() } catch (_: Exception) {}
            try { socket.close() } catch (_: Exception) {}
        }
    }
}
