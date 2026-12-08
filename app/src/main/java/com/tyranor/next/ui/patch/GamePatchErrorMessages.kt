package com.tyranor.next.ui.patch

import android.content.Context
import com.tyranor.next.R
import com.tyranor.next.core.i18n.AppLocaleController
import com.tyranor.next.core.patch.GamePatchErrorCode
import com.tyranor.next.core.patch.GamePatchException
import com.tyranor.next.ui.common.ByteFormats

/**
 * 游戏目录补丁操作异常 → 用户文案映射：core 只抛 [GamePatchException] 类型，
 * 本地化文案统一在 UI 层按 [GamePatchErrorCode] 组装。
 */
internal fun GamePatchException.toGamePatchMessage(context: Context): String {
    val localized = AppLocaleController.wrap(context)
    val path = detail.orEmpty()
    return when (code) {
        GamePatchErrorCode.GAME_DIR_UNAVAILABLE ->
            localized.getString(R.string.game_dir_patch_error_dir_unavailable)
        GamePatchErrorCode.UNSUPPORTED_ENGINE ->
            localized.getString(R.string.game_dir_patch_error_unsupported)
        GamePatchErrorCode.GAME_RUNNING ->
            localized.getString(R.string.game_dir_patch_game_running)
        GamePatchErrorCode.OPERATION_BUSY ->
            localized.getString(R.string.game_dir_patch_error_busy)
        GamePatchErrorCode.PATCH_CONFLICT ->
            localized.getString(R.string.game_dir_patch_error_conflict, path)
        GamePatchErrorCode.TARGET_CHANGED ->
            localized.getString(R.string.game_dir_patch_error_target_changed, path)
        GamePatchErrorCode.PATCH_NOT_FOUND ->
            localized.getString(R.string.game_dir_patch_error_not_found)
        GamePatchErrorCode.UNSAFE_PATH ->
            localized.getString(R.string.game_dir_patch_error_unsafe_path, path)
        GamePatchErrorCode.AMBIGUOUS_TARGET ->
            localized.getString(R.string.game_dir_patch_error_ambiguous, path)
        GamePatchErrorCode.PATH_BLOCKED ->
            localized.getString(R.string.game_dir_patch_error_path_blocked, path)
        GamePatchErrorCode.TARGET_IS_DIRECTORY ->
            localized.getString(R.string.game_dir_patch_error_target_is_directory, path)
        GamePatchErrorCode.BACKUP_EXISTS ->
            localized.getString(R.string.game_dir_patch_error_backup_exists, path)
        GamePatchErrorCode.ARCHIVE_INVALID ->
            localized.getString(R.string.game_dir_patch_error_archive_invalid)
        GamePatchErrorCode.PATCH_IS_GAME_DIR ->
            localized.getString(R.string.game_dir_patch_error_is_game_dir)
        GamePatchErrorCode.ARCHIVE_NAME_ENCODING ->
            localized.getString(R.string.game_dir_patch_error_name_encoding)
        GamePatchErrorCode.ARCHIVE_EMPTY ->
            localized.getString(R.string.game_dir_patch_error_archive_empty)
        GamePatchErrorCode.LEDGER_CORRUPT ->
            localized.getString(R.string.game_dir_patch_error_ledger_corrupt)
        GamePatchErrorCode.PATCH_TOO_MANY_FILES ->
            localized.getString(R.string.game_dir_patch_error_too_many_files, path)
        // 收不了尾的原因才是用户要看的那一条
        GamePatchErrorCode.RECOVERY_FAILED ->
            localized.getString(
                R.string.game_dir_patch_error_recovery_failed,
                (cause as? GamePatchException)?.toGamePatchMessage(context)
                    ?: localized.getString(R.string.game_dir_patch_error_generic),
            )
        GamePatchErrorCode.BACKUP_MISSING ->
            localized.getString(R.string.game_dir_patch_error_backup_missing, path)
        GamePatchErrorCode.NOT_ENOUGH_SPACE ->
            localized.getString(R.string.game_dir_patch_error_no_space, ByteFormats.formatBinarySize(path.toLongOrNull() ?: 0L))
        GamePatchErrorCode.IO ->
            localized.getString(R.string.game_dir_patch_error_io)
    }
}

/** 补丁已经没法按安装记录还原（备份丢了、记录坏了、落点被占）时，页面才给出「移除安装记录」的出路。 */
internal fun GamePatchException.leavesOnlyForgetting(): Boolean = when (code) {
    GamePatchErrorCode.LEDGER_CORRUPT,
    GamePatchErrorCode.RECOVERY_FAILED,
    GamePatchErrorCode.BACKUP_MISSING,
    GamePatchErrorCode.TARGET_IS_DIRECTORY,
    -> true
    else -> false
}
