package com.byd.naviproxy

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 导航转发前台服务
 * 负责:
 * 1. 注册/管理高德广播接收器
 * 2. 运行TCP与BLE服务等待仪表盘连接
 * 3. 将高德导航数据实时转发给所有连接的仪表盘
 */
class NaviServerService : Service() {

    companion object {
        private const val TAG = "NaviServerService"
        private const val NOTIFICATION_ID = 2001
        private const val CHANNEL_ID = "navi_proxy_channel"

        const val ACTION_START = "com.byd.naviproxy.START"
        const val ACTION_STOP = "com.byd.naviproxy.STOP"

        // 当前导航数据缓存 (AmapNaviReceiver回调更新)
        @Volatile
        var currentNaviData: NaviData? = null
    }

    private val binder = LocalBinder()
    private var tcpServer: TcpServer? = null
    private var bleGattServer: BleGattServer? = null
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var discoveryService: DiscoveryService? = null

    // 冲突通道: 只保留最新数据，自动丢弃旧数据避免积压
    private lateinit var broadcastChannel: Channel<NaviData>
    private var broadcastJob: Job? = null

    // 保活 WakeLock
    private var wakeLock: PowerManager.WakeLock? = null

    // 统计 (供MainActivity读取)
    @Volatile
    var sendCount: Long = 0           // 实际TCP发送次数
    @Volatile
    var bleSendCount: Long = 0        // 完整BLE导航数据帧发送次数
    @Volatile
    var amapReceiveCount: Long = 0    // 高德广播接收次数
    @Volatile
    var sendLogEnabled: Boolean = true

    // 状态流
    private val _serverStatus = MutableStateFlow(TcpServer.ServerStatus.STOPPED)
    val serverStatus: StateFlow<TcpServer.ServerStatus> = _serverStatus

    private val _clientCount = MutableStateFlow(0)
    val clientCount: StateFlow<Int> = _clientCount

    private val _clientIps = MutableStateFlow(emptyList<String>())
    val clientIps: StateFlow<List<String>> = _clientIps

    private val _lastDiscoveryIp = MutableStateFlow<String?>(null)
    val lastDiscoveryIp: StateFlow<String?> = _lastDiscoveryIp

    private val _lastDataTime = MutableStateFlow(0L)
    val lastDataTime: StateFlow<Long> = _lastDataTime

    private val _bleStatus = MutableStateFlow(BleGattServer.Status.STOPPED)
    val bleStatus: StateFlow<BleGattServer.Status> = _bleStatus

    private val _bleStatusMessage = MutableStateFlow<String?>(null)
    val bleStatusMessage: StateFlow<String?> = _bleStatusMessage

    private val _bleClientCount = MutableStateFlow(0)
    val bleClientCount: StateFlow<Int> = _bleClientCount

    // 高德广播接收器
    private var amapReceiver: AmapNaviReceiver? = null

