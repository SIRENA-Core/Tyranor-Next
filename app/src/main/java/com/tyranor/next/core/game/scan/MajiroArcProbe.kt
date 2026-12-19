package com.tyranor.next.core.game.scan

internal object MajiroArcProbe {
    const val HEADER_SIZE = 15
    private val signatures = (1..3).map { "MajiroArcV$it.000".toByteArray(Charsets.US_ASCII) }

    fun matches(head: ByteArray?): Boolean =
        head != null && head.size >= HEADER_SIZE &&
            signatures.any { magic -> magic.indices.all { head[it] == magic[it] } }
}
