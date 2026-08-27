package com.muse.toybroadcaster

import android.content.Context
import android.content.SharedPreferences

/**
 * 保存 VPS 地址和授权 token 的轻量封装（SharedPreferences，系统自带）。
 */
object Prefs {
    private const val NAME = "toy_broadcaster_prefs"
    private const val KEY_VPS = "vps_url"
    private const val KEY_TOKEN = "auth_token"

    /** 默认 VPS 地址：留空，由用户自己配置。 */
    const val DEFAULT_VPS = ""
    /** 默认授权 token：留空，由用户自己配置。 */
    const val DEFAULT_TOKEN = ""

    private fun sp(context: Context): SharedPreferences =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getVpsUrl(context: Context): String =
        sp(context).getString(KEY_VPS, "").orEmpty().ifEmpty { DEFAULT_VPS }

    fun getToken(context: Context): String =
        sp(context).getString(KEY_TOKEN, "").orEmpty().ifEmpty { DEFAULT_TOKEN }

    fun save(context: Context, vpsUrl: String, token: String) {
        sp(context).edit()
            .putString(KEY_VPS, vpsUrl.trim())
            .putString(KEY_TOKEN, token.trim())
            .apply()
    }
}
