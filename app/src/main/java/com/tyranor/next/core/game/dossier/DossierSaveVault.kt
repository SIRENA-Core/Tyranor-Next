package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.game.save.SavePathSafety
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.attribute.BasicFileAttributes

/** 保管在档案里的一份独立存档。[slot] 含存档本体 `data/` 与中断导入留下的同级备份 `data<后缀>`。 */
internal data class VaultedSave(val slot: File, val engine: String) {
    val data: File get() = File(slot, DATA)

    companion object {
        const val DATA = "data"
    }
}

/**
 * 离线档案的独立存档保管处：`<应用根>/game_dossiers/<档案 id>/`。
 *
 * [bases] 是应用私有的存储根（内部 files 与外部 files）。存档移进来时选与源目录同一个根，
 * 保证是同卷改名而不是复制；任何一步都不覆盖已有文件，也不触碰这些根以外的目录。
 */
internal class DossierSaveVault(private val bases: List<File>) {

    /** 把 [directory] 移进档案；没有存档文件时什么都不做并返回 false。 */
    fun park(dossierId: String, engine: String, directory: File, siblings: List<File> = emptyList()): Boolean {
        val held = siblings.filter { holdsFiles(it) }
        if (!holdsFiles(directory) && held.isEmpty()) return false
        val slot = newSlot(dossierId, engine, directory)
        // 存档本体最后移：中途断开后重做时，本体所在的槽位总是最新的一个。
        for (sibling in held) {
            moveTree(sibling, File(slot, VaultedSave.DATA + sibling.name.removePrefix(directory.name)))
        }
        if (holdsFiles(directory)) moveTree(directory, File(slot, VaultedSave.DATA))
        return true
    }

    /** 与 [park] 相同，但保留 [directory]，用于同名目录仍被其他游戏使用的情况。 */
    fun copyIn(dossierId: String, engine: String, directory: File): Boolean {
        if (!holdsFiles(directory)) return false
        // 记账前中断会重放同一步；最近的一份内容相同就不再多存。
        val latest = saves(dossierId).firstOrNull { it.engine == engine }
        if (latest != null && sameFiles(directory, latest.data)) return true
        copyTree(directory, File(newSlot(dossierId, engine, directory), VaultedSave.DATA))
        return true
    }

    /** 档案保管的全部存档，新放入的在前。 */
    fun saves(dossierId: String): List<VaultedSave> = bases.flatMap { base ->
        File(home(base, dossierId), SAVES).listFiles { file -> file.isDirectory }.orEmpty().toList()
    }.mapNotNull { slot ->
        val engine = slot.name.substringBeforeLast('-')
        VaultedSave(slot, engine).takeIf { engine.isNotBlank() && holdsFiles(slot) }
    }.sortedByDescending { it.slot.name.substringAfterLast('-').toIntOrNull() ?: 0 }

    /**
     * 把同引擎最近的一份存档放回 [target]，只剩备份的槽位排在有本体的之后。目标已有存档文件时不动任何一方并返回 false，
     * 这份存档继续留在档案里，仍可导出。
     */
    fun restore(dossierId: String, engine: String, target: File): Boolean {
        val held = saves(dossierId).filter { it.engine == engine }
        val saved = held.firstOrNull { holdsFiles(it.data) } ?: held.firstOrNull() ?: return false
        if (holdsFiles(target)) return false
        // 本体最后放回：中途断开时目标仍没有本体，重放能把剩下的接着放回。
        for (entry in saved.slot.listFiles().orEmpty().sortedBy { it.name == VaultedSave.DATA }) {
            val suffix = entry.name.removePrefix(VaultedSave.DATA)
            val destination = File(target.parentFile, target.name + suffix)
            if (holdsFiles(destination)) continue
            moveTree(entry, destination)
        }
        if (!holdsFiles(saved.slot)) SavePathSafety.deleteTreeNoFollow(saved.slot)
        return true
    }

