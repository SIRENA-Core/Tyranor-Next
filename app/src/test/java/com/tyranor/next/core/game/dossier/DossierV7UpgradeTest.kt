package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.game.storage.GameKeys
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 单一数据键的 v7 档案带着没搬完的步骤升级时，键要指向数据实际所在的位置。 */
class DossierV7UpgradeTest {
    private fun move(store: String, from: String, to: String) =
        JSONObject().put("store", store).put("from", from).put("to", to).put("engine", "ONS")

    private fun journal(vararg moves: JSONObject) = JSONArray(moves.toList()).toString()

    private fun stores(journal: String?) = journal?.let { text ->
        val array = JSONArray(text)
        (0 until array.length()).map { array.getJSONObject(it).getString("store") }
    }

    @Test
    fun rowsWithoutPendingStepsKeepTheirSingleKey() {
        val result = upgradeV7Dossiers(listOf(DossierV7Row("a", "/games/a", null)))
        assertEquals(GameKeys.of("/games/a"), result.getValue("a").keys)
        assertNull(result.getValue("a").pendingMoves)
    }

    @Test
    fun unfinishedUnlinkPointsBackAtTheDataStillUnderThePath() {
        // 解除关联：设置已经搬完并划掉，书笺和攻略还在原路径。
        val result = upgradeV7Dossiers(
            listOf(
                DossierV7Row(
                    "old", "dossier:old",
                    journal(
                        move("NOTES", "/games/a", "dossier:old"), move("GUIDE", "/games/a", "dossier:old"),
                        move("SAVES", "/games/a", "dossier:old"),
                    ),
                ),
                DossierV7Row("fresh", "/games/a", null),
            ),
        )
        val old = result.getValue("old")
        assertEquals(GameKeys("dossier:old", "dossier:old", "/games/a", "/games/a"), old.keys)
        assertEquals(listOf("SAVES"), stores(old.pendingMoves))
        // 新游戏不能读到还没搬走的书笺和攻略。
        assertEquals(
            GameKeys("/games/a", "/games/a", "dossier:fresh", "dossier:fresh"), result.getValue("fresh").keys,
        )
    }

    @Test
    fun unfinishedLinkIsTracedThroughBothDossiers() {
        // 关联 D(dossier:d) 到 /new：当前游戏 R 的书笺先让到 dossier:r，档案的书笺再搬到 /new；两步都没做。
        val result = upgradeV7Dossiers(
            listOf(
                DossierV7Row(
                    "d", "/new",
                    journal(
                        move("PLAYTIME", "/new", "/new"),
                        move("NOTES", "/new", "dossier:r"), move("NOTES", "dossier:d", "/new"),
                    ),
                ),
                DossierV7Row("r", "dossier:r", null),
            ),
        )
        assertEquals("dossier:d", result.getValue("d").keys.notes)
        assertEquals("/new", result.getValue("r").keys.notes)
        assertEquals("/new", result.getValue("d").keys.settings)
        assertEquals(listOf("PLAYTIME"), stores(result.getValue("d").pendingMoves))
    }

    @Test
    fun damagedJournalIsDropped() {
        val result = upgradeV7Dossiers(listOf(DossierV7Row("a", "/games/a", "not json")))
        assertEquals(GameKeys.of("/games/a"), result.getValue("a").keys)
        assertNull(result.getValue("a").pendingMoves)
    }
}
