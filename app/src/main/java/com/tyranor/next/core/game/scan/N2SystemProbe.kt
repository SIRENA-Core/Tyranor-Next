package com.tyranor.next.core.game.scan

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object N2SystemProbe {
    private val npaMagic = byteArrayOf(0x4e, 0x50, 0x41, 1, 0, 0, 0)

    fun isNpa(head: ByteArray?): Boolean =
        head != null && head.size >= 41 && npaMagic.indices.all { head[it] == npaMagic[it] }

    // 旧版 PAK 没有文本签名，版本号与 256 字节标题后的固定字段必须同时匹配。
    fun isLegacyPak(head: ByteArray?): Boolean {
        if (head == null || head.size < 0x114) return false
        val header = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        return header.getInt(0) == 3 && header.getInt(0x104) == 100
    }
}
