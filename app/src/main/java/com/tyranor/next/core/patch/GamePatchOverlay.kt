package com.tyranor.next.core.patch

import com.tyranor.next.core.patch.GamePatchErrorCode.AMBIGUOUS_TARGET
import com.tyranor.next.core.patch.GamePatchErrorCode.ARCHIVE_INVALID
import com.tyranor.next.core.patch.GamePatchErrorCode.BACKUP_EXISTS
import com.tyranor.next.core.patch.GamePatchErrorCode.BACKUP_MISSING
import com.tyranor.next.core.patch.GamePatchErrorCode.GAME_DIR_UNAVAILABLE
import com.tyranor.next.core.patch.GamePatchErrorCode.IO
import com.tyranor.next.core.patch.GamePatchErrorCode.NOT_ENOUGH_SPACE
import com.tyranor.next.core.patch.GamePatchErrorCode.PATCH_CONFLICT
import com.tyranor.next.core.patch.GamePatchErrorCode.PATCH_NOT_FOUND
import com.tyranor.next.core.patch.GamePatchErrorCode.PATH_BLOCKED
import com.tyranor.next.core.patch.GamePatchErrorCode.RECOVERY_FAILED
import com.tyranor.next.core.patch.GamePatchErrorCode.TARGET_IS_DIRECTORY
import com.tyranor.next.core.patch.GamePatchErrorCode.UNSAFE_PATH
import com.tyranor.next.core.patch.GamePatchPaths.BACKUP_SUFFIX
import com.tyranor.next.core.patch.GamePatchPaths.JOURNAL_FILE
import com.tyranor.next.core.patch.GamePatchPaths.LEDGER_FILE
import com.tyranor.next.core.patch.GamePatchPaths.TEMP_PREFIX
import com.tyranor.next.core.patch.GamePatchPaths.TEMP_SUFFIX
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

/**
 * 游戏目录的文件覆盖层：把补丁包里的文件写进游戏目录，被覆盖的原文件就地改名备份并写入安装记录；
 * 卸载按安装记录还原到逐字节一致。落盘协议与 AliceHub 相同（见 [GamePatchLedgerCodec]），
 * 一个游戏同一时刻只有一份覆盖。只做文件操作、不依赖 Android，全流程可在 JVM 单测里用临时目录验证。
 *
 * 中断恢复：安装先把完整文件清单写进安装记录并标记 [GamePatchState.INSTALLING]，中途断开则整体回滚；
 * 卸载标记 [GamePatchState.REMOVING]，并把已处理的文件逐条记入进度日志，恢复时从日志续做。
 */
internal class GamePatchOverlay(gameRoot: File) {
    private val root: File
    private val ledgerFile: File
    private val journalFile: File

    init {
        root = try {
            gameRoot.canonicalFile
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            throw GamePatchException(GAME_DIR_UNAVAILABLE, cause = failure)
        }
        if (!root.isDirectory) throw GamePatchException(GAME_DIR_UNAVAILABLE)
        ledgerFile = File(root, LEDGER_FILE)
        journalFile = File(root, JOURNAL_FILE)
    }

    /**
     * 进入管理页时的状态。[recovered] 为 true 表示这次收尾了上次中断的安装或卸载；
     * [recoveryError] 非空表示收不了尾，收尾失败不影响查看，但之后的安装 / 卸载会被拒绝。
     */
    class Overview(val record: GamePatchRecord?, val recovered: Boolean, val recoveryError: GamePatchException?)

    /** 预演里的一项：将写入的文件及其在补丁包里的来源。 */
    class PlannedFile(val file: GamePatchFile, internal val entry: GamePatchFileEntry)

    /** 安装前的预演结果：只读不写，供确认界面展示并交给 [install]。 */
    class Plan(
        val name: String,
        val files: List<PlannedFile>,
        val skipped: Int,
        val totalBytes: Long,
        internal val createdDirs: List<String>,
    ) {
        val replacedCount: Int get() = files.count { it.file.original }
        val addedCount: Int get() = files.size - replacedCount
    }

