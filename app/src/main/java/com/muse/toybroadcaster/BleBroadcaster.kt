package com.muse.toybroadcaster

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.util.Log

/**
 * BLE 广播器：把 payload 作为 Manufacturer Specific Data（company_id=0xFF）持续广播。
 *
 * 玩具是"广播收听"型（BLE Central），只监听 advertising 里的 mfr data，
 * 不需要 service UUID（实机验证过）。所以这里只 addManufacturerData。
 */
class BleBroadcaster(private val context: Context) {

    companion object {
        private const val TAG = "BleBroadcaster"
        private const val COMPANY_ID = 0xFF // 实机验证用的 company_id
    }

    private var advertiser: BluetoothLeAdvertiser? = null
    @Volatile private var started = false

    private val callback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            started = true
            Log.i(TAG, "广播启动成功")
        }

        override fun onStartFailure(errorCode: Int) {
            started = false
            Log.e(TAG, "广播启动失败 errorCode=$errorCode")
        }
    }

    /** 当前是否处于广播中。 */
    val isAdvertising: Boolean get() = started

    /**
     * 开始广播指定 payload。调用方需已申请 BLUETOOTH_ADVERTISE（API>=31）或 BLUETOOTH（API<31）。
     * @return 是否成功发起了 startAdvertising（回调 onStartSuccess 才代表真正成功）
     */
    @SuppressLint("MissingPermission")
    fun start(payload: ByteArray): Boolean {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter
        if (adapter == null || !adapter.isEnabled) {
            Log.e(TAG, "蓝牙未开启")
            return false
        }
        val adv = adapter.bluetoothLeAdvertiser
        if (adv == null) {
            Log.e(TAG, "设备不支持 BLE 广播")
            return false
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setTimeout(0) // 0 = 无限广播
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addManufacturerData(COMPANY_ID, payload)
            .build()

        advertiser = adv
        adv.startAdvertising(settings, data, callback)
        return true
    }

    /** 更换载荷：先停再按新载荷重启，保证玩具读到新命令。 */
    @SuppressLint("MissingPermission")
    fun update(payload: ByteArray) {
        stop()
        start(payload)
    }

    /** 停止广播。 */
    fun stop() {
        started = false
        try {
            advertiser?.stopAdvertising(callback)
        } catch (e: Exception) {
            Log.w(TAG, "停止广播异常", e)
        }
        advertiser = null
    }
}
