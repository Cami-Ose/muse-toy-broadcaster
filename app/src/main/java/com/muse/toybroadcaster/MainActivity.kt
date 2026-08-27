package com.muse.toybroadcaster

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * 极简主界面：
 *  - VPS 地址 + token 输入框、保存按钮
 *  - 打开/关闭广播开关（控制前台服务）
 *  - 状态文字（连接 / 广播中 / 错误日志）
 */
class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMS = 1001
    }

    private lateinit var etVps: EditText
    private lateinit var etToken: EditText
    private lateinit var btnSave: Button
    private lateinit var swBroadcast: Switch
    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView

    // 权限授权成功后是否要继续启动（开关被 toggle 时置位）
    private var pendingStart = false
    // 防止 setChecked 触发的回调造成死循环
    private var ignoreSwitch = false

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val status = intent?.getStringExtra(ToyService.EXTRA_STATUS) ?: return
            tvStatus.text = status
            val log = intent.getStringExtra(ToyService.EXTRA_LOG)
            if (!log.isNullOrBlank()) tvLog.text = log
        }
    }

    private val stoppedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            setSwitchSilently(false)
            tvStatus.text = "已停止"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etVps = findViewById(R.id.et_vps)
        etToken = findViewById(R.id.et_token)
        btnSave = findViewById(R.id.btn_save)
        swBroadcast = findViewById(R.id.sw_broadcast)
        tvStatus = findViewById(R.id.tv_status)
        tvLog = findViewById(R.id.tv_log)

        etVps.setText(Prefs.getVpsUrl(this))
        etToken.setText(Prefs.getToken(this))

        btnSave.setOnClickListener { saveConfig() }

        swBroadcast.setOnCheckedChangeListener { _, checked ->
            if (ignoreSwitch) return@setOnCheckedChangeListener
            onSwitchChanged(checked)
        }

        // 服务可能在 Activity 重建前就已在跑，恢复开关状态
        setSwitchSilently(ToyService.isRunning)
    }

    override fun onStart() {
        super.onStart()
        // Android 13+ 必须指定 RECEIVER_EXPORTED / NOT_EXPORTED，否则注册非系统广播抛
        // SecurityException 闪退。这两个只收本 App 服务广播，用 NOT_EXPORTED 即可。
        val f = IntentFilter(ToyService.ACTION_STATUS)
        registerReceiver(statusReceiver, f, Context.RECEIVER_NOT_EXPORTED)
        val f2 = IntentFilter(ToyService.ACTION_SERVICE_STOPPED)
        registerReceiver(stoppedReceiver, f2, Context.RECEIVER_NOT_EXPORTED)
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(statusReceiver) }
        runCatching { unregisterReceiver(stoppedReceiver) }
    }

    private fun setSwitchSilently(value: Boolean) {
        ignoreSwitch = true
        swBroadcast.isChecked = value
        ignoreSwitch = false
    }

    private fun onSwitchChanged(checked: Boolean) {
        if (checked) {
            if (!hasAllPermissions()) {
                pendingStart = true
                requestAllPermissions()
                return
            }
            pendingStart = false
            startService()
        } else {
            pendingStart = false
            stopService()
        }
    }

    private fun saveConfig() {
        Prefs.save(this, etVps.text.toString(), etToken.text.toString())
        Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show()
    }

    private fun startService() {
        // 检查蓝牙是否开启
        val bm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        if (bm.adapter == null || !bm.adapter.isEnabled) {
            tvStatus.text = "请先开启蓝牙"
            setSwitchSilently(false)
            return
        }
        val intent = Intent(this, ToyService::class.java).setAction(ToyService.ACTION_START)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        tvStatus.text = "启动中…"
    }

    private fun stopService() {
        val intent = Intent(this, ToyService::class.java).setAction(ToyService.ACTION_STOP)
        startService(intent) // 让服务在 onStartCommand 里收尾并 stopSelf
    }

    // ---------------- 权限 ----------------

    private fun permissionsNeeded(): Array<String> {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            list.add(Manifest.permission.BLUETOOTH_SCAN)
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            list.add(Manifest.permission.BLUETOOTH)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    private fun hasAllPermissions(): Boolean {
        for (p in permissionsNeeded()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false
        }
        return true
    }

    private fun requestAllPermissions() {
        requestPermissions(permissionsNeeded(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            val granted = grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            if (granted && pendingStart) {
                setSwitchSilently(true)
                startService()
            } else if (!granted) {
                tvStatus.text = "缺少权限，无法广播"
            }
            pendingStart = false
        }
    }
}