    fun open(): Overview {
        val record = read()
        if (record == null || record.state == GamePatchState.INSTALLED) {
            return Overview(record, recovered = false, recoveryError = null)
        }
        return try {
            if (record.state == GamePatchState.INSTALLING) {
                rollbackInstall(record)
            } else {
                removeFiles(record, readJournal(), { false }, { _, _ -> })
            }
            Overview(read(), recovered = true, recoveryError = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: GamePatchException) {
            Overview(record, recovered = false, recoveryError = failure)
        } catch (failure: Exception) {
            Overview(record, recovered = false, recoveryError = GamePatchException(IO, cause = failure))
        }
    }

    /**
     * 安装前的预演：不改游戏目录，只算出每个文件是「覆盖」还是「新增」及落点。
     * 已有补丁、路径不安全、落点歧义、残留备份等情况在这里以类型化异常报出，不会写进任何文件。
     */
    fun plan(source: GamePatchSource): Plan {
        requireSettled()
        read()?.let { current -> throw GamePatchException(PATCH_CONFLICT, current.name) }
        val resolver = Resolver()
        val planned = ArrayList<PlannedFile>()
        val seen = HashSet<String>()
        val createdDirs = LinkedHashMap<String, Unit>()
        var totalBytes = 0L
        for (entry in source.entries) {
            val parts = GamePatchPaths.segments(entry.path) ?: throw GamePatchException(UNSAFE_PATH, entry.path)
            val path = resolver.resolve(parts)
            if (!seen.add(path.lowercase(Locale.ROOT))) throw GamePatchException(ARCHIVE_INVALID, path)
            val original = inspect(path)
            if (original) {
                if (backupOf(fileAt(path)).exists()) throw GamePatchException(BACKUP_EXISTS, path)
            } else {
                resolver.collectMissingDirs(path, createdDirs)
            }
            planned += PlannedFile(GamePatchFile(path, original, entry.size), entry)
            totalBytes += entry.size.coerceAtLeast(0L)
        }
        // 预演时用 usableSpace 粗判一次：它可能不计可回收空间而偏保守，这里宁可提前拒绝也不写满存储。
        // 真正的空间不足仍在写入时由 IOException 报出，不会写坏已有的游戏文件。
        // 同一个包里出现「A」与「A/x.ald」这类文件/目录同名，写到一半才会失败；预演阶段就报出来
        val directories = HashSet<String>()
        for (planned in planned) {
            val parts = planned.file.path.split('/')
            for (count in 1 until parts.size) directories += parts.subList(0, count).joinToString("/").lowercase(Locale.ROOT)
        }
        planned.firstOrNull { it.file.path.lowercase(Locale.ROOT) in directories }?.let {
            throw GamePatchException(TARGET_IS_DIRECTORY, it.file.path)
        }
        val usable = root.usableSpace
        if (usable > 0 && usable < totalBytes + FREE_SPACE_HEADROOM) {
            throw GamePatchException(NOT_ENOUGH_SPACE, totalBytes.toString())
        }
        // 深的在前：回滚与卸载时先删子目录再删父目录
        val dirs = createdDirs.keys.sortedByDescending { it.count { ch -> ch == '/' } }
        return Plan(source.name, planned, source.skipped, totalBytes, dirs)
    }

    fun install(
        plan: Plan,
        isCancelled: () -> Boolean = { false },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): GamePatchRecord {
        requireSettled()
        read()?.let { current -> throw GamePatchException(PATCH_CONFLICT, current.name) }
        // 预演与安装之间隔着确认弹窗，期间可能有别的程序写进游戏目录。落点现状一旦与预演不一致，
        // 「新增」的文件会被无备份地覆盖掉，所以这里逐项复核，任何一项不符都要求重新预演
        plan.files.forEach { planned ->
            val original = inspect(planned.file.path)
            if (original != planned.file.original) throw GamePatchException(PATCH_CONFLICT, planned.file.path)
            if (original && backupOf(fileAt(planned.file.path)).exists()) {
                throw GamePatchException(BACKUP_EXISTS, planned.file.path)
            }
        }
        val record = GamePatchRecord(
            name = plan.name,
            version = plan.name,
            id = 0,
            base = 0,
            installedAt = System.currentTimeMillis(),
            state = GamePatchState.INSTALLING,
            files = plan.files.map { it.file },
            createdDirs = plan.createdDirs,
            totalBytes = plan.totalBytes,
        )
        // 清单先落盘再动文件：此后任何时刻中断，恢复流程都知道该回滚哪些文件
        write(record)
        val installed = record.copy(state = GamePatchState.INSTALLED)
        try {
            plan.files.forEachIndexed { index, planned ->
                if (isCancelled()) throw CancellationException("Game patch install cancelled")
                apply(planned)
                onProgress(index + 1, plan.files.size)
            }
            // 收尾的记录写不进去同样回滚：记不下来的补丁等于没装
            write(installed)
        } catch (failure: Throwable) {
            // 回滚自身失败时记录仍留在 INSTALLING，下次进入管理页会继续收尾
            runCatching { rollbackInstall(record) }
            throw failure.asPatchFailure()
        }
        return installed
    }

    /**
     * 卸载当前补丁并还原，返回被卸载的记录。游戏文件只在预检通过后才开始变动；
     * 中途失败时记录留在 [GamePatchState.REMOVING]，下次进入管理页按进度日志续做。
     */
    fun uninstall(
        isCancelled: () -> Boolean = { false },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): GamePatchRecord {
        requireSettled()
        val record = read() ?: throw GamePatchException(PATCH_NOT_FOUND)
        // 预检：任何一个原文件的备份缺失、或落点被同名目录占住，都不动游戏目录，补丁保持原样可继续使用
        record.files.firstOrNull { it.original && !backupOf(fileAt(it.path)).isFile }?.let {
            throw GamePatchException(BACKUP_MISSING, it.path)
        }
        record.files.map { fileAt(it.path) }.firstOrNull { it.isDirectory }?.let {
            throw GamePatchException(TARGET_IS_DIRECTORY, relative(it))
        }
        // 状态先落盘再动文件：此后任何时刻中断，恢复流程都知道该续做卸载
        val removing = record.copy(state = GamePatchState.REMOVING)
        write(removing)
        return try {
            removeFiles(removing, emptySet(), isCancelled, onProgress)
            record
        } catch (failure: Throwable) {
            throw failure.asPatchFailure()
        }
    }

    /** 移除安装记录但不碰游戏文件：原文件的备份已丢失、无法还原时的最后出路。 */
    fun forget() {
        write(null)
        runCatching { journalFile.delete() }
    }

    /** 续做中断的操作；返回无法收尾的原因，null 表示已收尾。调用前确认记录处于中途状态。 */
    private fun settle(): GamePatchException? {
        val record = read() ?: return null
        return try {
            if (record.state == GamePatchState.INSTALLING) {
                rollbackInstall(record)
            } else {
                removeFiles(record, readJournal(), { false }, { _, _ -> })
            }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: GamePatchException) {
            failure
        } catch (failure: Exception) {
            GamePatchException(IO, cause = failure)
        }
    }

    private fun requireSettled() {
        val record = read() ?: return
        if (record.state == GamePatchState.INSTALLED) return
        settle()?.let { failure ->
            throw GamePatchException(RECOVERY_FAILED, related = failure.code.name, cause = failure)
        }
    }

    private fun apply(planned: PlannedFile) {
        val file = planned.file
        val target = fileAt(file.path)
        val parent = target.parentFile ?: throw GamePatchException(UNSAFE_PATH, file.path)
        Files.createDirectories(parent.toPath())
        if (file.original) move(target, backupOf(target))
        val staged = Files.createTempFile(parent.toPath(), TEMP_PREFIX, TEMP_SUFFIX)
        try {
            var written = 0L
            planned.entry.open().use { input ->
                Files.newOutputStream(staged).use { output ->
                    val buffer = ByteArray(IO_BUFFER_SIZE)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        written += count
                        // 条目声明的长度是上限：压缩包可以谎报一个小体积再解出天文数字，写到一半就停
                        if (file.size >= 0 && written > file.size) throw GamePatchException(ARCHIVE_INVALID, file.path)
                    }
                }
            }
            if (file.size >= 0 && written != file.size) throw GamePatchException(ARCHIVE_INVALID, file.path)
            move(staged.toFile(), target)
        } finally {
            runCatching { Files.deleteIfExists(staged) }
        }
    }

