package com.tyranor.next.core.patch

import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** 安装记录里的一个文件：[path] 是相对游戏根、已按磁盘真实大小写解析过的路径；[size] 为 -1 表示未知。 */
data class GamePatchFile(val path: String, val original: Boolean, val size: Long)

/** 覆盖层在安装记录中的状态；[INSTALLING] / [REMOVING] 是中途状态，进程中断后由恢复流程收尾。 */
enum class GamePatchState { INSTALLING, INSTALLED, REMOVING }

/**
 * 游戏目录上当前生效的一份补丁（与 AliceHub 相同，一个游戏同一时刻只有一份覆盖）。
 * [installedAt] 为 0、[createdDirs] 为 null 表示记录由 AliceHub 写入。
 */
data class GamePatchRecord(
    val name: String,
    /** 记录里的 version 字段：AliceHub 把它当版本串显示，这里放补丁名（超长部分截断）。 */
    val version: String,
    val id: Int,
    val base: Int,
    val installedAt: Long,
    val state: GamePatchState,
    val files: List<GamePatchFile>,
    /** 安装时新建的目录（相对路径，深的在前），卸载后为空则删除。 */
    val createdDirs: List<String>?,
    val totalBytes: Long,
) {
    val replacedCount: Int get() = files.count { it.original }
    val addedCount: Int get() = files.count { !it.original }
}

/**
 * 安装记录（账本）的读写。文件名与标准字段和 AliceHub 完全一致，两边写下的记录可以互相还原；
 * 本应用自己的运行状态放在 AliceHub 会忽略的 `tyranor` 扩展键里。
 *
 * 标准部分：`{"version": 补丁名, "id": 0, "base": 0, "files": [{"path", "original"}]}`。
 */
internal object GamePatchLedgerCodec {
    /** AliceHub 用 96 字节的缓冲保存版本串，超出部分在它那边会被截断。 */
    private const val VERSION_MAX_BYTES = 95

    /** AliceHub 的账本上限（`mods.h` 的 `MODS_MAX_MANIFEST`）：写得比它大，它就读不了这份记录。 */
    private const val MAX_LEDGER_BYTES = 1024L * 1024

