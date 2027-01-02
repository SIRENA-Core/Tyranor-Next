package com.tyranor.next.core.game.dossier

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.tyranor.next.core.cover.persistentCoverDir
import com.tyranor.next.core.diagnostics.AppDiagnosticOperation
import com.tyranor.next.core.diagnostics.AppDiagnostics
import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.playtime.GamePlaytimeRepository
import com.tyranor.next.core.game.save.GameSaveManager
import com.tyranor.next.core.game.save.SavePathSafety
import com.tyranor.next.core.game.save.RpgSavePendingStore
import com.tyranor.next.core.game.save.RpgSaveSyncState
import com.tyranor.next.core.game.save.sync.SaveContentHash
import com.tyranor.next.core.game.save.sync.SaveRetention
import com.tyranor.next.core.game.save.sync.SaveSyncError
import com.tyranor.next.core.game.save.sync.SaveSyncException
import com.tyranor.next.core.game.save.sync.SaveSyncLocks
import com.tyranor.next.core.game.save.sync.SaveSyncRuntime
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.GameLibraryDatabase
import com.tyranor.next.core.game.storage.GameLibraryFacade
import com.tyranor.next.core.game.storage.GameLibraryRepository
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException

private const val DOSSIER_KEY_PREFIX = "dossier:"
private const val SAVE_LOCK_WAIT_MS = 5_000L

/** 档案保管的独立存档与应用私有存档目录之间的搬动，并核对目录是否与其他游戏共用。 */
internal class DossierSaves(context: Context) {
    private val app = context.applicationContext
    private val manager = GameSaveManager(app)
    // 应用进程看到的私有目录路径可能经过符号链接（数据隔离的挂载方式），存档安全校验会拒绝；
    // 与 GameSaveManager 的清理流程一致，统一使用规范路径。
    val vault = DossierSaveVault(listOfNotNull(app.filesDir, app.getExternalFilesDir(null)).map(::canonical))

    fun directory(game: ScanGame): File? {
        if (isMkxp(game.engine)) {
            return runCatching { manager.mkxpOverlayRootForGame(game).canonicalFile }.getOrNull()
        }
        return manager.appManagedSaveDirectory(game)?.let(::canonical)
    }

    /** Whether the game's current managed location holds any save files. */
    fun hasSaves(game: ScanGame): Boolean {
        if (isMkxp(game.engine)) {
            return runCatching { manager.mkxpListEntries(game).isNotEmpty() }.getOrDefault(true)
        }
        val directory = directory(game) ?: return false
        return DossierSaveVault.holdsFiles(directory)
    }

    /** Visible save files currently stored for [game] in its managed location (overlay-aware). */
    fun currentSaveFiles(game: ScanGame): List<File> {
        if (isMkxp(game.engine)) {
            return runCatching { manager.mkxpListEntries(game).map { it.file } }.getOrDefault(emptyList())
        }
        val directory = directory(game) ?: return emptyList()
        return DossierSaveVault.files(directory)
    }

    private fun canonical(file: File): File = try {
        file.canonicalFile
    } catch (_: IOException) {
        file.absoluteFile
    }

    /** 可能占用独立存档目录的全部条目：库里的游戏，以及存档还可能留在原位置的离线档案。 */
    suspend fun claimants(includeDetached: Boolean = true): List<ScanGame> {
        val library = GameLibraryFacade.loadGames(app)
        if (!includeDetached) return library
        // 先取库再等写入落库：期间离库的游戏至少会出现在其中一边。
        GameLibraryRepository.awaitPendingWrites()
        return library + detachedClaimants(GameLibraryDatabase.get(app).gameDossierDao().detached())
    }

    /** 部分引擎按文件夹名存放独立存档，同名文件夹的其他条目会用到同一个目录。[ownUris] 是自己的路径。 */
    fun sharedWithOthers(directory: File, claimants: List<ScanGame>, ownUris: Set<String>): Boolean =
        sharesSaveDirectory(directory, claimants, ownUris, ::directory)

    /** [moves] 里还要收走的存档是否就在 [game] 将要使用的目录里；按文件夹名寻址时可能来自别的路径。 */
    fun occupies(moves: List<DossierMove>, game: ScanGame): Boolean {
        val parking = moves.filter { it.store == DossierStore.SAVES && it.to.startsWith(DOSSIER_KEY_PREFIX) }
        if (parking.isEmpty()) return false
        val target = directory(game) ?: return false
        return parking.any { directory(game(it.from, EngineType.valueOf(it.engine))) == target }
    }