    /** 撤销一次未完成的安装：从后往前还原，清掉临时文件与新建的空目录，最后删掉记录。 */
    private fun rollbackInstall(record: GamePatchRecord) {
        record.files.reversed().forEach(::undoInstall)
        record.files.map { it.path.substringBeforeLast('/', "") }.distinct().forEach {
            cleanTempLeftovers(if (it.isEmpty()) root else fileAt(it))
        }
        removeCreatedDirs(record.createdDirs)
        write(null)
    }

    /** 原文件已改名备份的，删掉新文件并把备份改回去；新增的文件删掉；还没动过的保持原样。 */
    private fun undoInstall(file: GamePatchFile) {
        val target = fileAt(file.path)
        if (!file.original) {
            deleteFile(target)
            return
        }
        val backup = backupOf(target)
        if (backup.exists()) {
            deleteFile(target)
            move(backup, target)
        }
    }

    /**
     * 按记录删除补丁文件。[started] 是上次已记入进度日志的文件，从中断处续做时传入。
     * 全部完成后删掉进度日志与安装记录。
     */
    private fun removeFiles(
        record: GamePatchRecord,
        started: Set<String>,
        isCancelled: () -> Boolean,
        onProgress: (done: Int, total: Int) -> Unit,
    ) {
        // 进度日志先于任何文件操作建好。续做时不能清空：已记下的路径一旦丢掉，
        // 下次中断后这些文件会被重新当成「待还原」，而它们的备份早已改回原名 → BACKUP_MISSING 永久卡死
        if (started.isEmpty()) journalFile.writeText("")
        val total = record.files.size
        record.files.forEachIndexed { index, file ->
            if (isCancelled()) throw CancellationException("Game patch removal cancelled")
            // 只对「覆盖了原文件」的路径走续做：日志是上一轮留下的，路径可能在当前记录里是新增文件，
            // 那种情况必须照常删除，否则会漏删
            if (file.original && file.path in started) finishStarted(file) else restore(file)
            onProgress(index + 1, total)
        }
        if (record.createdDirs == null) {
            // AliceHub 写的记录不知道哪些目录是补丁新建的：按它的做法清掉新增文件留下的空父目录
            record.files.filter { !it.original }.forEach { pruneEmptyParents(fileAt(it.path)) }
        } else {
            removeCreatedDirs(record.createdDirs)
        }
        // 先删记录再删日志：顺序反了会留下「记录还在、日志已丢」的状态，恢复时无从续做。
        // 日志是最后一步的残留物，删不掉也只是一份没有记录作依据的无害文件
        write(null)
        runCatching { journalFile.delete() }
    }