    /** 没有记录返回 null；文件存在但不是合法记录抛 [GamePatchErrorCode.LEDGER_CORRUPT]。 */
    fun read(file: File): GamePatchRecord? {
        if (!file.isFile) return null
        if (file.length() > MAX_LEDGER_BYTES) throw GamePatchException(GamePatchErrorCode.LEDGER_CORRUPT)
        val text = try {
            file.readText()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            throw GamePatchException(GamePatchErrorCode.IO, cause = failure)
        }
        val root = try {
            JSONObject(text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: JSONException) {
            throw GamePatchException(GamePatchErrorCode.LEDGER_CORRUPT, cause = failure)
        }
        val filesJson = root.optJSONArray("files") ?: throw corrupt()
        val version = root.opt("version") as? String ?: throw corrupt()
        // 标准字段必须合法，否则 AliceHub 也还原不了；tyranor 键是本应用私有的，读不懂就当 AliceHub 写的记录
        val own = root.opt("tyranor") as? JSONObject
        val sizes = own?.optJSONArray("sizes")
        val files = ArrayList<GamePatchFile>(filesJson.length())
        for (index in 0 until filesJson.length()) {
            val entry = filesJson.optJSONObject(index) ?: throw corrupt()
            val path = entry.opt("path") as? String ?: throw corrupt()
            val original = entry.opt("original") as? Boolean ?: throw corrupt()
            // 反斜杠在别的工具写下时可能出现；按路径段的语义统一成正斜杠，避免在 Linux 上当成文件名里的字符
            val normalized = path.replace('\\', '/')
            if (GamePatchPaths.segments(normalized) == null) throw corrupt()
            // 旧记录（含 AliceHub 写的）没有 size，保持 -1 表示未知
            val size = sizes?.opt(index) as? Number
            files += GamePatchFile(normalized, original, size?.toLong() ?: (entry.opt("size") as? Number)?.toLong() ?: -1L)
        }
        val state = (own?.opt("state") as? String)?.let { name ->
            runCatching { GamePatchState.valueOf(name) }.getOrNull()
        } ?: GamePatchState.INSTALLED
        val createdDirs = own?.optJSONArray("createdDirs")?.let { dirs ->
            (0 until dirs.length()).map { dirs.optString(it) }.also { list ->
                // 非法目录名说明记录已损坏：静默当成「AliceHub 记录」会改用另一套清理策略，反而更危险
                if (list.any { GamePatchPaths.segments(it) == null }) throw corrupt()
            }
        }
        return GamePatchRecord(
            name = (own?.opt("name") as? String)?.takeIf { it.isNotEmpty() } ?: version,
            version = version,
            id = (root.opt("id") as? Number)?.toInt() ?: 0,
            base = (root.opt("base") as? Number)?.toInt() ?: 0,
            installedAt = (own?.opt("installedAt") as? Number)?.toLong() ?: 0L,
            state = state,
            files = files,
            createdDirs = createdDirs,
            totalBytes = (own?.opt("totalBytes") as? Number)?.toLong() ?: 0L,
        )
    }

    /** 原子写入（同目录临时文件 + 改名）；[record] 为 null 即删除记录。 */
    fun write(file: File, record: GamePatchRecord?) {
        if (record == null) {
            try {
                Files.deleteIfExists(file.toPath())
            } catch (failure: IOException) {
                throw GamePatchException(GamePatchErrorCode.IO, cause = failure)
            }
            return
        }
        // 标准部分严格保持 AliceHub 的形状：files[] 里只有 path 与 original
        val files = JSONArray()
        record.files.forEach { entry ->
            files.put(JSONObject().put("path", entry.path).put("original", entry.original))
        }
        val own = JSONObject()
            .put("name", record.name)
            .put("installedAt", record.installedAt)
            .put("state", record.state.name)
            .put("totalBytes", record.totalBytes)
        record.createdDirs?.let { dirs -> own.put("createdDirs", JSONArray(dirs)) }
        // 每个文件的大小是本应用自己的信息，放在不会影响 AliceHub 读取的扩展键里，与 files 同序
        own.put("sizes", JSONArray(record.files.map { it.size }))
        // 标准字段在前、扩展键在后：AliceHub 引擎侧有一个只认标准字段的手写解析器，先读到 files 才算数
        val json = "{\"version\":${JSONObject.quote(truncateUtf8(record.version, VERSION_MAX_BYTES))}" +
            ",\"id\":${record.id},\"base\":${record.base},\"files\":$files,\"tyranor\":$own}"
        // 超过 AliceHub 的上限就不写：装完却让它读不了记录，比提前拒绝更糟
        if (json.toString().toByteArray(Charsets.UTF_8).size > MAX_LEDGER_BYTES) {
            throw GamePatchException(GamePatchErrorCode.PATCH_TOO_MANY_FILES, record.files.size.toString())
        }
        val parent = file.absoluteFile.parentFile ?: throw GamePatchException(GamePatchErrorCode.GAME_DIR_UNAVAILABLE)
        val temp = try {
            Files.createDirectories(parent.toPath())
            Files.createTempFile(parent.toPath(), ".tyranor-ledger-", ".tmp")
        } catch (failure: IOException) {
            throw GamePatchException(GamePatchErrorCode.IO, cause = failure)
        }
        try {
            Files.newOutputStream(temp).use { output -> output.write(json.toString().toByteArray(Charsets.UTF_8)) }
            try {
                Files.move(temp, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                // 部分可移动存储 / FUSE 挂载不支持原子改名；退化成普通移动，记录本身仍是完整的
                Files.move(temp, file.toPath(), REPLACE_EXISTING)
            }
        } catch (failure: IOException) {
            throw GamePatchException(GamePatchErrorCode.IO, cause = failure)
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
    }

    private fun corrupt(): Nothing = throw GamePatchException(GamePatchErrorCode.LEDGER_CORRUPT)

    /** 按码点截到不超过 [maxBytes] 个 UTF-8 字节。 */
    private fun truncateUtf8(text: String, maxBytes: Int): String {
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        var index = 0
        var bytes = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val width = when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            if (bytes + width > maxBytes) break
            bytes += width
            index += Character.charCount(codePoint)
        }
        return text.substring(0, index)
    }
}
