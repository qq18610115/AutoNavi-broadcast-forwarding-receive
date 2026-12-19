package com.byd.naviproxy

import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

/**
 * Navi服务端 - 主界面
 * 监听高德导航广播 → TCP转发给接收端
 * 支持UDP自动发现，无需手动输入IP
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvIpAddress: TextView
    private lateinit var tvBleStatus: TextView
    private lateinit var tvClientCount: TextView
    private lateinit var tvDataStatus: TextView
    private lateinit var tvLastUpdate: TextView
    private lateinit var tvSendFreq: TextView
    private lateinit var btnToggle: Button
    private lateinit var btnLogToggle: Button
    private lateinit var layoutDataPreview: LinearLayout
    private lateinit var tvPreviewRoad: TextView
    private lateinit var tvPreviewNext: TextView
    private lateinit var tvPreviewDist: TextView
    private lateinit var tvPreviewSpeed: TextView
    private lateinit var tvPreviewIcon: TextView
    private lateinit var tvPreviewLane: TextView
    private lateinit var tvPreviewTmc: TextView
    private lateinit var tvPreviewLaneActive: TextView
    private lateinit var tvLog: TextView
    private lateinit var scrollLog: ScrollView
    private lateinit var switchAutoStart: SwitchCompat
    private lateinit var switchKeepAlive: SwitchCompat

    private var naviService: NaviServerService? = null
    private var isBound = false
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    // 日志三模式: 0=关闭 1=简洁(仅连接/断开) 2=详细(全部)
    private var logMode = 0
    private val logBuilder = StringBuilder()
    private var lastSendTime = 0L
    private var lastConnectedIp: String? = null

    // 设置偏好
    private lateinit var prefs: SharedPreferences

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as NaviServerService.LocalBinder
            naviService = binder.getService()
            isBound = true
            observeServiceStatus()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            naviService = null; isBound = false
        }
    }

    private val blePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            startProxyService()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        initViews()

        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) ||
            BleGattServer.hasRequiredPermissions(this)
        ) {
            startProxyService()
        } else {
            blePermissionLauncher.launch(BleGattServer.requiredPermissions())
        }
    }

    private fun startProxyService() {
        val intent = Intent(this, NaviServerService::class.java).apply {
            action = NaviServerService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
        if (!isBound) {
            bindService(Intent(this, NaviServerService::class.java), serviceConnection, Context.BIND_AUTO_CREATE)
        }
    }

    private fun initViews() {
        tvStatus = findViewById(R.id.tvStatus)
        tvIpAddress = findViewById(R.id.tvIpAddress)
        tvBleStatus = findViewById(R.id.tvBleStatus)
        tvClientCount = findViewById(R.id.tvClientCount)
        tvDataStatus = findViewById(R.id.tvDataStatus)
        tvLastUpdate = findViewById(R.id.tvLastUpdate)
        tvSendFreq = findViewById(R.id.tvSendFreq)
        btnToggle = findViewById(R.id.btnToggle)
        btnLogToggle = findViewById(R.id.btnLogToggle)
        layoutDataPreview = findViewById(R.id.layoutDataPreview)
        tvPreviewRoad = findViewById(R.id.tvPreviewRoad)
        tvPreviewNext = findViewById(R.id.tvPreviewNext)
        tvPreviewDist = findViewById(R.id.tvPreviewDist)
        tvPreviewSpeed = findViewById(R.id.tvPreviewSpeed)
        tvPreviewIcon = findViewById(R.id.tvPreviewIcon)
        tvPreviewLane = findViewById(R.id.tvPreviewLane)
        tvPreviewTmc = findViewById(R.id.tvPreviewTmc)
        tvPreviewLaneActive = findViewById(R.id.tvPreviewLaneActive)
        tvLog = findViewById(R.id.tvLog)
        scrollLog = findViewById(R.id.scrollLog)
        switchAutoStart = findViewById(R.id.switchAutoStart)
        switchKeepAlive = findViewById(R.id.switchKeepAlive)

        // 加载偏好设置
        prefs = getSharedPreferences("settings", MODE_PRIVATE)
        switchAutoStart.isChecked = prefs.getBoolean(BootReceiver.KEY_AUTO_START, false)
        switchKeepAlive.isChecked = prefs.getBoolean(BootReceiver.KEY_KEEP_ALIVE, false)

        // 开机自启开关
        switchAutoStart.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(BootReceiver.KEY_AUTO_START, checked).apply()
        }

        // 保活开关 — 切换后重启服务以应用WakeLock设置
        switchKeepAlive.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(BootReceiver.KEY_KEEP_ALIVE, checked).apply()
            // 如果服务正在运行，重启以使WakeLock生效
            if (naviService?.serverStatus?.value == TcpServer.ServerStatus.RUNNING) {
                naviService?.stopProxyServer()
                naviService?.startProxyServer()
            }
        }

        btnToggle.setOnClickListener {
            if (naviService?.serverStatus?.value == TcpServer.ServerStatus.RUNNING) {
                naviService?.stopProxyServer()
                isBound = false
                unbindService(serviceConnection)
            } else {
                naviService?.startProxyServer()
            }
        }

        btnLogToggle.setOnClickListener {
            logMode = (logMode + 2) % 3  // 2→1→0→2 循环

            val (text, color, desc) = when (logMode) {
                2 -> Triple("日志:详细", 0xFF0077CC.toInt(), "=== 详细日志：全量输出 ===")
                1 -> Triple("日志:简洁", 0xFFB84D00.toInt(), "=== 简洁日志：仅连接/断开事件 ===")
                else -> Triple("日志:关闭", 0xFF555555.toInt(), "")
            }
            btnLogToggle.text = text
            btnLogToggle.setBackgroundColor(color)

            if (logMode == 0) {
                logBuilder.clear()
                tvLog.text = ""
            } else {
                addLog(desc, isImportant = true)
            }
        }
    }

    private fun observeServiceStatus() {
        lifecycleScope.launch {
            naviService?.serverStatus?.collectLatest { status -> updateStatusUI(status) }
        }
        lifecycleScope.launch {
            naviService?.clientIps?.collectLatest { ips ->
                updateClientDisplay(ips)
            }
        }
        lifecycleScope.launch {
            naviService?.bleStatus?.collectLatest { status ->
                updateBleStatus(status, naviService?.bleClientCount?.value ?: 0)
            }
        }
        lifecycleScope.launch {
            naviService?.bleClientCount?.collectLatest { count ->
                updateBleStatus(naviService?.bleStatus?.value ?: BleGattServer.Status.STOPPED, count)
            }
        }
        lifecycleScope.launch {
            naviService?.bleStatusMessage?.collectLatest { message ->
                if (!message.isNullOrEmpty()) {
                    tvBleStatus.text = "BLE: $message"
                    tvBleStatus.setTextColor(android.graphics.Color.parseColor("#FFB84D"))
                }
            }
        }
        lifecycleScope.launch {
            naviService?.lastDiscoveryIp?.collectLatest { ip ->
                if (ip != null) {
                    tvClientCount.text = "已配对: $ip (UDP发现)"
                    tvClientCount.setTextColor(android.graphics.Color.parseColor("#00D2FF"))
                }
            }
        }
        lifecycleScope.launch {
            naviService?.lastDataTime?.collectLatest { time ->
                if (time > 0) {
                    tvLastUpdate.text = "最后数据: ${timeFormat.format(Date(time))}"
                    tvDataStatus.text = "● 高德数据接收正常"
                    tvDataStatus.setTextColor(android.graphics.Color.parseColor("#00FF88"))
                }
            }
        }
        // 定时刷新预览+频率统计
        lifecycleScope.launch {
            while (true) {
                kotlinx.coroutines.delay(1000)
                updatePreviewData()
                updateSendFreq()
            }
        }
    }

    private fun updateBleStatus(status: BleGattServer.Status, clientCount: Int) {
        val (text, color) = when (status) {
            BleGattServer.Status.STOPPED ->
                "BLE: 未运行" to "#8899AA"
            BleGattServer.Status.STARTING ->
                "BLE: 正在启动" to "#FFB84D"
            BleGattServer.Status.ADVERTISING ->
                "BLE: 广播中，等待接收端" to "#00D2FF"
            BleGattServer.Status.CONNECTED ->
                "BLE: 已连接 $clientCount 个接收端" to "#00FF88"
            BleGattServer.Status.ERROR ->
                "BLE: 不可用" to "#FF4444"
        }
        tvBleStatus.text = text
        tvBleStatus.setTextColor(android.graphics.Color.parseColor(color))
    }

    private fun updateClientDisplay(ips: List<String>) {
        when {
            ips.isNotEmpty() -> {
                val ipText = ips.joinToString(", ")
                tvClientCount.text = "已连接: $ipText"
                tvClientCount.setTextColor(android.graphics.Color.parseColor("#00FF88"))
                // 新连接时记日志
                val newIp = ips.first()
                if (newIp != lastConnectedIp) {
                    addLog("✓ 接收端已连接: $newIp", isImportant = true)
                    lastConnectedIp = newIp
                }
            }
            else -> {
                if (lastConnectedIp != null) {
                    // 刚断开，记录日志并重置
                    addLog("✗ 接收端已断开: $lastConnectedIp", isImportant = true)
                    tvClientCount.text = "已断开 | 最后: $lastConnectedIp"
                    tvClientCount.setTextColor(android.graphics.Color.parseColor("#FFB84D"))
                    lastConnectedIp = null
                } else {
                    tvClientCount.text = "等待接收端连接..."
                    tvClientCount.setTextColor(android.graphics.Color.parseColor("#8899AA"))
                }
            }
        }
    }

    private fun updateStatusUI(status: TcpServer.ServerStatus) {
        runOnUiThread {
            val ip = naviService?.getLocalIpAddress() ?: "获取中..."
            tvIpAddress.text = "本机IP: $ip (TCP:8899 | UDP:8898)"

            when (status) {
                TcpServer.ServerStatus.RUNNING -> {
                    tvStatus.text = "● 服务运行中"
                    tvStatus.setTextColor(android.graphics.Color.parseColor("#00FF88"))
                    btnToggle.text = "停止服务"
                    btnToggle.setBackgroundColor(android.graphics.Color.parseColor("#FF4444"))
                    layoutDataPreview.visibility = View.VISIBLE
                }
                TcpServer.ServerStatus.STARTING -> {
                    tvStatus.text = "◉ 正在启动..."
                    tvStatus.setTextColor(android.graphics.Color.parseColor("#FFB84D"))
                    btnToggle.text = "启动中..."
                }
                TcpServer.ServerStatus.ERROR -> {
                    tvStatus.text = "✕ 服务异常"
                    tvStatus.setTextColor(android.graphics.Color.parseColor("#FF4444"))
                    btnToggle.text = "重新启动"
                    btnToggle.setBackgroundColor(android.graphics.Color.parseColor("#00D2FF"))
                }
                TcpServer.ServerStatus.STOPPED -> {
                    tvStatus.text = "○ 服务未运行"
                    tvStatus.setTextColor(android.graphics.Color.parseColor("#8899AA"))
                    btnToggle.text = "启动服务"
                    btnToggle.setBackgroundColor(android.graphics.Color.parseColor("#00D2FF"))
                    tvDataStatus.text = "○ 等待高德导航数据..."
                    tvDataStatus.setTextColor(android.graphics.Color.parseColor("#8899AA"))
                    layoutDataPreview.visibility = View.GONE
                    tvSendFreq.text = "高德广播: 0次 | TCP发送: 0次"
                    tvClientCount.text = "等待接收端连接..."
                    tvClientCount.setTextColor(android.graphics.Color.parseColor("#8899AA"))
                    lastConnectedIp = null
                }
            }
        }
    }

    private fun updatePreviewData() {
        val data = NaviServerService.currentNaviData ?: return
        runOnUiThread {
            tvPreviewRoad.text = "当前道路: ${data.currentRoadName.ifEmpty { "---" }}"
            tvPreviewNext.text = "下一道路: ${data.nextRoadName.ifEmpty { "---" }}"
            tvPreviewDist.text = "剩余距离: ${if (data.routeRemainDist > 0) "${data.routeRemainDist}m" else "---"}"
            tvPreviewSpeed.text = "当前速度: ${data.currentSpeed}km/h | 限速: ${if (data.speedLimit > 0) "${data.speedLimit}km/h" else "---"}"
            tvPreviewIcon.text = "转向图标: ${data.iconType} | 导航类型: ${data.naviType}"

            // 车道线预览
            if (data.laneCount > 0 && data.laneInfoList.isNotEmpty()) {
                val laneDesc = buildString {
                    append("车道: ${data.laneCount}车道 | ")
                    append("方向: [${data.laneInfoList.joinToString(",")}]")
                    if (data.laneActiveList.isNotEmpty()) {
                        append(" | 推荐: [${data.laneActiveList.joinToString(",")}]")
                    }
                }
                tvPreviewLane.text = laneDesc
                tvPreviewLane.setTextColor(android.graphics.Color.parseColor("#00FF88"))
            } else {
                tvPreviewLane.text = "车道线: --- (未收到)"
                tvPreviewLane.setTextColor(android.graphics.Color.parseColor("#8899AA"))
            }

            // 推荐车道
            if (data.laneActiveList.isNotEmpty()) {
                tvPreviewLaneActive.text = "推荐车道: [${data.laneActiveList.joinToString(",")}]"
                tvPreviewLaneActive.setTextColor(android.graphics.Color.parseColor("#FFB84D"))
            } else {
                tvPreviewLaneActive.text = "推荐车道: ---"
                tvPreviewLaneActive.setTextColor(android.graphics.Color.parseColor("#6B7B8D"))
            }

            // TMC路况预览
            if (data.tmcSegments.isNotEmpty()) {
                val tmcDesc = buildString {
                    append("路况(${data.tmcSegments.size}段): ")
                    data.tmcSegments.forEachIndexed { i, seg ->
                        if (i > 0) append(", ")
                        val statusName = when (seg.type) {
                            0 -> "畅"
                            1 -> "缓"
                            2 -> "堵"
                            3 -> "严"
                            4 -> "?"
                            else -> "?"
                        }
                        append("${statusName}${seg.length}m")
                    }
                }
                tvPreviewTmc.text = tmcDesc
                tvPreviewTmc.setTextColor(android.graphics.Color.parseColor("#00FF88"))
            } else {
                tvPreviewTmc.text = "路况TMC: --- (未收到)"
                tvPreviewTmc.setTextColor(android.graphics.Color.parseColor("#8899AA"))
            }
        }
    }

    private fun updateSendFreq() {
        val service = naviService ?: return
        val amapCount = service.amapReceiveCount
        val tcpCount = service.sendCount
        tvSendFreq.text = "高德广播: ${amapCount}次 | TCP: ${tcpCount}次 | BLE: ${service.bleSendCount}次"
        if (logMode == 2 && amapCount > 0) {
            val now = System.currentTimeMillis()
            val interval = if (lastSendTime > 0 && now > lastSendTime) "${(now - lastSendTime) / 1000}s前" else "刚刚"
            lastSendTime = now
            addLog("[$interval] 高德#${amapCount} | TCP发送#${tcpCount} (客户端:${service.clientCount.value})")
        }
    }

    /**
     * @param msg 日志内容
     * @param isImportant true=连接/断开事件，简洁模式也显示
     */
    private fun addLog(msg: String, isImportant: Boolean = false) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logBuilder.append("[$time] $msg\n")
        val lines = logBuilder.lines()
        if (lines.size > 50) {
            logBuilder.clear()
            lines.takeLast(40).forEach { logBuilder.append(it).append("\n") }
        }
        // 0=关闭不显示, 1=简洁仅重要, 2=详细全显示
        val shouldShow = logMode == 2 || (logMode == 1 && isImportant)
        if (shouldShow) {
            runOnUiThread {
                tvLog.text = logBuilder.toString()
                scrollLog.fullScroll(View.FOCUS_DOWN)
            }
        }
    }

    override fun onDestroy() {
        if (isBound) { unbindService(serviceConnection); isBound = false }
        super.onDestroy()
    }
}
