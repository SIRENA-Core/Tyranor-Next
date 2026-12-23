package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameDossierEntity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 按文件夹名存放的独立存档可能同时属于几个条目，搬走或删除前要核对全部占用者。 */
class DossierSaveSharingTest {
    private fun game(uri: String, engine: EngineType = EngineType.ONS) = ScanGame("t", uri, engine, "arc.nsa")

    private fun detached(id: String, uri: String, engine: EngineType = EngineType.ONS) =
        GameDossierEntity.create(id, game(uri, engine), now = 1L, boundUri = null, reattachUri = uri, detachedAt = 2L)

    private fun directoryOf(game: ScanGame): File? =
        if (game.engine == EngineType.UNKNOWN) null else File("/save", File(game.uri).name)

    private fun shared(ownKey: String, claimants: List<ScanGame>) =
        sharesSaveDirectory(File("/save/Game"), claimants, setOf(ownKey), ::directoryOf)

    @Test
    fun anotherDetachedDossierWithTheSameFolderNameKeepsTheDirectory() {
        val claimants = detachedClaimants(listOf(detached("a", "/first/Game"), detached("b", "/second/Game")))
        assertTrue(shared("/first/Game", claimants))
        assertTrue(shared("/second/Game", claimants))
        // 其中一份删掉之后，剩下的一份不再与别人共用。
        assertFalse(shared("/second/Game", detachedClaimants(listOf(detached("b", "/second/Game")))))
    }

    @Test
    fun parkedAndLinkedDossiersDoNotClaimTheOldDirectory() {
        val row = detached("a", "/first/Game")
        val parked = row.copy(reattachUri = null)
        val linked = row.copy(boundUri = "/first/Game", detachedAt = null)
        assertTrue(detachedClaimants(listOf(parked, linked)).isEmpty())
    }

    @Test
    fun claimFollowsTheReattachPathRatherThanTheLastPath() {
        val row = detached("a", "/first/Game").copy(lastUri = "/moved/Other")
        assertEquals("/first/Game", detachedClaimants(listOf(row)).single().uri)
    }

    @Test
    fun libraryGamesStillClaimAndUnrelatedEntriesDoNot() {
        assertTrue(shared("/first/Game", listOf(game("/library/Game"))))
        assertFalse(shared("/first/Game", listOf(game("/library/Other"))))
        // 按 URI 区分目录的引擎和引擎未知的历史档案不会占用同名目录。
        assertFalse(shared("/first/Game", listOf(game("/library/Game", EngineType.KIRIKIRI))))
        assertFalse(shared("/first/Game", detachedClaimants(listOf(detached("c", "/lost/Game", EngineType.UNKNOWN)))))
    }
}
