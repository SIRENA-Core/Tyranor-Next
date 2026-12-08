package com.tyranor.next.core.patch

import java.io.IOException

/**
 * 游戏目录补丁错误码：核心层只抛 [GamePatchException]，UI 层按 [GamePatchErrorCode] 映射本地化文案。
 * [GamePatchException.detail] / [GamePatchException.related] 只携带需要拼入文案的参数
 * （相对路径、已安装的补丁名等），不含任何文案本身。
 */
enum class GamePatchErrorCode {
    GAME_DIR_UNAVAILABLE,
    UNSUPPORTED_ENGINE,
    GAME_RUNNING,
    OPERATION_BUSY,
    PATCH_CONFLICT,
    /** 预演之后落点被别的程序改过：不是「已装补丁」，而是这次预演过期了，需要重新选包。 */
    TARGET_CHANGED,
    PATCH_NOT_FOUND,
    UNSAFE_PATH,
    AMBIGUOUS_TARGET,
    PATH_BLOCKED,
    TARGET_IS_DIRECTORY,
    BACKUP_EXISTS,
    ARCHIVE_INVALID,
    PATCH_IS_GAME_DIR,
    ARCHIVE_NAME_ENCODING,
    ARCHIVE_EMPTY,
    LEDGER_CORRUPT,
    PATCH_TOO_MANY_FILES,
    RECOVERY_FAILED,
    BACKUP_MISSING,
    NOT_ENOUGH_SPACE,
    IO,
}

class GamePatchException(
    val code: GamePatchErrorCode,
    val detail: String? = null,
    val related: String? = null,
    cause: Throwable? = null,
) : IOException(code.name, cause)
