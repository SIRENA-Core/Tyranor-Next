package com.tyranor.next.core.game.playtime

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaytimeTransferTest {
    private val module = "com.example.runtime"

    private fun imported(uri: String) = runtimeModulePlaytimeSnapshots(
        uri, module,
        listOf(
            RuntimeModulePlaytimeRecord(
                recordId = "r1", sessionId = "s1", durationMillis = 1_000L, sessionOrderMillis = 10L,
                wallStartedAtMillis = 10L, endedAtMillis = 1_010L, days = listOf(PlaytimeDay(0L, 1_000L)),
            ),
        ),
    ).single()

    @Test
    fun moduleRecordKeepsMatchingItsFileAfterTheGameMoves() {
        val old = imported("/old")
        val moved = imported("/new")
        // 换键后的 id 与从新位置再次导入得到的 id 相同，主键去重，不会再累计一遍。
        assertEquals(moved.recordId, transferredPlaytimeId(old.recordId, "/old", "/new", module))
        assertEquals(moved.sessionId, transferredPlaytimeId(old.sessionId, "/old", "/new", module))

        // 解除关联再重新关联，经过档案自己的键也能还原。
        val parked = transferredPlaytimeId(old.recordId, "/old", "dossier:id", module)
        assertEquals(moved.recordId, transferredPlaytimeId(parked, "dossier:id", "/new", module))
    }

    @Test
    fun builtInAndForeignRecordsKeepTheirIds() {
        assertEquals("abc-1", transferredPlaytimeId("abc-1", "/old", "/new", module))
        assertEquals("abc-1", transferredPlaytimeId("abc-1", "/old", "/new", ""))
        val other = imported("/other").recordId
        assertEquals(other, transferredPlaytimeId(other, "/old", "/new", module))
    }
}
