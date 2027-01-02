package com.tyranor.next.core.game.dossier

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.tyranor.next.core.game.guide.LocalGuideStore
import com.tyranor.next.core.game.model.GamePathUtils
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.scan.isLegacyPc
import com.tyranor.next.core.game.notes.GameNotes
import com.tyranor.next.core.game.notes.GameNotesStore
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.GameOverridesRepository
import com.tyranor.next.core.settings.PerGameSettingsStore
import java.io.File
import org.json.JSONObject

/** 按数据键读取一份档案的应用管理数据，供对比、详情与导出共用。只读，不修改任何数据。 */
internal class DossierData(context: Context) {
    private val app = context.applicationContext
    val saves = DossierSaves(app)

    private data class LaunchSettings(val overrides: JSONObject, val launchFile: String?)

    /** 单游戏覆盖；只剩内部迁移标记时视为没有设置。 */
    fun settings(key: String): JSONObject? =
        GameOverridesRepository.effectiveSettings(PerGameSettingsStore.loadByKey(app, key))

    suspend fun notes(key: String): GameNotes? = GameNotesStore.current(app, key).takeIf { !it.isEmpty() }

    /** 应用保管的存档，按来源目录分组：档案保管处的各份，以及仍在原位置的一份。 */
    fun saveFiles(row: GameDossierEntity): List<Pair<File, List<File>>> {
        val inPlaceGame = row.savesUri?.let { row.toModel(uri = it) }
        val inPlace = inPlaceGame?.let { saves.directory(it) }
        val inPlaceFiles = when {
            inPlaceGame == null || inPlace == null -> emptyList()
            isMkxpEngine(inPlaceGame.engine) -> saves.currentSaveFiles(inPlaceGame)
            else -> DossierSaveVault.files(inPlace)
        }
        val held = saves.vault.saves(row.dossierId).map { it.slot to DossierSaveVault.files(it.slot) }
            .filter { it.second.isNotEmpty() }
        val current = if (inPlace != null && inPlaceFiles.isNotEmpty()) listOf(inPlace to inPlaceFiles) else emptyList()
        return held + current
    }

    fun versionFiles(row: GameDossierEntity): List<File> {
        val local = row.savesUri?.let(saves::versionsDirectory)
            ?.listFiles { file -> file.isFile && file.extension == "zip" }.orEmpty()
        return (saves.vault.versions(row.dossierId) + local).distinctBy(File::getName)
    }

    class Comparison(
        val presence: Map<DossierField, DossierPresence>,
        val savesHeld: Boolean,
        /** 新旧文件夹同名，独立存档本来就是同一个目录，不需要搬动。 */
        val sameSaveDirectory: Boolean,
    )

    /** 逐项对比档案 [dossier] 与库条目 [game] 的现有数据；[current] 是该条目自己的档案。 */
    suspend fun compare(dossier: GameDossierEntity, current: GameDossierEntity, game: ScanGame): Comparison {
        val directory = saves.directory(game)
        val inPlace = dossier.savesUri?.let { saves.directory(dossier.toModel(uri = it)) }
        val engineMatches = dossier.engine == game.engine.name
        // 引擎相同时只看能放回的那种存档；引擎不同时任何一份都要提示用户仍留在档案里。
        val inPlaceGame = rowGameForInPlace(dossier, game)
        val inPlaceFiles = when {
            inPlace == null || inPlace == directory -> emptyList()
            inPlaceGame != null && isMkxpEngine(inPlaceGame.engine) -> saves.currentSaveFiles(inPlaceGame)
            else -> DossierSaveVault.files(inPlace)
        }
        val held = saves.vault.saves(dossier.dossierId).any { !engineMatches || it.engine == dossier.engine } ||
            inPlaceFiles.isNotEmpty()
        // 目录里没有存档时，离线档案没有可被影响的数据，不妨碍恢复。
        val occupied = directory != null && saves.hasSaves(game)
        val shared = directory != null &&
            saves.sharedWithOthers(directory, saves.claimants(includeDetached = occupied), setOfNotNull(game.uri, dossier.savesUri))
        val savesHeld = held && (!engineMatches || directory == null || shared)
        val presence = mapOf(
            DossierField.PROFILE to compareProfiles(dossier.toModel(), game, ::isManagedCover, ::dossierFolderName),
            DossierField.SETTINGS to compareDossierData(
                launchSettings(dossier.settingsKey, dossier.launchFile), launchSettings(current.settingsKey, game.launchFile),
            ) { saved, live ->
                saved.launchFile.orEmpty() == live.launchFile.orEmpty() &&
                    GameOverridesRepository.sameContent(saved.overrides, live.overrides)
            },
            DossierField.NOTES to compareDossierData(notes(dossier.notesKey), notes(current.notesKey)) { saved, live -> saved == live },
            DossierField.GUIDE to compareDossierData(
                LocalGuideStore.current(app, dossier.guideKey), LocalGuideStore.current(app, current.guideKey),
            ) { saved, live -> saved.fileName == live.fileName && saved.importedAt == live.importedAt && saved.page == live.page },
            DossierField.SAVES to when {
                !held || savesHeld -> DossierPresence.NEITHER
                directory != null && occupied -> DossierPresence.CONFLICT
                else -> DossierPresence.DOSSIER_ONLY
            },
        )
        return Comparison(presence, savesHeld, sameSaveDirectory = inPlace != null && inPlace == directory)
    }

    private fun rowGameForInPlace(dossier: GameDossierEntity, game: ScanGame): ScanGame? =
        dossier.savesUri?.let { uri ->
            if (uri == game.uri) game else dossier.toModel(uri = uri)
        }

    private fun launchSettings(key: String, launchFile: String?): LaunchSettings? {
        val overrides = settings(key)
        if (overrides == null && launchFile.isNullOrBlank()) return null
        return LaunchSettings(overrides ?: JSONObject(), launchFile)
    }

    fun isManagedCover(coverUri: String): Boolean = managedCoverFile(app, coverUri) != null

    /** 游戏目录是否已经不在。安卓应用和旧手动 PC 条目沿用原有保留规则。 */
    fun isPathMissing(game: ScanGame): Boolean {
        if (game.engine.isManual || game.isLegacyPc) return false
        return try {
            val path = GamePathUtils.resolveLocalPath(app, game.uri)
            if (path != null && File(path).exists()) return false
            val uri = Uri.parse(game.uri)
            if (uri.scheme != "content") return true
            // 没有所有文件访问权限时真实路径读不到，再问一次文档提供方。部分条目是单个文件而不是目录。
            val document = if (DocumentsContract.isTreeUri(uri)) DocumentFile.fromTreeUri(app, uri)
            else DocumentFile.fromSingleUri(app, uri)
            document?.exists() != true
        } catch (_: IllegalArgumentException) {
            true
        } catch (_: SecurityException) {
            true
        }
    }
}

/** 路径最后一段，作为历史档案的名称和同名线索。 */
internal fun dossierFolderName(uri: String): String {
    val path = GamePathUtils.safUriToPath(uri)
        ?: Uri.parse(uri).let { it.lastPathSegment ?: it.schemeSpecificPart }
    return path.orEmpty().trimEnd('/').substringAfterLast('/').substringAfterLast(':')
}
