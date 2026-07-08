package com.autonavi.testproxy

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

/**
 * Navi接收端 - 局域网发现Navi服务端并实时转发导航广播
 *
 * 数据流: 高德地图 → Navi服务端(TCP) → Navi接收端 → 本地广播 → 第三方应用
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var btnScan: Button
    private lateinit var btnDisconnect: Button
    private lateinit var btnLogToggle: Button
    private lateinit var btnClear: Button
    private lateinit var btnForget: Button
    private lateinit var btnManualConnect: Button
    private lateinit var etHost: EditText
    private lateinit var etPort: EditText
    private lateinit var serverListContainer: LinearLayout
    private lateinit var scrollLog: ScrollView
    private lateinit var pairedInfo: View
    private lateinit var tvPairedLabel: TextView
    private lateinit var tvDiscoveredTitle: TextView
    private lateinit var tvNoServer: TextView
    private lateinit var progressScan: ProgressBar

    private var tcpClient: TcpClient? = null
    private val logBuilder = StringBuilder()
    private var isConnected = false
    private var isConnecting = false
    private var intentionalDisconnect = false
    private var logMode = 0             // 0=关闭 1=简洁 2=详细
    private var receiveCount = 0L
    private var broadcastCount = 0L
    private var lastReceiveMs = 0L
    private var currentHost = ""
    private var currentPort = 8899
    private var scanning = false

    // 设置开关
    private lateinit var switchAutoStart: SwitchCompat
    private lateinit var switchKeepAlive: SwitchCompat
    private lateinit var prefs: android.content.SharedPreferences

    // 广播类型统计 (5种真实KEY_TYPE)
    private var bcNaviInfo = 0L
    private var bcTrafficLight = 0L
    private var bcLane = 0L
    private var bcTmc = 0L
    private var bcDayNight = 0L

    private val scanScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupClickListeners()
        loadPrefs()
        addLog("=== Navi接收端 v2.0 ===")
        addLog("TCP数据接收 → 高德广播转发")
        addLog("广播Action: AUTONAVI_STANDARD_BROADCAST_SEND")

        autoConnectPaired()
    }

    // ==================== View 绑定 ====================

    private fun bindViews() {
        tvStatus = findViewById(R.id.tvStatus)
        tvLog = findViewById(R.id.tvLog)
        btnScan = findViewById(R.id.btnScan)
        btnDisconnect = findViewById(R.id.btnDisconnect)
        btnLogToggle = findViewById(R.id.btnLogToggle)
        btnClear = findViewById(R.id.btnClear)
        btnForget = findViewById(R.id.btnForget)
        btnManualConnect = findViewById(R.id.btnManualConnect)
        etHost = findViewById(R.id.etHost)
        etPort = findViewById(R.id.etPort)
        serverListContainer = findViewById(R.id.serverListContainer)
        scrollLog = findViewById(R.id.scrollLog)
        pairedInfo = findViewById(R.id.pairedInfo)
        tvPairedLabel = findViewById(R.id.tvPairedLabel)
        tvDiscoveredTitle = findViewById(R.id.tvDiscoveredTitle)
        tvNoServer = findViewById(R.id.tvNoServer)
        progressScan = findViewById(R.id.progressScan)
        switchAutoStart = findViewById(R.id.switchAutoStart)
        switchKeepAlive = findViewById(R.id.switchKeepAlive)

        // 加载开关偏好
        prefs = getSharedPreferences("settings", MODE_PRIVATE)
        switchAutoStart.isChecked = prefs.getBoolean(BootReceiver.KEY_AUTO_START, false)
        switchKeepAlive.isChecked = prefs.getBoolean(BootReceiver.KEY_KEEP_ALIVE, false)

        // 开机自启开关
        switchAutoStart.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(BootReceiver.KEY_AUTO_START, checked).apply()
        }

        // 保活开关
        switchKeepAlive.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(BootReceiver.KEY_KEEP_ALIVE, checked).apply()
            if (checked) startKeepAliveService() else stopKeepAliveService()
        }
        // 初始化时如果已开启保活，启动保活服务
        if (switchKeepAlive.isChecked) startKeepAliveService()
    }

    // ==================== 点击事件 ====================

    private fun setupClickListeners() {
        btnScan.setOnClickListener { scanLan() }
        btnDisconnect.setOnClickListener { disconnect() }
        btnForget.setOnClickListener { forgetPaired() }

        btnManualConnect.setOnClickListener {
            val host = etHost.text.toString().trim()
            val port = etPort.text.toString().trim().toIntOrNull() ?: 8899
            if (host.isEmpty()) {
                Toast.makeText(this, "请输入IP地址", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            currentHost = host
            currentPort = port
            connect()
        }

        btnLogToggle.setOnClickListener { toggleLogMode() }

        btnClear.setOnClickListener {
            logBuilder.clear()
            tvLog.text = ""
            resetCounts()
        }
    }

    // ==================== 偏好设置 ====================

    private fun loadPrefs() {
        val prefs = getSharedPreferences("config", MODE_PRIVATE)
        val pairedHost = prefs.getString("pairedHost", null)
        val pairedPort = prefs.getInt("pairedPort", 8899)
        val lastHost = prefs.getString("host", "192.168.1.100")
        val lastPort = prefs.getString("port", "8899")

        etHost.setText(lastHost)
        etPort.setText(lastPort)

        if (!pairedHost.isNullOrEmpty()) {
            currentHost = pairedHost
            currentPort = pairedPort
            tvPairedLabel.text = "已配对: $pairedHost:$pairedPort"
            pairedInfo.visibility = View.VISIBLE
        }
    }

    private fun autoConnectPaired() {
        val prefs = getSharedPreferences("config", MODE_PRIVATE)
        val pairedHost = prefs.getString("pairedHost", null)
        if (!pairedHost.isNullOrEmpty()) {
            currentHost = pairedHost
            currentPort = prefs.getInt("pairedPort", 8899)
            addLog("自动连接已配对: $currentHost:$currentPort")
            connect()
        }
    }

    // ==================== 计数重置 ====================

    private fun resetCounts() {
        receiveCount = 0; broadcastCount = 0
        lastReceiveMs = 0
        bcNaviInfo = 0; bcTrafficLight = 0; bcLane = 0; bcTmc = 0
        bcDayNight = 0
    }

    // ==================== LAN 扫描 ====================

    private fun scanLan() {
        if (scanning) return
        scanning = true
        btnScan.isEnabled = false
        btnScan.text = "搜索中..."
        progressScan.visibility = View.VISIBLE
        serverListContainer.removeAllViews()
        tvDiscoveredTitle.visibility = View.GONE
        tvNoServer.visibility = View.GONE
        addLog("正在搜索局域网服务端...")

        scanScope.launch {
            try {
                val servers = LanScanner.scan()
                scanning = false
                btnScan.isEnabled = true
                btnScan.text = "搜索服务端"
                progressScan.visibility = View.GONE

                if (servers.isEmpty()) {
                    tvNoServer.visibility = View.VISIBLE
                    tvDiscoveredTitle.visibility = View.GONE
                    addLog("未发现服务端")
                } else {
                    tvDiscoveredTitle.visibility = View.VISIBLE
                    tvNoServer.visibility = View.GONE
                    addLog("发现 ${servers.size} 个服务端")
                    for (server in servers) addServerItem(server)
                }
            } catch (e: Exception) {
                scanning = false
                btnScan.isEnabled = true
                btnScan.text = "搜索服务端"
                progressScan.visibility = View.GONE
                tvNoServer.text = "扫描出错: ${e.message}"
                tvNoServer.visibility = View.VISIBLE
                addLog("扫描出错: ${e.message}")
            }
        }
    }

    private fun addServerItem(server: LanScanner.DiscoveredServer) {
        val item = TextView(this).apply {
            text = "  ${server.displayName}"
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setPadding(12, 12, 12, 12)
            setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.surface))
            setOnClickListener {
                addLog("配对: ${server.displayName}")
                pairAndConnect(server.ip, server.port)
            }
        }
        serverListContainer.addView(item)
        val sep = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1
            )
            setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.divider))
        }
        serverListContainer.addView(sep)
    }

    // ==================== 配对 & 连接 ====================

    private fun pairAndConnect(host: String, port: Int) {
        getSharedPreferences("config", MODE_PRIVATE).edit().apply {
            putString("pairedHost", host)
            putInt("pairedPort", port)
            putString("host", host)
            putString("port", port.toString())
        }.apply()

        currentHost = host
        currentPort = port
        tvPairedLabel.text = "已配对: $host:$port"
        pairedInfo.visibility = View.VISIBLE
        etHost.setText(host)
        etPort.setText(port.toString())
        connect()
    }

    private fun forgetPaired() {
        getSharedPreferences("config", MODE_PRIVATE).edit().apply {
            remove("pairedHost"); remove("pairedPort")
        }.apply()

        disconnect()
        pairedInfo.visibility = View.GONE
        currentHost = ""
        currentPort = 8899
        addLog("已取消配对")
    }

    private fun connect() {
        if (isConnecting) return
        if (currentHost.isEmpty()) {
            Toast.makeText(this, "请先搜索并配对服务端", Toast.LENGTH_SHORT).show()
            return
        }

        intentionalDisconnect = false
        isConnecting = true
        resetCounts()
        addLog("连接 $currentHost:$currentPort ...")

        tcpClient = TcpClient(
            onDataReceived = { json -> runOnUiThread { onDataReceived(json) } },
            onStatusChanged = { s -> runOnUiThread { onStatusChanged(s) } }
        )
        tcpClient?.connect(currentHost, currentPort)
    }

    private fun disconnect() {
        intentionalDisconnect = true
        isConnecting = false
        tcpClient?.disconnect()
        tcpClient = null
        isConnected = false
        updateStatusDisplay("已断开 (接收${receiveCount}次, 广播${broadcastCount}次)", R.color.text_secondary)
        btnDisconnect.visibility = View.GONE
        addLog("已断开 | 累计接收${receiveCount}次 广播${broadcastCount}次")
    }

    // ==================== 状态回调 ====================

    private fun onStatusChanged(status: TcpClient.Status) {
        when (status) {
            TcpClient.Status.CONNECTED -> {
                isConnected = true
                isConnecting = false
                btnDisconnect.apply {
                    visibility = View.VISIBLE
                    text = "断开"
                }
                updateRunningStatus()
                addLog("✓ 已连接 $currentHost:$currentPort → 等待导航数据")
            }
            TcpClient.Status.CONNECTING -> {
                updateStatusDisplay("连接中...", R.color.status_yellow)
            }
            TcpClient.Status.ERROR -> {
                isConnecting = false
                updateStatusDisplay("失败, 5s后重连...", R.color.status_red)
                btnDisconnect.visibility = View.GONE
                addLog("✗ 连接失败, 5s后重连")
            }
            TcpClient.Status.DISCONNECTED -> {
                if (!isConnecting && !intentionalDisconnect) {
                    isConnected = false
                    updateStatusDisplay("连接断开, 重连中...", R.color.status_red)
                    btnDisconnect.visibility = View.GONE
                    addLog("连接断开, 自动重连中 (已接收${receiveCount}次)")
                }
            }
        }
    }

    // ==================== 状态栏显示 ====================

    private fun updateRunningStatus() {
        val text = if (receiveCount > 0) {
            "实时中 | 接收${receiveCount}次  广播${broadcastCount}次"
        } else {
            "已连接 | 等待数据..."
        }
        updateStatusDisplay(text, R.color.status_green)
    }

    private fun updateStatusDisplay(text: String, colorRes: Int) {
        tvStatus.text = text
        tvStatus.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    // ==================== 数据接收 → 自动广播 (核心) ====================

    private fun onDataReceived(jsonStr: String) {
        receiveCount++
        val now = System.currentTimeMillis()
        val intervalMs = if (lastReceiveMs > 0) now - lastReceiveMs else 0
        lastReceiveMs = now

        // 解析JSON获取摘要信息
        val summary = try {
            val obj = org.json.JSONObject(jsonStr)
            buildString {
                val speed = obj.optInt("currentSpeed", -1)
                val icon = obj.optInt("iconType", -1)
                val road = obj.optString("currentRoadName", "")
                val tl = obj.optInt("tlCountdown", 0)
                val cam = obj.optInt("cameraDistance", 0)
                val laneCount = obj.optInt("laneCount", 0)
                val tmcArr = obj.optJSONArray("tmcSegments")
                val tmcCount = tmcArr?.length() ?: 0

                if (speed >= 0) append("speed=${speed}")
                if (icon >= 0) append(" icon=${icon}")
                if (road.isNotEmpty() && road.length <= 10) append(" road=$road")
                if (tl > 0) append(" 红灯${tl}s")
                if (cam > 0) append(" 摄像头${cam}m")
                if (laneCount > 0) append(" 车道${laneCount}")
                if (tmcCount > 0) append(" TMC${tmcCount}段")
            }
        } catch (_: Exception) { "" }

        // 广播数据
        val (results, actualSendCount) = GaodeBroadcastSimulator.processAndBroadcast(this, jsonStr)
        broadcastCount += actualSendCount  // 真实广播次数（去重后）

        // 统计各类型广播
        for (r in results) {
            when {
                r.startsWith("导航信息") -> bcNaviInfo++
                r.startsWith("红绿灯") -> bcTrafficLight++
                r.startsWith("车道线") -> bcLane++
                r.startsWith("TMC") -> bcTmc++
                r.startsWith("昼夜") -> bcDayNight++
            }
        }

        // ========== 日志输出 ==========
        when (logMode) {
            2 -> {
                // 详细: 摘要 + 每条广播详情
                val header = if (summary.isNotEmpty()) " | $summary" else ""
                addLog("#${receiveCount} 接收 [${intervalMs}ms]$header  → 广播${actualSendCount}项")
                for (r in results) addLog("    ✓ $r")
            }
            1 -> {
                // 简洁: 每5条/超2s/重要信息(摄像头/事件)实时输出一行
                val hasImportant = results.any { it.startsWith("红绿灯") || it.startsWith("车道线") }
                if (receiveCount % 5 == 1L || intervalMs > 2000 || hasImportant) {
                    val header = if (summary.isNotEmpty()) " | $summary" else ""
                    addLog("#${receiveCount} 接收 [${intervalMs}ms]$header  → ${buildBroadcastTypeSummary(results)}")
                }
            }
            // 0=关闭: 不输出任何数据日志
        }

        // 更新状态栏
        updateRunningStatus()
    }

    /** 构建广播类型简要汇总 */
    private fun buildBroadcastTypeSummary(results: List<String>): String {
        if (results.isEmpty()) return "无广播"
        val types = mutableListOf<String>()
        for (r in results) {
            when {
                r.startsWith("导航信息") -> types.add("导航")
                r.startsWith("红绿灯") -> types.add("红绿灯")
                r.startsWith("车道线") -> types.add("车道")
                r.startsWith("TMC") -> types.add("TMC")
                r.startsWith("昼夜") -> types.add("昼夜")
                r.startsWith("错误") -> types.add("错误")
                else -> types.add("?")
            }
        }
        return "${results.size}项: ${types.joinToString(" ")}"
    }

    // ==================== 日志 ====================

    /**
     * 日志三模式循环: 详细(2) → 简洁(1) → 关闭(0) → 详细(2) ...
     */
    private fun toggleLogMode() {
        logMode = (logMode + 2) % 3  // 2→1→0→2

        val (text, color, desc) = when (logMode) {
            2 -> Triple("日志:详细", 0xFF0077CC.toInt(), "=== 详细日志：每条数据完整输出 ===")
            1 -> Triple("日志:简洁", 0xFF555555.toInt(), "=== 简洁日志：每5条/重要事件实时汇总 ===")
            else -> Triple("日志:关闭", 0xFF444444.toInt(), "=== 日志已关闭 (状态栏仍显示统计) ===")
        }
        btnLogToggle.text = text
        btnLogToggle.setBackgroundColor(color)
        addLog(desc)
    }

    /** addLog 始终写入 buffer，但在关闭模式不更新 TextView */
    private fun addLog(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logBuilder.append("[$time] $msg\n")
        if (logMode > 0) {
            tvLog.text = logBuilder.toString()
            tvLog.post { scrollLog.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // ==================== 保活服务 ====================

    private fun startKeepAliveService() {
        try {
            val intent = Intent(this, KeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (e: Exception) {
            addLog("保活服务启动失败: ${e.message}")
        }
    }

    private fun stopKeepAliveService() {
        try {
            stopService(Intent(this, KeepAliveService::class.java))
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        scanScope.cancel()
        tcpClient?.destroy()
        // 如果保活开启，不停止保活服务（让服务在后台继续）
        // 如果保活关闭，停止保活服务
        if (!switchKeepAlive.isChecked) {
            stopKeepAliveService()
        }
        super.onDestroy()
    }
}
