package com.tyranor.next.core.game.playtime

import androidx.room.withTransaction

/**
 * 模块时长的记录 id 带有游戏键的摘要。换键时一并换成新键的前缀，之后从新位置再次导入同一份模块记录，
 * 会命中同一个 id，而不是当成新的一段再累计一次。内置引擎的记录 id 是随机值，保持不变。
 */
internal fun transferredPlaytimeId(id: String, from: String, to: String, packageName: String): String {
    if (packageName.isBlank()) return id
    val previous = runtimeModulePlaytimeNamespace(from, packageName)
    return if (id.startsWith(previous)) runtimeModulePlaytimeNamespace(to, packageName) + id.removePrefix(previous) else id
}

internal suspend fun GamePlaytimeDatabase.transferGame(from: String, to: String, packageName: String) = withTransaction {
    val records = records().readGame(from)
    if (records.isEmpty()) return@withTransaction
    val days = days().readGame(from)
    days().deleteGame(from)
    records().deleteGame(from)
    for (record in records) {
        records().merge(
            record.copy(
                recordId = transferredPlaytimeId(record.recordId, from, to, packageName),
                sessionId = transferredPlaytimeId(record.sessionId, from, to, packageName),
                gameUri = to,
            ),
        )
    }
    for (day in days) {
        days().merge(
            day.copy(recordId = transferredPlaytimeId(day.recordId, from, to, packageName), gameUri = to),
        )
    }
}
