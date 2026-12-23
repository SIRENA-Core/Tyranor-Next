package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.game.guide.objects
import com.tyranor.next.core.game.storage.GameKeys
import com.tyranor.next.core.game.storage.dossierDataKey
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 数据库 v7 的档案行里，决定数据位置的几列。 */
internal data class DossierV7Row(val id: String, val dataKey: String, val pendingMoves: String?)

/** 升到 v8 之后的键与剩余步骤。 */
internal data class DossierV7Result(val keys: GameKeys, val pendingMoves: String?)

/**
 * v7（只随测试包发布过）每份档案只有一个数据键，设置、书笺和攻略靠搬动换位置。v8 不再搬这三项：
 * 把没搬完的步骤倒推回去，让键直接指向数据现在所在的位置。时长和存档的步骤照旧续做。
 */
internal fun upgradeV7Dossiers(rows: List<DossierV7Row>): Map<String, DossierV7Result> {
    val journals = rows.associate { it.id to moves(it.pendingMoves) }
    fun keys(store: String): Map<String, String> {
        val traced = rows.associate { row ->
            row.id to journals.values.fold(row.dataKey) { start, journal ->
                journal.asReversed().fold(start) { key, move ->
                    if (move.optString("store") == store && move.optString("to") == key) move.optString("from") else key
                }
            }
        }
        // 同一路径换过游戏、旧数据还没搬走时，那份数据归搬走的一方，新档案改用自己的空键。
        val claimed = rows.filter { traced[it.id] != it.dataKey }.mapNotNullTo(HashSet()) { traced[it.id] }
        return rows.associate { row ->
            val key = traced.getValue(row.id)
            row.id to if (key == row.dataKey && key in claimed) dossierDataKey(row.id) else key
        }
    }
    val settings = keys("SETTINGS")
    val notes = keys("NOTES")
    val guides = keys("GUIDE")
    val kept = DossierStore.entries.mapTo(HashSet()) { it.name }
    return rows.associate { row ->
        val left = journals.getValue(row.id).filter { it.optString("store") in kept }
        row.id to DossierV7Result(
            GameKeys(row.dataKey, settings.getValue(row.id), notes.getValue(row.id), guides.getValue(row.id)),
            left.takeIf { it.isNotEmpty() }?.let { JSONArray(it).toString() },
        )
    }
}

private fun moves(text: String?): List<JSONObject> = try {
    if (text.isNullOrBlank()) emptyList() else JSONArray(text).objects()
} catch (_: JSONException) {
    emptyList()
}