    fun versionsDirectory(uri: String): File =
        File(app.noBackupFilesDir, "save_sync/versions/${SaveContentHash.text(uri)}")

    private fun park(
        dossierId: String,
        engine: String,
        directory: File,
        siblings: List<File>,
        uri: String,
        claimants: List<ScanGame>,
        game: ScanGame? = null,
    ) {
        if (game != null && isMkxp(game.engine)) {
            // Overlay saves: vault only the visible save files (not meta/config/cache).
            // Shared overlays keep their content; exclusive overlays are cleared with
            // deletion markers preserved after the vault copy is durable.
            val shared = sharedWithOthers(directory, claimants, setOf(uri))
            val slot = vault.newSlotFor(dossierId, engine, directory)
            val parked = manager.mkxpParkSaves(game, slot, clearOverlay = !shared)
            if (!parked) SavePathSafety.deleteTreeNoFollow(slot)
            return
        }
        if (sharedWithOthers(directory, claimants, setOf(uri))) {
            vault.copyIn(dossierId, engine, directory)
        } else {
            vault.park(dossierId, engine, directory, siblings)
        }
    }

    private fun isMkxp(engine: EngineType): Boolean = isMkxpEngine(engine)

    /** 移除库条目时交给存档门禁使用：在同一把锁内把存档收进档案。 */
    suspend fun retention(dossierId: String, game: ScanGame): SaveRetention {
        val claimants = claimants()
        return object : SaveRetention {
            override fun saves(directory: File, siblings: List<File>) =
                park(dossierId, game.engine.name, directory, siblings, game.uri, claimants, game)

            override fun versions(directory: File) = vault.parkVersions(dossierId, directory)
        }
    }

    /** 独占存档操作：启动、同步和手动导入期间不搬动目录。 */
    suspend fun move(move: DossierMove) {
        val parking = move.to.startsWith(DOSSIER_KEY_PREFIX)
        // 要等库写入落库，必须在拿存档锁之前取。
        val claimants = if (parking) claimants() else emptyList()
        SaveSyncLocks.mutation(SAVE_LOCK_WAIT_MS) {
            synchronized(RpgSaveSyncState.INTEROP_LOCK) {
                val engine = EngineType.valueOf(move.engine)
                if (parking) {
                    val source = game(move.from, engine)
                    val directory = managedDirectory(source) ?: return@synchronized
                    // 待办可能在提交之后、甚至下次启动时才执行，此时游戏也许正在用这个目录。
                    if (SaveSyncRuntime.isGameRunning(app, source)) throw SaveSyncException(SaveSyncError.GAME_RUNNING)
                    park(
                        move.to.removePrefix(DOSSIER_KEY_PREFIX), move.engine, directory,
                        GameSaveManager.transactionSiblings(directory), move.from, claimants, source,
                    )
                    forgetInterop(move.from)
                } else {
                    val target = game(move.to, engine)
                    val directory = managedDirectory(target) ?: return@synchronized
                    if (isMkxpEngine(engine)) {
                        if (SaveSyncRuntime.isGameRunning(app, target)) throw SaveSyncException(SaveSyncError.GAME_RUNNING)
                        val dossierId = move.from.removePrefix(DOSSIER_KEY_PREFIX)
                        val held = vault.saves(dossierId).filter { it.engine == move.engine }
                        val saved = held.firstOrNull { DossierSaveVault.holdsFiles(it.data) }
                            ?: held.firstOrNull()
                        if (saved != null) {
                            val sourceDir = saved.data.takeIf { DossierSaveVault.holdsFiles(it) } ?: saved.slot
                            if (manager.mkxpAttachSaves(target, sourceDir)) {
                                SavePathSafety.deleteTreeNoFollow(saved.slot)
                                forgetInterop(move.to)
                            }
                        }
                    } else if (vault.restore(move.from.removePrefix(DOSSIER_KEY_PREFIX), move.engine, directory)) {
                        forgetInterop(move.to)
                    }
                }
            }
        }
    }

    /** 引擎没有应用保管的存档时返回 null，这一步无事可做；外部存储暂时不可用则抛出，留待重试。 */
    private fun managedDirectory(game: ScanGame): File? = directory(game) ?: run {
        if (GameSaveManager.keepsSavesInExternalFiles(game.engine) && app.getExternalFilesDir(null) == null) throw IOException("External app storage is unavailable")
        null
    }

