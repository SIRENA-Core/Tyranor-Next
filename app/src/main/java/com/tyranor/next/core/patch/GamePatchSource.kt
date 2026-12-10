package com.tyranor.next.core.patch

import com.tyranor.next.core.patch.GamePatchErrorCode.ARCHIVE_EMPTY
import com.tyranor.next.core.patch.GamePatchErrorCode.ARCHIVE_INVALID
import com.tyranor.next.core.patch.GamePatchErrorCode.ARCHIVE_NAME_ENCODING
import com.tyranor.next.core.patch.GamePatchErrorCode.IO
import com.tyranor.next.core.patch.GamePatchErrorCode.NOT_ENOUGH_SPACE
import com.tyranor.next.core.patch.GamePatchErrorCode.UNSAFE_PATH
import kotlinx.coroutines.CancellationException
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** 补丁包里的一个待写入文件：[path] 为包内相对路径，[open] 每次调用返回一条新的输入流。 */
internal class GamePatchFileEntry(val path: String, val size: Long, val open: () -> InputStream)

/**
 * 读完的补丁包：只含会写进游戏目录的文件；[skipped] 是被忽略的条目数
 * （压缩包外层的说明文档、可执行文件、存档等）。用完必须 [close]。
 */
internal class GamePatchSource(
    val name: String,
    val entries: List<GamePatchFileEntry>,
    val skipped: Int,
    private val release: () -> Unit = {},
) : Closeable {
    override fun close() = release()
}

/**
 * 把用户选中的压缩包（仅 ZIP）或文件夹读成 [GamePatchSource]；只读不改，安装前的预演与确认都基于它的结果。
 * 哪些条目不装、条目名按什么编码解，规则与 AliceHub 相同（见 [GamePatchPaths]）。
 */
internal object GamePatchSourceReader {
    /** [displayName] 是用户看到的补丁包名：暂存目录被统一命名，不能直接拿目录名当补丁名。 */
    fun read(input: File, profile: GamePatchProfile, displayName: String? = null): GamePatchSource =
        if (input.isDirectory) readDirectory(input, profile, displayName) else readZip(input, profile, displayName)

    /** [name] 为 null 表示条目名的编码解不出；[parts] 为 null 表示名字解不出或路径不合法。 */
    private class Candidate(
        val name: String?,
        /** 条目名是绝对路径或含 `..`：不论是不是资源文件都整体拒绝。 */
        val escape: Boolean,
        val parts: List<String>?,
        val size: Long,
        val anchor: Boolean,
        val open: () -> InputStream,
    )

    private fun readZip(file: File, profile: GamePatchProfile, displayName: String?): GamePatchSource {
        val zip = try {
            // 一律用 ISO-8859-1 打开：打了 UTF-8 标记的条目仍按 UTF-8 解，没打标记的条目名逐字节原样取回
            // （桌面 JDK 21 起按 UTF-8 打开遇到后一种条目会直接报 bad entry name）
            ZipFile(file, Charsets.ISO_8859_1)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            throw GamePatchException(ARCHIVE_INVALID, cause = failure)
        } catch (failure: IllegalArgumentException) {
            throw GamePatchException(ARCHIVE_INVALID, cause = failure)
        }
        var handedOver = false
        try {
            // 恶意 / 异常补丁包可以让条目数无限膨胀：边枚举边计数，超限立刻停，
            // 不能先 toList() 再判——那时内存已经被吃掉了
            val entries = ArrayList<ZipEntry>()
            try {
                for (entry in zip.entries()) {
                    if (entry.isDirectory) continue
                    entries += entry
                    if (entries.size > MAX_ENTRIES) throw GamePatchException(ARCHIVE_INVALID, entries.size.toString())
                }
            } catch (failure: IOException) {
                // 中央目录自相矛盾 / 条目头损坏会在枚举中途抛 ZipException：那是 IOException，
                // 不包成 GamePatchException 就会绕过 core→ui 的错误码协议，退化成一句通用 IO
                throw GamePatchException(ARCHIVE_INVALID, cause = failure)
            }
            var declared = 0L
            entries.forEach { entry ->
                // size 为 -1 表示长度未知（规范上 CEN 恒已知）。未知长度会让写入阶段跳过所有边界检查，
                // 这里一律按损坏包拒绝，不留「校验缺失即静默放行」的口子
                if (entry.size < 0 || entry.size > MAX_ENTRY_BYTES) {
                    throw GamePatchException(ARCHIVE_INVALID, entry.name)
                }
                if (entry.size > 0) declared += entry.size
            }
            if (declared > MAX_TOTAL_BYTES) throw GamePatchException(NOT_ENOUGH_SPACE, declared.toString())
            val candidates = entries.map { entry ->
                val name = decodeName(entry.name)
                Candidate(
                    name = name,
                    escape = name != null && GamePatchPaths.escapesRoot(name),
                    parts = if (name == null || GamePatchPaths.escapesRoot(name)) null else GamePatchPaths.segments(name),
                    size = entry.size,
                    // 扩展名是 ASCII，直接在原始字节上判断
                    anchor = GamePatchPaths.extension(entry.name) in profile.anchorExtensions,
                    open = { zip.getInputStream(entry) ?: throw GamePatchException(ARCHIVE_INVALID, entry.name) },
                )
            }
            val source = assemble(displayName ?: file.name, candidates, profile, release = zip::close)
            handedOver = true
            return source
        } finally {
            if (!handedOver) zip.close()
        }
    }

