package com.muse.toybroadcaster

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 前台服务：承载 BLE 广播 + SSE 收命令 + 状态回传。
 * 开关打开时启动，保证后台广播不被系统杀掉。
 *
 * 状态广播（同进程）：ACTION_STATUS，extra：EXTRA_STATUS / EXTRA_LOG。
 * 服务停止时广播 ACTION_SERVICE_STOPPED，用于界面同步开关。
 */
class ToyService : Service() {

    companion object {
        private const val TAG = "ToyService"
        private const val CHANNEL_ID = "toy_broadcast_channel"
        private const val NOTIF_ID = 1001

        const val ACTION_START = "com.anzhi.toybroadcaster.action.START"
        const val ACTION_STOP = "com.anzhi.toybroadcaster.action.STOP"
        const val ACTION_STATUS = "com.anzhi.toybroadcaster.action.STATUS"
        const val ACTION_SERVICE_STOPPED = "com.anzhi.toybroadcaster.action.STOPPED"
        const val EXTRA_STATUS = "status"
        const val EXTRA_LOG = "log"

        /** 服务是否正在运行（供 Activity 同步开关状态）。 */
        @Volatile
        var isRunning = false

        /** 字节数组 → "aa bb cc" 十六进制字符串，便于日志/排查。 */
        fun bytesToHex(bytes: ByteArray): String {
            val sb = StringBuilder()
            for (b in bytes) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(String.format("%02x", b.toInt() and 0xFF))
            }
            return sb.toString()
        }
    }

    private var broadcaster: BleBroadcaster? = null
    private var sseClient: SseClient? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val reportExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    // 当前运行状态（供状态回传 & pulse 定时停）
    @Volatile private var curState = "idle"
    @Volatile private var curIntensity = 0
    @Volatile private var curMode = 0
    @Volatile private var curModeByte = 0

    private val logLock = Any()
    private val logBuffer = StringBuilder()

    override fun onCreate() {
        super.onCreate()
        createChannel()
        broadcaster = BleBroadcaster(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopAll()
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat()
        isRunning = true
        startBroadcast() // 先广播一个 stop 载荷，让玩具可达
        startSse()
        return START_STICKY
    }

    override fun onDestroy() {
        stopAll()
        isRunning = false
        reportExecutor.shutdownNow()
        sendBroadcast(Intent(ACTION_SERVICE_STOPPED))
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------- 前台通知 ----------------

    private fun startForegroundCompat() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            @Suppress("DEPRECATION")
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(CHANNEL_ID, "玩具广播", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ToyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        builder.setContentTitle("合欢兔广播")
            .setContentText("正在广播中")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(openIntent)
            .addAction(0, "停止", stopIntent)
            .setOngoing(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    // ---------------- BLE 广播 ----------------

    private fun startBroadcast() {
        val stopPayload = Payload.rfPayload(Payload.PREFIX, byteArrayOf(0x00))
        broadcaster?.start(stopPayload)
        appendLog("初始广播 stop 载荷")
    }

    // ---------------- SSE 收命令 ----------------

    private fun startSse() {
        val baseUrl = Prefs.getVpsUrl(this)
        val token = Prefs.getToken(this)
        if (baseUrl.isBlank() || token.isBlank()) {
            updateStatus("未配置 VPS 地址或 Token")
            return
        }
        sseClient = SseClient(
            baseUrl = baseUrl.trimEnd('/'),
            token = token,
            onCommand = { cmd -> handleCommand(cmd) },
            onStatus = { msg -> updateStatus(msg) },
        )
        sseClient?.start()
    }

    /** 收到一条命令（SSE 线程触发）。 */
    private fun handleCommand(command: JSONObject) {
        val action = command.optString("action")
        if (action == "status") {
            // 纯状态查询：不上玩具，直接回传
            reportStatus()
            return
        }

        val mapped = CommandMapper.map(command)
        Log.i(TAG, "收到命令 action=$action modeByte=0x%02x".format(mapped.modeByte))

        // 1. 生成 payload 并广播
        val payload = Payload.rfPayload(Payload.PREFIX, byteArrayOf(mapped.modeByte.toByte()))
        broadcaster?.update(payload)
        appendLog("广播 mode=0x%02x [%s]".format(mapped.modeByte, bytesToHex(payload)))

        // 2. 更新状态
        curState = mapped.state
        curIntensity = mapped.intensity
        curMode = mapped.mode
        curModeByte = mapped.modeByte
        updateStatus(if (mapped.state == "running") "广播中 mode=0x%02x".format(mapped.modeByte) else "已停止")

        // 3. 状态回传
        reportStatus()

        // 4. pulse：duration 秒后自动停（仅当期间没收到新命令）
        if (mapped.durationSec > 0) {
            mainHandler.postDelayed({
                stopPulseIfCurrent(mapped.modeByte)
            }, mapped.durationSec * 1000L)
        }
    }

    private fun stopPulseIfCurrent(modeByte: Int) {
        if (curModeByte != modeByte) return // 期间已换过命令，不误停
        if (curState != "running") return
        val stopPayload = Payload.rfPayload(Payload.PREFIX, byteArrayOf(0x00))
        broadcaster?.update(stopPayload)
        appendLog("pulse 结束，广播 stop 载荷")
        curState = "idle"
        curIntensity = 0
        curMode = 0
        curModeByte = 0
        updateStatus("已停止（pulse 结束）")
        reportStatus()
    }

    private fun stopAll() {
        sseClient?.stop()
        sseClient = null
        broadcaster?.stop()
        curState = "idle"
    }

    // ---------------- 状态回传（StatusReporter） ----------------

    /** POST {VPS}/api/sex/toy-status，带 gate_auth cookie。在线程池里执行，避免阻塞 SSE 线程。 */
    private fun reportStatus() {
        val baseUrl = Prefs.getVpsUrl(this).trimEnd('/')
        val cookie = sseClient?.gateAuth
        if (baseUrl.isBlank() || cookie.isNullOrBlank()) return

        val state = curState
        val intensity = curIntensity
        val mode = curMode
        reportExecutor.execute {
            try {
                val conn = URL("$baseUrl/api/sex/toy-status").openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setRequestProperty("Cookie", "gate_auth=$cookie")
                val body = JSONObject().apply {
                    put("connected", true)
                    put("state", state)
                    put("intensity", intensity)
                    put("mode", mode)
                }
                OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(body.toString()) }
                val code = conn.responseCode
                if (code in 200..299) {
                    Log.i(TAG, "状态回传成功 $body")
                } else {
                    Log.w(TAG, "状态回传 HTTP $code")
                }
                conn.disconnect()
            } catch (e: Exception) {
                Log.w(TAG, "状态回传失败", e)
            }
        }
    }

    // ---------------- 状态 / 日志 广播 ----------------

    private fun appendLog(line: String) {
        synchronized(logLock) {
            logBuffer.appendLine(line)
            if (logBuffer.length > 4000) {
                val idx = logBuffer.indexOf("\n", logBuffer.length / 2)
                if (idx >= 0) logBuffer.delete(0, idx + 1) else logBuffer.setLength(0)
            }
        }
        updateStatus("运行中")
    }

    private fun updateStatus(msg: String) {
        val snapshot = synchronized(logLock) { logBuffer.toString() }
        val i = Intent(ACTION_STATUS)
        i.putExtra(EXTRA_STATUS, msg)
        i.putExtra(EXTRA_LOG, snapshot)
        sendBroadcast(i)
    }
}
