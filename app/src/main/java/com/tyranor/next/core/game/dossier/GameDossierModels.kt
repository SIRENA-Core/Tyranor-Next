package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.game.guide.LocalGuide
import com.tyranor.next.core.game.guide.WorkGuide
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.notes.GameNotes
import com.tyranor.next.core.game.playtime.PlaytimeHistory

/** 「游戏档案」里的一条记录。[game] 对关联中的档案是当前库条目，对离线档案是离线时的快照。 */
data class GameDossier(
    val id: String,
    val game: ScanGame,
    val linked: Boolean,
    val createdAt: Long,
    val detachedAt: Long?,
    /** 关联其他档案时换下来的旧数据。 */
    val replaced: Boolean,
    /** 还有数据没搬完，会在下次启动时继续。 */
    val incomplete: Boolean,
    val playtimeMillis: Long,
) {
    val lastActivityAt: Long get() = maxOf(game.openTime, detachedAt ?: 0L)
}

/** 档案详情。空值表示没有这项数据。 */
data class GameDossierDetails(
    val dossier: GameDossier,
    val history: PlaytimeHistory,
    val settingCount: Int,
    val notes: GameNotes,
    val guide: LocalGuide?,
    val saveCount: Int,
    val saveBytes: Long,
    val versionCount: Int,
    val work: WorkGuide?,
)

data class GameDossierCandidate(val dossier: GameDossier, val match: DossierMatch, val pathMissing: Boolean)

enum class DossierError {
    NOT_FOUND, IN_USE, GAME_RUNNING, CHANGED, UNRESOLVED_CONFLICT, STORAGE,

    /** 上次的数据还没搬完，这份档案暂时不能操作。 */
    INCOMPLETE,

    /** 关联或解除已经生效，但还有数据没搬完；下次启动或库变化时自动继续。 */
    PARTIAL,
}

sealed interface DossierResult<out T> {
    data class Success<T>(val value: T) : DossierResult<T>
    data class Failure(val error: DossierError) : DossierResult<Nothing>
}
