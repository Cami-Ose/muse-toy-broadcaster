package com.muse.toybroadcaster

/**
 * rf_payload 广播载荷生成（从 Python 复刻，算法经实机验证）。
 *
 * 结构（输出 = prefixLen + cmdLen + 5 字节）:
 *   [0] = invert8(0x71), [1] = invert8(0x0f), [2] = invert8(0x55)
 *   [3..] = invert8(prefix 倒序), 中间 = cmd 原序, 末尾 2 字节 = CRC16 小端
 * 然后整段先经 whitening(seed=0x3f) 再经 whitening(seed=0x25)。
 *
 * 已验证：prefix="wbMSE"，cmd=单字节模式码（抓到 0x00/0x02/0x06）。
 * 实机测试：手机 nRF Connect 广播 mfr=company 0xFF + payload（不含 service UUID）玩具即动。
 */
object Payload {

    /** "wbMSE" —— 与 Muse app 完全一致的固定前缀。 */
    val PREFIX: ByteArray = byteArrayOf(0x77, 0x62, 0x4d, 0x53, 0x45)

    /** 8 位位反转。 */
    fun invert8(c: Int): Int {
        var r = 0
        for (i in 0 until 8) {
            if (c and (1 shl i) != 0) r = r or (1 shl (7 - i))
        }
        return r and 0xFF
    }

    /** 16 位位反转。 */
    fun invert16t(x: Int): Int {
        var r = 0
        for (i in 0 until 16) {
            if (x and (1 shl i) != 0) r = r or (1 shl (15 - i))
        }
        return r and 0xFFFF
    }

    /** CRC16：prefix 倒序处理（原字节），cmd 正序处理（字节先 invert8）。 */
    fun checkCrc16(prefix: ByteArray, cmd: ByteArray): Int {
        var crc = 0xFFFF
        for (i in prefix.indices.reversed()) {
            crc = crc xor ((prefix[i].toInt() and 0xFF) shl 8)
            for (j in 0 until 8) {
                crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) else (crc shl 1)
            }
        }
        for (b in cmd) {
            val bb = invert8(b.toInt() and 0xFF)
            crc = crc xor (bb shl 8)
            for (j in 0 until 8) {
                crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) else (crc shl 1)
            }
        }
        crc = invert16t(crc and 0xFFFF)
        crc = (crc.inv()) and 0xFFFF
        return crc
    }

    /** 白化 LFSR 初始状态。 */
    fun whiteningInit(seed: Int): IntArray =
        intArrayOf(
            1,
            (seed shr 5) and 1,
            (seed shr 4) and 1,
            (seed shr 3) and 1,
            (seed shr 2) and 1,
            (seed shr 1) and 1,
            seed and 1,
        )

    /** 字节级白化（in-place 变异传入的 state）。 */
    fun whiteningEncode(data: ByteArray, state: IntArray): ByteArray {
        val out = data.copyOf()
        for (idx in out.indices) {
            val b = out[idx].toInt() and 0xFF
            val s0 = state[0]; val s1 = state[1]; val s2 = state[2]; val s3 = state[3]
            val s4 = state[4]; val s5 = state[5]; val s6 = state[6]
            val t1 = s6 xor s3
            val t2 = s5 xor s2
            val t3 = s4 xor s1
            val t4 = t1 xor s0
            val t6 = t2 xor s6
            val t7 = t2 xor s3
            val t8 = t3 xor s5
            val t9 = t4 xor s4
            val e0 = s6 xor (b and 1)
            val e1 = (b and 2) xor (s5 shl 1)
            val e2 = (b and 4) xor (s4 shl 2)
            val e3 = (b and 8) xor (t1 shl 3)
            val e4 = (b and 0x10) xor (t2 shl 4)
            val e5 = (b and 0x20) xor (t3 shl 5)
            val e6 = (b and 0x40) xor (t4 shl 6)
            val e7 = (b and 0x80) xor (t6 shl 7)
            out[idx] = ((e0 + e1 + e2 + e3 + e4 + e5 + e6 + e7) and 0xFF).toByte()
            state[0] = t6; state[1] = t4; state[2] = t3; state[3] = t2
            state[4] = t7; state[5] = t9; state[6] = t8
        }
        return out
    }

    /** 生成广播载荷（prefix + 单字节模式码）。 */
    fun rfPayload(prefix: ByteArray, cmd: ByteArray): ByteArray {
        val pl = prefix.size
        val cl = cmd.size
        val temp = ByteArray(pl + cl + 20)
        temp[0x0f] = 0x71.toByte()
        temp[0x10] = 0x0f.toByte()
        temp[0x11] = 0x55.toByte()
        for (i in 0 until pl) temp[0x12 + i] = prefix[pl - 1 - i]
        for (i in 0 until cl) temp[0x12 + pl + i] = cmd[i]
        for (i in 0 until pl + 3) temp[0x0f + i] = invert8(temp[0x0f + i].toInt() and 0xFF).toByte()
        val crc = checkCrc16(prefix, cmd)
        temp[0x12 + pl + cl] = (crc and 0xFF).toByte()
        temp[0x12 + pl + cl + 1] = ((crc shr 8) and 0xFF).toByte()
        val inner = whiteningEncode(temp.copyOfRange(0x12, 0x12 + pl + cl + 2), whiteningInit(0x3f))
        for (i in inner.indices) temp[0x12 + i] = inner[i]
        val whole = whiteningEncode(temp, whiteningInit(0x25))
        val outLen = pl + cl + 5
        return whole.copyOfRange(0x0f, 0x0f + outLen)
    }
}