    inner class LocalBinder : Binder() {
        fun getService(): NaviServerService = this@NaviServerService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        broadcastChannel = Channel(Channel.CONFLATED)
        Log.d(TAG, "服务已创建")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START, null -> startProxyServer()
            ACTION_STOP -> stopProxyServer()
        }
        return START_STICKY
    }

    /**
     * 启动代理服务器
     */
    fun startProxyServer() {
        if (tcpServer?.getStatus() == TcpServer.ServerStatus.RUNNING) {
            ensureBleTransportStarted()
            Log.d(TAG, "服务器已在运行中")
            return
        }

        // 创建冲突通道（每次启动新建，因为stop会close）
        broadcastChannel = Channel(Channel.CONFLATED)

        // 注册高德广播接收器
        registerAmapReceiver()

        // 注册AmapNaviReceiver的回调 (数据投入冲突通道，不阻塞广播接收器)
        AmapNaviReceiver.dataCallback = { naviData ->
            currentNaviData = naviData
            _lastDataTime.value = System.currentTimeMillis()
            amapReceiveCount++
            // 非阻塞投递，只保留最新数据
            broadcastChannel.trySend(naviData)
        }

        // 启动发送协程：向仍兼容的TCP端和BLE端同时转发
        broadcastJob = serviceScope.launch {
            for (data in broadcastChannel) {
                tcpServer?.broadcast(data)
                bleGattServer?.broadcast(data)
            }
        }

        // 保活: 检查设置并获取WakeLock
        acquireWakeLockIfNeeded()

        // 启动TCP服务器
        tcpServer = TcpServer(
            port = 8899,
            onStatusChanged = { status ->
                _serverStatus.value = status
                when (status) {
                    TcpServer.ServerStatus.RUNNING -> {
                        val cnt = tcpServer?.getClientCount() ?: 0
                        updateNotification("Navi服务端运行中", "传输中:${cnt}个 | ${getLocalIpAddress()}")
                    }
                    TcpServer.ServerStatus.ERROR -> {
                        updateNotification("Navi服务端异常", "TCP服务启动失败")
                    }
                    TcpServer.ServerStatus.STOPPED -> {
                        updateNotification("Navi服务端已停止", "TCP服务未运行")
                    }
                    else -> {}
                }
            },
            onClientChanged = { ips ->
                _clientIps.value = ips
                _clientCount.value = ips.size
                // 更新通知
                val ipText = if (ips.isNotEmpty()) ips.joinToString(",") else "等待连接"
                updateNotification("Navi服务端运行中", "已连接:${ips.size}个($ipText) | ${getLocalIpAddress()}")
            },
            onDataSent = {
                sendCount++
            }
        )
        tcpServer?.start()
        ensureBleTransportStarted()

        // 启动UDP自动发现
        discoveryService = DiscoveryService(
            tcpPort = 8899,
            onDiscovered = { requesterIp ->
                _lastDiscoveryIp.value = requesterIp
            }
        )
        discoveryService?.start()

        startForeground(NOTIFICATION_ID, buildNotification("Navi服务端启动中", "等待接收端连接..."))
    }

    /**
     * 停止代理服务器
     */
    fun stopProxyServer() {
        AmapNaviReceiver.dataCallback = null
        releaseWakeLock()
        broadcastJob?.cancel()
        broadcastJob = null
        try { broadcastChannel.close() } catch (_: Exception) {}
        bleGattServer?.stop()
        bleGattServer = null
        tcpServer?.stop()
        tcpServer = null
        discoveryService?.stop()
        discoveryService = null
        unregisterAmapReceiver()
        currentNaviData = null
        _serverStatus.value = TcpServer.ServerStatus.STOPPED
        _clientCount.value = 0
        _clientIps.value = emptyList()
        _lastDiscoveryIp.value = null
        sendCount = 0
        bleSendCount = 0
        amapReceiveCount = 0
        _bleStatus.value = BleGattServer.Status.STOPPED
        _bleStatusMessage.value = null
        _bleClientCount.value = 0

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureBleTransportStarted() {
        val existing = bleGattServer
        if (existing != null && existing.status != BleGattServer.Status.ERROR) return
        existing?.stop()

        val server = BleGattServer(
            context = applicationContext,
            onStatusChanged = { status, message ->
                _bleStatus.value = status
                _bleStatusMessage.value = message
            },
            onClientCountChanged = { count -> _bleClientCount.value = count },
            onDataSent = { bleSendCount++ }
        )
        bleGattServer = server
        if (!server.start()) bleGattServer = null
    }

    private fun registerAmapReceiver() {
        if (amapReceiver != null) return
        amapReceiver = AmapNaviReceiver()
        val filter = IntentFilter(AmapNaviReceiver.ACTION_AMAP_BROADCAST)
        try {
            // 使用RECEIVER_EXPORTED以接收来自高德地图的跨应用广播
            registerReceiver(amapReceiver, filter, Context.RECEIVER_EXPORTED)
            Log.i(TAG, "高德广播接收器已注册 (EXPORTED)")
        } catch (e: Exception) {
            Log.e(TAG, "注册高德广播接收器失败: ${e.message}")
        }
    }

    private fun unregisterAmapReceiver() {
        try {
            amapReceiver?.let { unregisterReceiver(it) }
        } catch (_: Exception) {}
        amapReceiver = null
    }

    /**
     * 获取本机局域网IP (用于显示给用户)
     */
    fun getLocalIpAddress(): String {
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
        return "未知IP"
    }

    private fun createNotificationChannel() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "导航转发服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "高德导航数据转发到仪表盘"
                setSound(null, null)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(title: String, content: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun updateNotification(title: String, content: String) {
        val notification = buildNotification(title, content)
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, notification)
    }

    // ==================== 保活 WakeLock ====================

    private fun acquireWakeLockIfNeeded() {
        val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("keep_alive", false)) return
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "NaviProxy::KeepAlive"
                )
            }
            wakeLock?.acquire(10 * 60 * 1000L)
            Log.d(TAG, "WakeLock已获取（保活）")
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try { wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
    }

    override fun onDestroy() {
        stopProxyServer()
        serviceScope.cancel()
        super.onDestroy()
        Log.d(TAG, "服务已销毁")
    }
}