    private val SJIS: Charset = Charset.forName("windows-31j")
    private val GBK: Charset = Charset.forName("GBK")
    private val CP1252: Charset = Charset.forName("windows-1252")

    /**
     * 判定一个条目名的编码并解成文字，解不出返回 null。没有高位字节、或除了 Latin-1 区还夹着别的文字的，
     * 是已经解好的名字（后者只能来自打了 UTF-8 标记的条目）；其余把 0x80..0xFF 的字符当原始字节，
     * 同一串字节按 UTF-8 / Shift-JIS（含 NEC / IBM 扩展，即 CP932）/ GBK / Windows-1252 各解一遍交给 [GamePatchPaths.decodeName]。
     */
    private fun decodeName(name: String): String? {
        if (name.none { it.code in 0x80..0xFF } || name.any { it.code > 0xFF }) return name
        val bytes = name.toByteArray(Charsets.ISO_8859_1)
        return GamePatchPaths.decodeName(
            raw = name,
            utf8 = String(bytes, Charsets.UTF_8),
            sjis = String(bytes, SJIS),
            gbk = String(bytes, GBK),
            cp1252 = String(bytes, CP1252),
        )
    }

    private fun readDirectory(dir: File, profile: GamePatchProfile, displayName: String?): GamePatchSource {
        val root = dir.toPath()
        val candidates = ArrayList<Candidate>()
        var declared = 0L
        // `walkTopDown()` 在某个子目录列不出来时会静默跳过（共享存储上 EACCES/EIO 都可能），
        // 结果是「装了一半的补丁」却没有任何提示。用显式栈遍历，列不出来直接拒绝这一包。
        val pending = ArrayDeque<File>().apply { add(dir) }
        while (pending.isNotEmpty()) {
            val directory = pending.removeLast()
            val children = directory.listFiles() ?: throw GamePatchException(
                IO,
                relativeTo(root, directory) ?: directory.name,
            )
            children.forEach { item ->
            if (candidates.size > MAX_ENTRIES) throw GamePatchException(ARCHIVE_INVALID, candidates.size.toString())
            val name = root.relativize(item.toPath()).joinToString("/")
            // 文件夹里的符号链接不跟随：补丁包必须是一棵真实的文件树
            if (Files.isSymbolicLink(item.toPath())) throw GamePatchException(UNSAFE_PATH, name)
            if (item.isDirectory) {
                pending.add(item)
                return@forEach
            }
            if (item.isFile) {
                declared += item.length()
                if (declared > MAX_TOTAL_BYTES) throw GamePatchException(NOT_ENOUGH_SPACE, declared.toString())
            }
            // 文件名里带替换符说明它在磁盘上的原始字节不是合法 UTF-8，按这个名字也打不开那个文件
            val readable = GamePatchPaths.REPLACEMENT !in name
            candidates += Candidate(
                name = if (readable) name else null,
                escape = false,
                parts = if (readable) GamePatchPaths.segments(name) else null,
                size = item.length(),
                anchor = GamePatchPaths.extension(name) in profile.anchorExtensions,
                open = { item.inputStream() },
            )
            }
        }
        return assemble(displayName ?: dir.name, candidates, profile, release = {})
    }

    private fun relativeTo(root: java.nio.file.Path, directory: File): String? = runCatching {
        root.relativize(directory.toPath()).toString().takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun assemble(
        name: String,
        candidates: List<Candidate>,
        profile: GamePatchProfile,
        release: () -> Unit,
    ): GamePatchSource {
        val kept = ArrayList<Pair<List<String>, Candidate>>()
        var skipped = 0
        for (candidate in candidates) {
            candidate.name?.let { if (candidate.escape) throw GamePatchException(UNSAFE_PATH, it) }
            val parts = candidate.parts
            if (parts == null) {
                // 资源文件解不出名字或路径不合法时不静默丢掉，否则会装出缺文件的补丁
                if (candidate.anchor) {
                    throw if (candidate.name == null) {
                        GamePatchException(ARCHIVE_NAME_ENCODING)
                    } else {
                        GamePatchException(UNSAFE_PATH, candidate.name)
                    }
                }
                skipped++
            } else if (!GamePatchPaths.isSkipped(parts, profile)) {
                kept += parts to candidate
            } else {
                skipped++
            }
        }
        val wrapper = GamePatchPaths.wrapperDirectory(kept.map { it.first }, profile)
        val entries = kept
            .filter { (parts, _) -> parts.size > wrapper.size && parts.subList(0, wrapper.size) == wrapper }
            .map { (parts, candidate) ->
                GamePatchFileEntry(parts.subList(wrapper.size, parts.size).joinToString("/"), candidate.size, candidate.open)
            }
        if (entries.isEmpty()) throw GamePatchException(ARCHIVE_EMPTY)
        return GamePatchSource(name, entries, skipped + (kept.size - entries.size), release)
    }

    /** 条目数上限：远超正常补丁包的规模。 */
    private const val MAX_ENTRIES = 20_000

    /** 单个条目的解压后上限：单个游戏资源极少超过 2 GiB。 */
    private const val MAX_ENTRY_BYTES = 2L * 1024 * 1024 * 1024

    /** 整包解压后上限：超过手机可用空间，按空间不足报出而不是写到一半失败。 */
    private const val MAX_TOTAL_BYTES = 64L * 1024 * 1024 * 1024
}