    private fun restore(file: GamePatchFile) {
        val target = fileAt(file.path)
        if (!file.original) {
            deleteFile(target)
            return
        }
        val backup = backupOf(target)
        if (!backup.isFile) throw GamePatchException(BACKUP_MISSING, file.path)
        // 先记日志再改名：此后「日志里有、备份已不在」就说明这个文件已经还原
        journalFile.appendText(file.path + "\n")
        deleteFile(target)
        move(backup, target)
    }

    /** 上次记入日志后中断的原文件：备份还在就补上最后的改名，备份已不在就是已经还原。 */
    private fun finishStarted(file: GamePatchFile) {
        val target = fileAt(file.path)
        val backup = backupOf(target)
        if (backup.exists()) {
            deleteFile(target)
            move(backup, target)
        }
    }

    private fun deleteFile(file: File) {
        val attributes = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return
        }
        if (attributes.isDirectory) throw GamePatchException(TARGET_IS_DIRECTORY, relative(file))
        Files.deleteIfExists(file.toPath())
    }

    /** 落点必须仍在游戏根内、不是符号链接，上级不能被同名文件占住；返回「已有原文件」。 */
    private fun inspect(path: String): Boolean {
        val parts = path.split('/')
        var directory = root
        for (index in 0 until parts.size - 1) {
            directory = File(directory, parts[index])
            if (directory.exists() && !directory.isDirectory) throw GamePatchException(PATH_BLOCKED, path)
        }
        val target = fileAt(path)
        val canonical = try {
            target.canonicalFile
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            throw GamePatchException(UNSAFE_PATH, path, cause = failure)
        }
        // 符号链接把落点带出游戏根时，规范化后的路径就不再以游戏根开头
        if (!withinRoot(canonical)) throw GamePatchException(UNSAFE_PATH, path)
        val attributes = try {
            Files.readAttributes(target.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return false
        } catch (failure: IOException) {
            throw GamePatchException(IO, cause = failure)
        }
        if (attributes.isSymbolicLink) throw GamePatchException(UNSAFE_PATH, path)
        if (!attributes.isRegularFile) throw GamePatchException(TARGET_IS_DIRECTORY, path)
        return true
    }

    private fun cleanTempLeftovers(dir: File) {
        val names = dir.list() ?: return
        names.filter { it.startsWith(TEMP_PREFIX) && it.endsWith(TEMP_SUFFIX) }
            .forEach { File(dir, it).delete() }
    }

    /** 删除补丁新建的目录；非空（用户后来放了文件）则保留。 */
    private fun removeCreatedDirs(dirs: List<String>?) {
        dirs?.forEach { fileAt(it).delete() }
    }

    private fun pruneEmptyParents(file: File) {
        var directory = file.parentFile ?: return
        while (directory != root && withinRoot(directory) && directory.list()?.isEmpty() == true) {
            val parent = directory.parentFile ?: return
            directory.delete()
            directory = parent
        }
    }

    private fun read(): GamePatchRecord? = GamePatchLedgerCodec.read(ledgerFile)

    private fun write(record: GamePatchRecord?) = GamePatchLedgerCodec.write(ledgerFile, record)

    private fun readJournal(): Set<String> =
        if (journalFile.isFile) journalFile.readLines().filter { it.isNotEmpty() }.toHashSet() else emptySet()

    private fun fileAt(path: String) = File(root, path)

    private fun backupOf(target: File) = File(target.path + BACKUP_SUFFIX)

    private fun withinRoot(file: File): Boolean =
        file.path == root.path || file.path.startsWith(root.path + File.separator)

    private fun relative(file: File): String =
        if (withinRoot(file)) file.path.removePrefix(root.path).removePrefix(File.separator) else file.path

    private fun move(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), REPLACE_EXISTING)
        }
    }

    private fun Throwable.asPatchFailure(): Throwable = when (this) {
        is CancellationException, is GamePatchException -> this
        else -> GamePatchException(IO, cause = this)
    }

    /** 逐段按大小写不敏感对齐磁盘上的真实名字，走到不存在的目录后余下各段原样保留。 */
    private inner class Resolver {
        private val listings = HashMap<String, List<String>?>()

        fun resolve(parts: List<String>): String {
            val resolved = ArrayList<String>(parts.size)
            var directory = root
            for ((index, part) in parts.withIndex()) {
                when (val match = GamePatchPaths.matchExisting(list(directory), part)) {
                    is GamePatchPaths.Existing.Found -> {
                        resolved += match.name
                        if (index < parts.lastIndex) directory = File(directory, match.name)
                    }
                    GamePatchPaths.Existing.Missing -> {
                        resolved += part
                        resolved.addAll(parts.subList(index + 1, parts.size))
                        return resolved.joinToString("/")
                    }
                    GamePatchPaths.Existing.Ambiguous ->
                        throw GamePatchException(AMBIGUOUS_TARGET, parts.joinToString("/"))
                }
            }
            return resolved.joinToString("/")
        }

        /** 记下 [path] 里尚不存在的目录（相对路径），安装后写进记录，卸载后为空则删除。 */
        fun collectMissingDirs(path: String, into: MutableMap<String, Unit>) {
            val parts = path.split('/')
            var directory = root
            for (index in 0 until parts.size - 1) {
                directory = File(directory, parts[index])
                if (!directory.exists()) into[parts.subList(0, index + 1).joinToString("/")] = Unit
            }
        }

        private fun list(directory: File): List<String>? =
            listings.getOrPut(directory.path) { directory.list()?.toList() }
    }

    private companion object {
        const val IO_BUFFER_SIZE = 256 * 1024

        /** 写入过程中保留的空闲空间水位，避免把游戏所在存储写满。 */
        const val FREE_SPACE_HEADROOM = 256L * 1024 * 1024
    }
}