    /** 本机存档历史版本（ZIP）移进档案；文件名含时间与内容摘要，同名即同一份。 */
    fun parkVersions(dossierId: String, directory: File) {
        val files = directory.listFiles { file -> Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) }.orEmpty()
        if (files.isEmpty()) return
        val target = versionsDirectory(dossierId, directory)
        Files.createDirectories(target.toPath())
        for (file in files) {
            val destination = File(target, file.name)
            if (destination.exists()) Files.delete(file.toPath()) else moveFile(file.toPath(), destination.toPath())
        }
        SavePathSafety.deleteTreeNoFollow(directory)
    }

    fun versions(dossierId: String): List<File> = bases.flatMap { base ->
        File(home(base, dossierId), VERSIONS).listFiles { file -> file.isFile && file.extension == "zip" }.orEmpty().toList()
    }.sortedBy(File::getName)

    fun delete(dossierId: String) = bases.forEach { SavePathSafety.deleteTreeNoFollow(home(it, dossierId)) }

    private fun home(base: File, dossierId: String): File {
        // id 只由本应用生成；仍按单段文件名校验，镜像被改坏时也不会越出保管目录。
        require(dossierId.matches(ID)) { "Invalid dossier id" }
        return File(File(base, ROOT), dossierId)
    }

    private fun baseOf(directory: File): File = bases
        .filter { directory.absoluteFile.toPath().startsWith(it.absoluteFile.toPath()) }
        .maxByOrNull { it.absolutePath.length } ?: bases.first()

    private fun versionsDirectory(dossierId: String, source: File) = File(home(baseOf(source), dossierId), VERSIONS)

    /** Creates a new empty slot directory (for callers that populate it themselves). */
    fun newSlotFor(dossierId: String, engine: String, source: File): File = newSlot(dossierId, engine, source)

    private fun newSlot(dossierId: String, engine: String, source: File): File {
        require(engine.matches(ID)) { "Invalid engine name" }
        val next = (saves(dossierId).mapNotNull { it.slot.name.substringAfterLast('-').toIntOrNull() }.maxOrNull() ?: 0) + 1
        val parent = File(home(baseOf(source), dossierId), SAVES)
        Files.createDirectories(parent.toPath())
        for (index in next until next + 1_000) {
            try {
                return Files.createDirectory(File(parent, "$engine-$index").toPath()).toFile()
            } catch (_: FileAlreadyExistsException) {
                // 中断留下的空槽位不复用，避免与半途的内容混在一起。
            }
        }
        throw IOException("No free dossier save slot")
    }

    companion object {
        const val ROOT = "game_dossiers"
        private const val SAVES = "saves"
        private const val VERSIONS = "save_versions"
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")

        /** 目录内是否有普通文件；不跟随符号链接。 */
        fun holdsFiles(directory: File): Boolean {
            val root = directory.toPath()
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return false
            return Files.walk(root).use { paths -> paths.anyMatch { Files.isRegularFile(it, NOFOLLOW_LINKS) } }
        }

        fun files(directory: File): List<File> {
            val root = directory.toPath()
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return emptyList()
            // Stream.toList() 要到 API 34 才有，经 Sequence 收集。
            return Files.walk(root).use { paths ->
                paths.iterator().asSequence().filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.map { it.toFile() }.toList()
            }.sortedBy { it.path }
        }

        private fun sameFiles(first: File, second: File): Boolean {
            val left = files(first)
            val right = files(second)
            return left.size == right.size && left.zip(right).all { (a, b) ->
                a.relativeTo(first) == b.relativeTo(second) && a.length() == b.length() &&
                    a.readBytes().contentEquals(b.readBytes())
            }
        }

        private fun moveTree(source: File, target: File) {
            SavePathSafety.requirePlainDirectoryEntry(source)
            // 目标只可能不存在或只剩空目录，先清掉空目录再改名。
            if (holdsFiles(target)) throw IOException("Save target is not empty")
            SavePathSafety.deleteTreeNoFollow(target)
            Files.createDirectories(checkNotNull(target.parentFile).toPath())
            try {
                Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE)
            } catch (_: IOException) {
                copyTree(source, target)
                SavePathSafety.deleteTreeNoFollow(source)
            }
        }

        private fun moveFile(source: Path, target: Path) {
            try {
                Files.move(source, target, ATOMIC_MOVE)
            } catch (_: IOException) {
                val staging = target.resolveSibling("${target.fileName}.tmp")
                Files.deleteIfExists(staging)
                Files.copy(source, staging, COPY_ATTRIBUTES)
                Files.move(staging, target, ATOMIC_MOVE)
                Files.delete(source)
            }
        }

        /** 先完整复制到同级临时目录再改名，中断时不会留下看似完整的半份存档。 */
        private fun copyTree(source: File, target: File) {
            val staging = File(target.parentFile, ".${target.name}.dossier_copy")
            SavePathSafety.deleteTreeNoFollow(staging)
            val from = source.toPath()
            val to = staging.toPath()
            try {
                Files.walkFileTree(from, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(directory: Path, attributes: BasicFileAttributes): FileVisitResult {
                        Files.createDirectories(to.resolve(from.relativize(directory).toString()))
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                        // 链接指向的内容不属于这份存档，拒绝整次复制，保留源目录。
                        if (!attributes.isRegularFile) throw IOException("Unsupported entry in save directory")
                        Files.copy(file, to.resolve(from.relativize(file).toString()), COPY_ATTRIBUTES)
                        return FileVisitResult.CONTINUE
                    }
                })
                Files.move(to, target.toPath(), ATOMIC_MOVE)
            } finally {
                SavePathSafety.deleteTreeNoFollow(staging)
            }
        }
    }
}
