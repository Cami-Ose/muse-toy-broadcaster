package com.muse.toybroadcaster

import org.json.JSONObject

/**
 * 把 VPS 下发的 command 对象映射为单字节模式码 + 广播/状态信息。
 *
 * 命令字段：action(set_intensity/set_mode/pulse/stop/status), intensity(0-9), mode(0-8), duration。
 *
 * 模式码映射说明（待实机标定）：
 *  - 抓到过 0x00/0x02/0x06，其中 0x00 是 stop。
 *  - set_mode：先用 mode+1（因为抓到的模式码是 0x02/0x06 而非 0x01/0x05），
 *    但 0x00 是 stop，所以 0x01 可能才是模式 1 —— 具体对应关系需实机标定。
 *  - set_intensity：intensity 1-9 直接对应 0x01-0x09；0 视为 stop。
 */
object CommandMapper {

    /** 映射结果：modeByte 是广播用的单字节模式码。 */
    data class Mapped(
        val modeByte: Int,    // 单字节模式码（0x00-0x09）
        val durationSec: Int, // pulse 专用，单位秒；0 表示常驻
        val intensity: Int,   // 状态回传用
        val mode: Int,        // 状态回传用
        val state: String,    // idle / running
    )

    fun map(command: JSONObject): Mapped {
        val action = command.optString("action")
        val intensity = command.optInt("intensity", 0)
        val mode = command.optInt("mode", 0)
        val duration = command.optInt("duration", 0)

        return when (action) {
            "stop" -> Mapped(0x00, 0, 0, 0, "idle")
            "set_mode" -> {
                val mb = (mode + 1).coerceIn(0x00, 0x09) // 见顶部注释：待实机标定
                Mapped(mb, 0, intensity, mode, if (mb == 0) "idle" else "running")
            }
            "set_intensity" -> {
                val mb = if (intensity <= 0) 0x00 else intensity.coerceIn(1, 9)
                Mapped(mb, 0, intensity, mode, if (mb == 0) "idle" else "running")
            }
            "pulse" -> {
                val mb = if (intensity <= 0) 0x00 else intensity.coerceIn(1, 9)
                Mapped(mb, duration.coerceAtLeast(0), intensity, mode, if (mb == 0) "idle" else "running")
            }
            else -> Mapped(0x00, 0, 0, 0, "idle") // 未知动作安全起见按 stop 处理
        }
    }
}
