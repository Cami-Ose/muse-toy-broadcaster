package com.muse.toybroadcaster

import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 连 VPS 收命令的 SSE 客户端（零第三方依赖，HttpURLConnection + org.json）。
 *
 * 流程：
 *  1. GET {VPS}/access?t={token} 拿 gate_auth cookie
 *  2. GET {VPS}/events?page=sex 长连接，逐行解析 `data:` 帧
 *  3. 断线自动重连（指数退避 1s → 30s）
 *
 * 所有回调都在后台线程触发。
 */
class SseClient(
    private val baseUrl: String,
    private val token: String,
    private val onCommand: (JSONObject) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    companion object {
        private const val TAG = "SseClient"
        private const val INITIAL_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 30_000L
    }

    private val running = AtomicBoolean(false)
    private var thread: Thread? = null

    /** gate_auth cookie 值，供状态回传复用。 */
    @Volatile
    var gateAuth: String? = null
        private set

    /** 启动后台收命令线程（幂等）。 */
    fun start() {
        if (running.getAndSet(true)) return
        thread = Thread({ runLoop() }, "sse-client").apply { start() }
    }

    /** 停止并中断后台线程。 */
    fun stop() {
        running.set(false)
        thread?.interrupt()
        thread = null
    }

    private fun runLoop() {
        var backoff = INITIAL_BACKOFF_MS
        while (running.get()) {
            try {
                connectAndListen()
                backoff = INITIAL_BACKOFF_MS // 正常走完一段 → 快速重连
            } catch (e: Exception) {
                if (!running.get()) break
                Log.e(TAG, "SSE 连接异常", e)
                onStatus("SSE 断开: ${e.message}")
            }
            if (!running.get()) break
            try {
                Thread.sleep(backoff)
            } catch (ie: InterruptedException) {
                break
            }
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    /** 鉴权并建立 SSE 长连接，逐行读。异常抛出交给外层重连。 */
    private fun connectAndListen() {
        val auth = fetchGateAuth() ?: throw IOException("无法获取 gate_auth")
        gateAuth = auth

        val conn = URL("$baseUrl/events?page=sex&kind=app").openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 0 // 无限：SSE 是长连接，读到服务器关闭为止
        conn.setRequestProperty("Accept", "text/event-stream")
        conn.setRequestProperty("Cookie", "gate_auth=$auth")
        conn.requestMethod = "GET"

        val code = conn.responseCode
        if (code != 200) {
            conn.disconnect()
            throw IOException("events HTTP $code")
        }
        onStatus("已连接 VPS，等待命令")

        val reader = BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8))
        try {
            var line = reader.readLine()
            while (running.get() && line != null) {
                if (line.startsWith("data:")) {
                    val payload = line.removePrefix("data:").trim()
                    if (payload.isNotEmpty()) dispatch(payload)
                }
                line = reader.readLine()
            }
        } finally {
            reader.close()
            conn.disconnect()
        }
    }

    /** GET {VPS}/access?t={token}，从 Set-Cookie 里取 gate_auth。 */
    private fun fetchGateAuth(): String? {
        val conn = URL("$baseUrl/access?t=$token").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.requestMethod = "GET"
            val code = conn.responseCode
            if (code != 200) return null
            // 遍历所有 Set-Cookie 头，找 gate_auth
            for ((key, values) in conn.headerFields) {
                if (key != null && key.equals("Set-Cookie", ignoreCase = true)) {
                    for (v in values) {
                        val m = Regex("gate_auth=([^;]+)").find(v)
                        if (m != null) return m.groupValues[1]
                    }
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    private fun dispatch(data: String) {
        try {
            val obj = JSONObject(data)
            if (obj.optString("type") == "sex_command") {
                val command = obj.optJSONObject("command") ?: return
                onCommand(command)
            }
        } catch (e: Exception) {
            Log.w(TAG, "解析 SSE 数据失败: $data", e)
        }
    }
}
