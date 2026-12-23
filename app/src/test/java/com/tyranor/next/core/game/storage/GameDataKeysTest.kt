package com.tyranor.next.core.game.storage

import android.content.Context
import com.core.engine.GameDataKeyAliases
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.testing.InMemoryPreferencesContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GameDataKeysTest {
    private val context = InMemoryPreferencesContext()

    @Before
    fun setUp() = GameDataKeys.resetForTest()

    @After
    fun tearDown() = GameDataKeys.resetForTest()

    private fun prefs() = context.getSharedPreferences(GameDataKeyAliases.PREFS, Context.MODE_PRIVATE)

    private fun row(id: String, uri: String, keys: GameKeys = GameKeys.of(uri)) = GameDossierEntity.create(
        id, ScanGame("t", uri, EngineType.ONS, "arc.nsa"), now = 1L, keys = keys,
    )

    /** 主进程写的对照与引擎子进程读到的必须一致。 */
    private fun assertEngineSees(uri: String, keys: GameKeys) {
        assertEquals(keys.settings, GameDataKeyAliases.settingsKey(context, uri))
        assertEquals(keys.playtime, GameDataKeyAliases.playtimeKey(context, uri))
    }

    @Test
    fun upgradedInstallReadsEverythingByPathWithoutWritingAnything() {
        assertEquals(GameKeys.of("/games/a"), GameDataKeys.of(context, "/games/a"))
        GameDataKeys.publish(context, listOf(row("a", "/games/a"), row("b", "/games/b")))
        assertTrue(prefs().all.isEmpty())
        assertEngineSees("/games/a", GameKeys.of("/games/a"))
    }

    @Test
    fun onlyKeysThatDifferFromThePathAreRecorded() = runBlocking {
        val moved = GameKeys("/old", "/old", "/games/a", "dossier:x")
        GameDataKeys.publish(context, listOf(row("a", "/games/a", moved), row("b", "/games/b")))
        assertEquals(setOf("/games/a"), prefs().all.keys)
        assertEquals(moved, GameDataKeys.of(context, "/games/a"))
        assertEquals(moved, GameDataKeys.observe(context, "/games/a").first())
        assertEngineSees("/games/a", moved)

        // 进程重启后从对照表读回。
        GameDataKeys.resetForTest()
        assertEquals(moved, GameDataKeys.of(context, "/games/a"))

        GameDataKeys.publish(context, listOf(row("a", "/games/a")))
        assertTrue(prefs().all.isEmpty())
        assertEquals(GameKeys.of("/games/a"), GameDataKeys.of(context, "/games/a"))
    }

    @Test
    fun assignmentAppliesBeforeTheRowIsSavedAndYieldsToTheDatabase() {
        val own = GameKeys.of("dossier:new")
        GameDataKeys.assign(context, mapOf("/games/a" to DossierAssignment("new", own)))
        assertEquals(own, GameDataKeys.of(context, "/games/a"))
        assertEngineSees("/games/a", own)

        // 别的档案提交时，还没落库的分配继续有效。
        GameDataKeys.publish(context, listOf(row("b", "/games/b")))
        assertEquals(own, GameDataKeys.of(context, "/games/a"))

        val saved = GameKeys.of("/games/a")
        GameDataKeys.publish(context, listOf(row("a", "/games/a", saved)))
        assertEquals(saved, GameDataKeys.of(context, "/games/a"))
        assertTrue(GameDataKeys.assignments().isEmpty())
    }

    @Test
    fun removedGameKeepsItsKeysUntilAnotherGameClaimsThePath() {
        // /games/a 的路径键属于更早的档案；后来的游戏离库后，迟到的写入不能落进那份档案。
        val earlier = row("old", "/games/a").copy(boundUri = null)
        val own = GameKeys.of("dossier:b")
        val removed = row("b", "/games/a", own).copy(boundUri = null, reattachUri = "/games/a")
        GameDataKeys.publish(context, listOf(earlier, removed))
        assertEquals(own, GameDataKeys.of(context, "/games/a"))

        val next = GameKeys.of("dossier:c")
        GameDataKeys.assign(context, mapOf("/games/a" to DossierAssignment("c", next)))
        // 新条目落库之前别的档案又提交了一次，离线档案不能把路径抢回去。
        GameDataKeys.publish(context, listOf(earlier, removed))
        assertEquals(next, GameDataKeys.of(context, "/games/a"))
        assertEngineSees("/games/a", next)
    }

    @Test
    fun damagedAliasFallsBackToThePath() {
        prefs().edit().putString("/games/a", "not json").putString("/games/b", "{}").commit()
        for (uri in listOf("/games/a", "/games/b", "/games/c")) {
            assertEquals(GameKeys.of(uri), GameDataKeys.of(context, uri))
            assertEngineSees(uri, GameKeys.of(uri))
        }
    }
}
