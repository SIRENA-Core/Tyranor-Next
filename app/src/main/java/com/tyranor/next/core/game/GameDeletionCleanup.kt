package com.tyranor.next.core.game

import android.content.Context
import com.tyranor.next.core.cover.CoverImageCache
import com.tyranor.next.core.game.dossier.DossierSaves
import com.tyranor.next.core.game.dossier.GameDossiers
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.save.sync.SaveSyncService
import com.tyranor.next.core.game.storage.GameLibraryFacade
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * 游戏移出库之后的收尾（不触碰游戏目录）：应用内独立存档收进游戏档案，清除存档同步状态、
 * 最近打开 / 快捷启动记录。时长、设置、书笺、攻略和封面属于档案，原样保留，只有在「游戏档案」里
 * 永久删除档案时才清理（[GameDossiers.delete]）。
 *
 * 各步骤相互独立，单项失败记录异常继续执行其余项，最终汇总抛出；存档没能收进档案时留在原处，
 * 档案仍能找到它。当 UI 快照封面路径（[extraCoverUri]）与库内最新记录不同时补删这张已经没人用的封面。
 *
 * 取舍（LOGIC-7）：全部步骤（含 [retainSaves]）统一纳入 [NonCancellable]——删除已被
 * 用户显式确认，VM 销毁窗口的协程取消不得让后续步骤被跳过；调用方取消语义不受影响
 * （收尾完成后控制权交还，取消照常生效）。
 */
internal suspend fun cleanupDeletedGame(
    context: Context,
    target: ScanGame,
    extraCoverUri: String? = null,
    retainSaves: suspend (ScanGame) -> Unit = { retainSavesInDossier(context, it) },
) {
    val failures = ArrayList<Exception>()
    suspend fun attempt(action: suspend () -> Unit) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            failures += failure
        }
    }
    withContext(NonCancellable) {
        attempt { retainSaves(target) }
        attempt { GameLibraryFacade.removeRecentGame(context, target.uri) }
        attempt { GameLibraryFacade.removeQuickLaunch(context, target.uri) }
        if (!extraCoverUri.isNullOrBlank() && extraCoverUri != target.coverUri) {
            attempt { CoverImageCache.deleteCachedCover(context, extraCoverUri) }
        }
    }
    if (failures.isNotEmpty()) {
        throw failures.first().also { first -> failures.drop(1).forEach(first::addSuppressed) }
    }
}

private suspend fun retainSavesInDossier(context: Context, game: ScanGame) {
    // 移除没有落库时没有档案接管，此时不动任何存档，也不清同步状态。
    val dossierId = GameDossiers.detachedIdFor(context, game.uri) ?: return
    GameDossiers.refreshRetainedCovers(context)
    SaveSyncService(context).clearGame(game, DossierSaves(context).retention(dossierId, game))
}