    /** 存档整体换过之后，互通清单不再描述当前目录；清掉它，下次按首次同步处理。 */
    private fun forgetInterop(uri: String) {
        RpgSaveSyncState.forContext(app).clear(uri)
        RpgSavePendingStore.remove(app, uri)
    }

    private fun game(uri: String, engine: EngineType) =
        ScanGame(title = "", uri = uri, engine = engine, launchTarget = "")
}

/** 存档目录按游戏 URI 区分，不可能与其他条目共用，不必逐个解析。 */
private val URI_KEYED_ENGINES = setOf(EngineType.KIRIKIRI, EngineType.CMVS)

internal fun isMkxpEngine(engine: EngineType): Boolean =
    engine == EngineType.MKXP_Z || engine == EngineType.RPGMAKER

/** 独立存档仍在原位置的离线档案；重扫离库的游戏不搬存档。 */
internal fun detachedClaimants(dossiers: List<GameDossierEntity>): List<ScanGame> =
    dossiers.mapNotNull { row -> row.reattachUri?.takeIf { row.boundUri == null }?.let { row.toModel(uri = it) } }

internal fun sharesSaveDirectory(
    directory: File,
    claimants: List<ScanGame>,
    ownUris: Set<String>,
    directoryOf: (ScanGame) -> File?,
): Boolean = claimants.any {
    it.uri !in ownUris && it.engine !in URI_KEYED_ENGINES && directoryOf(it) == directory
}

/** 逐步执行档案的数据搬动，每完成一步就更新日志，失败的步骤留待下次启动重试。 */
internal class DossierTransfers(context: Context) {
    private val app = context.applicationContext
    private val saves = DossierSaves(app)

    /** 返回 true 表示全部完成。同一项数据前一步失败时，后续步骤不再执行，避免越过尚未腾空的目标。 */
    suspend fun run(dossierId: String): Boolean {
        val dao = GameLibraryDatabase.get(app).gameDossierDao()
        var remaining = DossierMove.decode(dao.find(dossierId)?.pendingMoves)
        val blocked = HashSet<DossierStore>()
        while (true) {
            val move = remaining.firstOrNull { it.store !in blocked } ?: break
            try {
                execute(move)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppDiagnostics.record(AppDiagnosticOperation.GAME_LIBRARY, "DOSSIER_MOVE_${move.store}", error = failure)
                Log.w(TAG, "Dossier transfer failed: ${move.store}", failure)
                blocked += move.store
                continue
            }
            remaining = complete(dossierId, move)
        }
        return remaining.isEmpty()
    }

    /** 执行期间重扫可能追加新步骤，所以在写事务里重读日志，只划掉完成的这一步。返回最新的剩余步骤。 */
    private suspend fun complete(dossierId: String, move: DossierMove): List<DossierMove> =
        GameLibraryRepository.writeAwaited(app) { context, control ->
            control.beginCommit()
            val database = GameLibraryDatabase.get(context)
            database.withTransaction {
                val rows = database.gameDossierDao()
                val journal = DossierMove.complete(rows.find(dossierId)?.pendingMoves, move)
                rows.setPending(dossierId, journal, System.currentTimeMillis())
                DossierMove.decode(journal)
            }
        }

    private suspend fun execute(move: DossierMove) {
        if (move.from == move.to) return
        when (move.store) {
            DossierStore.PLAYTIME -> GamePlaytimeRepository.transfer(app, move.from, move.to, move.runtimePackage)
            DossierStore.SAVES -> saves.move(move)
            // 历史版本只进档案、不放回：云同步的状态按路径记录，混入另一路径的版本会影响新旧判断。
            DossierStore.SAVE_VERSIONS -> if (move.to.startsWith(DOSSIER_KEY_PREFIX)) {
                SaveSyncLocks.versions(move.from, SAVE_LOCK_WAIT_MS) {
                    saves.vault.parkVersions(
                        move.to.removePrefix(DOSSIER_KEY_PREFIX), saves.versionsDirectory(move.from),
                    )
                }
            }
        }
    }

    private companion object {
        const val TAG = "GameDossiers"
    }
}

/** 应用保管的封面文件（自定义封面、在线封面）；游戏目录里的图片会随游戏移动，返回 null。 */
internal fun managedCoverFile(context: Context, coverUri: String?): File? {
    if (coverUri == null || !coverUri.startsWith("file:")) return null
    val path = try {
        URI(coverUri).path
    } catch (_: URISyntaxException) {
        null
    } ?: return null
    val file = File(path).canonicalFile
    return file.takeIf { it.parentFile == persistentCoverDir(context).canonicalFile && it.isFile }
}
